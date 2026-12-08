package com.aiinterview.aiinterviewsystem;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aiinterview.aiinterviewsystem.entity.PracticeQuestion;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.PracticeQuestionMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.service.impl.PracticeServiceImpl;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 练习生成/查询健壮性 API 测试（F-13）：
 * 技能前置校验顺序、null 元素结构错误、参考答案要点有效性、历史 JSON 读取降级、
 * CLOSED 薄弱点的历史练习可读、未知技能照常生成。
 */
class PracticeRobustnessApiTests extends BaseFlowTest {

    private static final String PRACTICE_JSON = """
            {"questions":[
              {"questionType":"CONCEPT","title":"Java内存模型核心概念","questionContent":"请解释Java内存模型的可见性、有序性与原子性。","trainingGoal":"掌握JMM核心概念","referenceAnswerPoints":["happens-before","volatile语义"]},
              {"questionType":"PRINCIPLE","title":"volatile实现原理","questionContent":"volatile如何保证可见性与有序性？","trainingGoal":"理解原理","referenceAnswerPoints":["内存屏障","MESI协议"]},
              {"questionType":"SCENARIO","title":"并发扣减库存场景","questionContent":"高并发下扣减库存如何避免超卖？给出方案并说明理由。","trainingGoal":"场景应用","referenceAnswerPoints":["乐观锁","分布式锁"]}
            ]}
            """;

    @Autowired
    private WeakPointMapper weakPointMapper;

    @Autowired
    private PracticeQuestionMapper practiceQuestionMapper;

    private ListAppender<ILoggingEvent> logAppender;

    private Logger practiceLogger;

    @BeforeEach
    void attachLogAppender() {
        practiceLogger = (Logger) LoggerFactory.getLogger(PracticeServiceImpl.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        practiceLogger.addAppender(logAppender);
    }

    @AfterEach
    void detachLogAppender() {
        practiceLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    @Test
    void blankSkill_withoutQuestions_rejectedWithoutAiCallOrWriteOrLog() throws Exception {
        Long weakPointId = insertWeakPoint("   ", WeakPoint.STATUS_ACTIVE);

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("技能信息缺失")));

        assertEquals(0, fakeChatModel.getCallCount(), "技能缺失必须在 AI 调用前拒绝");
        assertEquals(0, practiceQuestionMapper.selectCount(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)));
    }

    @Test
    void blankSkill_withExistingQuestions_returnsExistingWithoutAiCall() throws Exception {
        Long weakPointId = insertWeakPoint(" ", WeakPoint.STATUS_ACTIVE);
        insertQuestions(weakPointId);

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3));

        assertEquals(0, fakeChatModel.getCallCount(), "幂等优先级高于技能校验：已有题目不得触发 AI 调用");
    }

    @Test
    void nullQuestionElement_rejectedAsStructureError_noWrite() throws Exception {
        Long weakPointId = insertWeakPoint("Java", WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses("""
                {"questions":[null,
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """);

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("内容为空")));

        assertEquals(0, practiceQuestionMapper.selectCount(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)));
    }

    @Test
    void emptyQuestions_rejected_noWrite() throws Exception {
        Long weakPointId = insertWeakPoint("Java", WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses("{\"questions\":[]}");

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(0, practiceQuestionMapper.selectCount(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)));
    }

    @Test
    void noValidAnswerPoints_rejectedAsStructureError_noWrite() throws Exception {
        Long weakPointId = insertWeakPoint("Java", WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses("""
                {"questions":[
                  {"questionType":"CONCEPT","title":"概念题","questionContent":"解释核心概念","trainingGoal":"掌握概念","referenceAnswerPoints":[]},
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """);

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("缺少有效参考答案要点")));

        assertEquals(0, practiceQuestionMapper.selectCount(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)));
    }

    @Test
    void pointsWithNullAndBlank_filteredAndOnlyValidPersisted() throws Exception {
        Long weakPointId = insertWeakPoint("Java", WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses("""
                {"questions":[
                  {"questionType":"CONCEPT","title":"事务隔离级别","questionContent":"请说明事务隔离级别。","trainingGoal":"掌握隔离级别","referenceAnswerPoints":[null,"事务隔离","  "]},
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """);

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].referenceAnswerPoints.length()").value(1))
                .andExpect(jsonPath("$.data[0].referenceAnswerPoints[0]").value("事务隔离"));

        PracticeQuestion persisted = practiceQuestionMapper.selectList(
                        new LambdaQueryWrapper<PracticeQuestion>()
                                .eq(PracticeQuestion::getWeakPointId, weakPointId)
                                .eq(PracticeQuestion::getQuestionType, "CONCEPT"))
                .stream()
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("练习题目未落库"));
        JsonNode stored = jsonMapper.readTree(persisted.getReferenceAnswerPoints());
        assertEquals(1, stored.size(), "落库只保留有效要点，null/空白元素不得写入");
        assertEquals("事务隔离", stored.get(0).asText());
    }

    @Test
    void unknownAndUntrimmedSkill_passedToPromptAsIs() throws Exception {
        Long weakPointId = insertWeakPoint(" 量子计算 ", WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses(PRACTICE_JSON);

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3));

        assertTrue(fakeChatModel.getLastUserContent().contains(" 量子计算 "),
                "未知技能必须允许生成，且按原始展示值传入 Prompt");
    }

    @Test
    void closedWeakPoint_historyQuestionsStillReadable() throws Exception {
        Long weakPointId = insertWeakPoint("Java", WeakPoint.STATUS_CLOSED);
        insertQuestions(weakPointId);

        mockMvc.perform(authorized(get("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3));
    }

    @Test
    void historicalInvalidPoints_degradedAndWarned() throws Exception {
        Long weakPointId = insertWeakPoint("Java", WeakPoint.STATUS_ACTIVE);
        insertQuestion(weakPointId, "CONCEPT", "[]");
        insertQuestion(weakPointId, "PRINCIPLE", "{\"unexpected\":\"object\"}");
        insertQuestion(weakPointId, "SCENARIO", "[null,\"仍然有效\"]");

        mockMvc.perform(authorized(get("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].referenceAnswerPoints.length()").value(0))
                .andExpect(jsonPath("$.data[1].referenceAnswerPoints.length()").value(0))
                .andExpect(jsonPath("$.data[2].referenceAnswerPoints.length()").value(1))
                .andExpect(jsonPath("$.data[2].referenceAnswerPoints[0]").value("仍然有效"));

        List<String> warns = warnMessages();
        assertEquals(2, warns.size(), "非数组根节点与非文本元素各一条 WARN，合法空数组不告警：" + warns);
        assertTrue(warns.stream().anyMatch(message -> message.contains("rootKind")), "非数组降级必须告警");
        assertTrue(warns.stream().anyMatch(message -> message.contains("invalidCount")), "非文本元素必须告警");
        assertFalse(warns.stream().anyMatch(message -> message.contains("仍然有效")),
                "日志不得包含要点正文");
        assertTrue(warns.stream().allMatch(message -> message.contains("questionId")),
                "告警必须携带可定位的题目 ID");
    }

    private List<String> warnMessages() {
        return logAppender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private Long insertWeakPoint(String skill, String status) {
        LocalDateTime now = LocalDateTime.now();
        WeakPoint weakPoint = new WeakPoint();
        weakPoint.setUserId(testUserId);
        weakPoint.setSkill(skill);
        weakPoint.setWeaknessType("DEPTH");
        weakPoint.setDescription("Java原理深度不足");
        weakPoint.setEvidenceSummary("低分证据");
        weakPoint.setStatus(status);
        weakPoint.setLowScoreCount(2);
        weakPoint.setHighScoreCount(0);
        weakPoint.setConsecutivePassCount(0);
        weakPoint.setCreateTime(now);
        weakPoint.setUpdateTime(now);
        if (WeakPoint.STATUS_CLOSED.equals(status)) {
            weakPoint.setCloseTime(now);
        }
        weakPointMapper.insert(weakPoint);
        return weakPoint.getId();
    }

    private void insertQuestions(Long weakPointId) {
        insertQuestion(weakPointId, "CONCEPT", "[\"概念要点\"]");
        insertQuestion(weakPointId, "PRINCIPLE", "[\"原理要点\"]");
        insertQuestion(weakPointId, "SCENARIO", "[\"场景要点\"]");
    }

    private void insertQuestion(Long weakPointId, String type, String pointsJson) {
        LocalDateTime now = LocalDateTime.now();
        PracticeQuestion question = new PracticeQuestion();
        question.setWeakPointId(weakPointId);
        question.setUserId(testUserId);
        question.setQuestionType(type);
        question.setTitle(type + "题目标题");
        question.setQuestionContent("题目内容");
        question.setTrainingGoal("训练目标");
        question.setReferenceAnswerPoints(pointsJson);
        question.setCreateTime(now);
        question.setUpdateTime(now);
        practiceQuestionMapper.insert(question);
    }

}
