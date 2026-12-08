package com.aiinterview.aiinterviewsystem.service.impl;

import com.aiinterview.aiinterviewsystem.ai.AiCallRecorder;
import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.practice.PracticeAiService;
import com.aiinterview.aiinterviewsystem.ai.practice.dto.PracticeQuestionsResult;
import com.aiinterview.aiinterviewsystem.ai.practice.dto.PracticeRequestInput;
import com.aiinterview.aiinterviewsystem.entity.PracticeQuestion;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.PracticeQuestionMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.security.CurrentUserProvider;
import com.aiinterview.aiinterviewsystem.service.PracticeService;
import com.aiinterview.aiinterviewsystem.vo.PracticeQuestionVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 练习服务：为薄弱点整组生成概念/原理/场景三类练习题。
 *
 * - 生成前校验薄弱点存在且未关闭（已解决的薄弱点无需练习）；
 * - 已生成时直接返回已有题目（幂等），不重复调用 AI；
 * - AI 输出必须恰好覆盖三类题型且不重复，校验失败不写入任何数据；
 * - 整组单事务写入，(weak_point_id, question_type) 唯一约束兜底防重复。
 */
@Slf4j
@Service
public class PracticeServiceImpl implements PracticeService {

    private static final Set<String> REQUIRED_TYPES = Set.of("CONCEPT", "PRINCIPLE", "SCENARIO");

    /**
     * 允许生成练习的薄弱点状态白名单（T2-B）：只有仍在改善中的周期才需要练习。
     * CLOSED（已解决）、NULL 与任何未知状态一律拒绝，且拒绝发生在 AI 调用之前。
     */
    private static final Set<String> PRACTICE_ALLOWED_STATUSES =
            Set.of(WeakPoint.STATUS_ACTIVE, WeakPoint.STATUS_IMPROVING);

    private final PracticeQuestionMapper practiceQuestionMapper;

    private final WeakPointMapper weakPointMapper;

    private final CurrentUserProvider currentUserProvider;

    private final PracticeAiService practiceAiService;

    private final AiCallRecorder aiCallRecorder;

    private final JsonMapper jsonMapper;

    private final TransactionTemplate transactionTemplate;

    public PracticeServiceImpl(PracticeQuestionMapper practiceQuestionMapper,
                               WeakPointMapper weakPointMapper,
                               CurrentUserProvider currentUserProvider,
                               PracticeAiService practiceAiService,
                               AiCallRecorder aiCallRecorder,
                               JsonMapper jsonMapper,
                               TransactionTemplate transactionTemplate) {
        this.practiceQuestionMapper = practiceQuestionMapper;
        this.weakPointMapper = weakPointMapper;
        this.currentUserProvider = currentUserProvider;
        this.practiceAiService = practiceAiService;
        this.aiCallRecorder = aiCallRecorder;
        this.jsonMapper = jsonMapper;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public List<PracticeQuestionVO> generatePracticeQuestions(Long weakPointId) {
        WeakPoint weakPoint = getWeakPointOrThrow(weakPointId);
        if (WeakPoint.STATUS_CLOSED.equals(weakPoint.getStatus())) {
            throw new IllegalArgumentException("薄弱点已关闭，无需生成练习");
        }
        if (weakPoint.getStatus() == null || !PRACTICE_ALLOWED_STATUSES.contains(weakPoint.getStatus())) {
            throw new IllegalArgumentException("薄弱点当前状态不允许生成练习");
        }

        // 幂等：已有题目直接返回
        List<PracticeQuestion> existing = listQuestions(weakPointId);
        if (!existing.isEmpty()) {
            return existing.stream().map(this::toVO).toList();
        }

        // 技能前置校验：归属、状态、幂等之后，AI 调用之前。
        // 技能缺失时无法给出有意义的练习，直接拒绝且不产生 AI 调用与日志。
        String skill = weakPoint.getSkill();
        if (skill == null || skill.isBlank()) {
            throw new IllegalArgumentException("薄弱点技能信息缺失，无法生成练习");
        }

        // AI 生成（事务外）：失败零写入，可安全重试。
        // 唯一日志记录点：AI 调用 + 题型完备性校验在同一记录段内，
        // 成功在全部校验通过后记录；失败按 attempted 语义记录并原样传播。
        PracticeRequestInput input = new PracticeRequestInput();
        input.setSkill(skill);
        input.setWeaknessType(weakPoint.getWeaknessType());
        input.setDescription(weakPoint.getDescription());
        input.setEvidenceSummary(weakPoint.getEvidenceSummary());
        LocalDateTime aiStartTime = LocalDateTime.now();
        AiResult<PracticeQuestionsResult> outcome = null;
        try {
            outcome = practiceAiService.generate(input);
            // 题型完备性校验：恰好 CONCEPT/PRINCIPLE/SCENARIO 各一题
            Set<String> types = outcome.content().getQuestions().stream()
                    .map(PracticeQuestionsResult.PracticeQuestionItem::getQuestionType)
                    .collect(java.util.stream.Collectors.toSet());
            if (!types.equals(REQUIRED_TYPES)) {
                throw new AiServiceException(AiErrorType.BUSINESS_VALIDATION,
                        "AI练习结果题型不完整，需要 CONCEPT/PRINCIPLE/SCENARIO 各一题，实际：" + types);
            }
        } catch (AiServiceException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_PRACTICE_GENERATION, weakPoint.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_WEAK_POINT, weakPointId, e, outcome, aiStartTime);
            throw e;
        } catch (RuntimeException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_PRACTICE_GENERATION, weakPoint.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_WEAK_POINT, weakPointId,
                    AiErrorType.UNEXPECTED, e, outcome, aiStartTime);
            throw e;
        }
        aiCallRecorder.recordSuccess(AiCallRecorder.SCENE_PRACTICE_GENERATION, weakPoint.getUserId(),
                AiCallRecorder.BUSINESS_TYPE_WEAK_POINT, weakPointId, outcome.call(), aiStartTime);

        PracticeQuestionsResult result = outcome.content();
        try {
            return transactionTemplate.execute(statusTx -> persistQuestions(weakPoint, result));
        } catch (DuplicateKeyException e) {
            // 并发竞争：另一请求已完成生成，返回已有题目；仍无数据则抛出
            List<PracticeQuestion> concurrent = listQuestions(weakPointId);
            if (!concurrent.isEmpty()) {
                return concurrent.stream().map(this::toVO).toList();
            }
            throw e;
        }
    }

    @Override
    public List<PracticeQuestionVO> getPracticeQuestions(Long weakPointId) {
        getWeakPointOrThrow(weakPointId);
        return listQuestions(weakPointId).stream().map(this::toVO).toList();
    }

    private List<PracticeQuestionVO> persistQuestions(WeakPoint weakPoint, PracticeQuestionsResult result) {
        LocalDateTime now = LocalDateTime.now();
        List<PracticeQuestion> entities = new ArrayList<>();
        for (PracticeQuestionsResult.PracticeQuestionItem item : result.getQuestions()) {
            PracticeQuestion entity = new PracticeQuestion();
            entity.setWeakPointId(weakPoint.getId());
            entity.setUserId(weakPoint.getUserId());
            entity.setQuestionType(item.getQuestionType());
            entity.setTitle(item.getTitle());
            entity.setQuestionContent(item.getQuestionContent());
            entity.setTrainingGoal(item.getTrainingGoal());
            entity.setReferenceAnswerPoints(toJson(item.getReferenceAnswerPoints() == null
                    ? List.of() : item.getReferenceAnswerPoints()));
            entity.setCreateTime(now);
            entity.setUpdateTime(now);
            entities.add(entity);
        }
        for (PracticeQuestion entity : entities) {
            practiceQuestionMapper.insert(entity);
        }
        return entities.stream().map(this::toVO).toList();
    }

    private WeakPoint getWeakPointOrThrow(Long weakPointId) {
        // 归属校验：id + 当前用户，他人薄弱点一律视为不存在。
        // 生成/查询共用此入口，校验先于 AI 调用与练习写库。
        WeakPoint weakPoint = weakPointMapper.selectOne(
                new LambdaQueryWrapper<WeakPoint>()
                        .eq(WeakPoint::getId, weakPointId)
                        .eq(WeakPoint::getUserId, currentUserProvider.getCurrentUserId()));
        if (weakPoint == null) {
            throw new IllegalArgumentException("薄弱点不存在");
        }
        return weakPoint;
    }

    private List<PracticeQuestion> listQuestions(Long weakPointId) {
        return practiceQuestionMapper.selectList(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)
                        .orderByAsc(PracticeQuestion::getId));
    }

    private PracticeQuestionVO toVO(PracticeQuestion entity) {
        PracticeQuestionVO vo = new PracticeQuestionVO();
        vo.setId(entity.getId());
        vo.setWeakPointId(entity.getWeakPointId());
        vo.setUserId(entity.getUserId());
        vo.setQuestionType(entity.getQuestionType());
        vo.setTitle(entity.getTitle());
        vo.setQuestionContent(entity.getQuestionContent());
        vo.setTrainingGoal(entity.getTrainingGoal());
        vo.setReferenceAnswerPoints(parseStringArray(
                entity.getReferenceAnswerPoints(), entity.getId(), entity.getWeakPointId()));
        vo.setCreateTime(entity.getCreateTime());
        vo.setUpdateTime(entity.getUpdateTime());
        return vo;
    }

    private String toJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("练习数据序列化失败", e);
        }
    }

    /**
     * 解析历史参考答案要点 JSON：保持原有降级语义（异常一律返回空列表），
     * 仅对"非数组根节点 / 数组内非文本元素 / 解析异常"记录 WARN，便于排查历史脏数据。
     * 合法空数组与 null/空白列属于正常情况，不告警；日志不包含要点正文。
     */
    private List<String> parseStringArray(String json, Long questionId, Long weakPointId) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = jsonMapper.readTree(json);
            if (!node.isArray()) {
                log.warn("练习参考要点格式异常，已降级为空列表: questionId={}, weakPointId={}, rootKind={}",
                        questionId, weakPointId, node.getNodeType());
                return List.of();
            }
            List<String> values = new ArrayList<>();
            int invalidCount = 0;
            for (JsonNode item : node) {
                if (item.isTextual()) {
                    values.add(item.asText());
                } else {
                    invalidCount++;
                }
            }
            if (invalidCount > 0) {
                log.warn("练习参考要点包含非文本元素，已忽略: questionId={}, weakPointId={}, invalidCount={}",
                        questionId, weakPointId, invalidCount);
            }
            return values;
        } catch (Exception e) {
            log.warn("练习参考要点解析失败，已降级为空列表: questionId={}, weakPointId={}, errorType={}",
                    questionId, weakPointId, e.getClass().getSimpleName());
            return List.of();
        }
    }

}
