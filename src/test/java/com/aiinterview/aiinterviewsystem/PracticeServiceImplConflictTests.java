package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.AiCallRecorder;
import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.practice.PracticeAiService;
import com.aiinterview.aiinterviewsystem.ai.practice.dto.PracticeQuestionsResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.entity.PracticeQuestion;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.PracticeQuestionMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.security.CurrentUserProvider;
import com.aiinterview.aiinterviewsystem.service.impl.PracticeServiceImpl;
import com.aiinterview.aiinterviewsystem.vo.PracticeQuestionVO;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 练习生成唯一索引冲突分支的纯单元测试（Mockito，不启动 Spring，不连接数据库）。
 *
 * <p>边界说明：本类只能证明 Service 在捕获 {@link DuplicateKeyException} 后会重新查询、
 * 有既有题目时返回既有记录、无既有题目时重新抛出异常；<b>不代表</b>真实数据库唯一索引、
 * 真实事务回滚或真实并发行为的验证。
 */
class PracticeServiceImplConflictTests {

    private static final Long USER_ID = 1L;

    private static final Long WEAK_POINT_ID = 10L;

    private final JsonMapper jsonMapper = new JsonMapper();

    @Test
    void conflictWithExistingQuestions_returnsExistingWithoutRepersist() {
        Fixture fixture = new Fixture();
        List<PracticeQuestion> existing = List.of(
                existingQuestion(1L, "CONCEPT"),
                existingQuestion(2L, "PRINCIPLE"),
                existingQuestion(3L, "SCENARIO"));

        // 第一次查询（提前幂等）为空，冲突后第二次查询返回既有三题
        when(fixture.practiceQuestionMapper.selectList(any()))
                .thenReturn(List.of(), existing);
        when(fixture.practiceAiService.generate(any())).thenReturn(aiResult());
        // 真实事务回调由 Mockito 执行：第 1 次插入成功，第 2 次抛出唯一索引冲突
        when(fixture.practiceQuestionMapper.insert(any(PracticeQuestion.class)))
                .thenReturn(1)
                .thenThrow(new DuplicateKeyException("uk_weak_point_type"));
        doAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        }).when(fixture.transactionTemplate).execute(any());

        List<PracticeQuestionVO> result = fixture.service.generatePracticeQuestions(WEAK_POINT_ID);

        assertEquals(3, result.size());
        assertEquals(List.of(1L, 2L, 3L), result.stream().map(PracticeQuestionVO::getId).toList());
        assertEquals(List.of("CONCEPT", "PRINCIPLE", "SCENARIO"),
                result.stream().map(PracticeQuestionVO::getQuestionType).toList());
        assertTrue(result.stream().allMatch(vo -> WEAK_POINT_ID.equals(vo.getWeakPointId())),
                "返回的题目必须全部属于当前薄弱点");

        // 冲突后不再产生额外插入，也不重复调用 AI
        verify(fixture.practiceQuestionMapper, times(2)).insert(any(PracticeQuestion.class));
        verify(fixture.practiceAiService, times(1)).generate(any());
        verify(fixture.aiCallRecorder, times(1))
                .recordSuccess(any(), any(), any(), any(), any(), any());
        verify(fixture.aiCallRecorder, never())
                .recordFailure(any(), any(), any(), any(), any(), any(), any());
        verify(fixture.aiCallRecorder, never())
                .recordFailure(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void conflictWithoutExistingQuestions_rethrowsDuplicateKey() {
        Fixture fixture = new Fixture();

        when(fixture.practiceQuestionMapper.selectList(any())).thenReturn(List.of());
        when(fixture.practiceAiService.generate(any())).thenReturn(aiResult());
        doThrow(new DuplicateKeyException("uk_weak_point_type"))
                .when(fixture.transactionTemplate).execute(any());

        assertThrows(DuplicateKeyException.class,
                () -> fixture.service.generatePracticeQuestions(WEAK_POINT_ID));

        verify(fixture.practiceQuestionMapper, never()).insert(any(PracticeQuestion.class));
        verify(fixture.practiceAiService, times(1)).generate(any());
        verify(fixture.aiCallRecorder, times(1))
                .recordSuccess(any(), any(), any(), any(), any(), any());
        verify(fixture.aiCallRecorder, never())
                .recordFailure(any(), any(), any(), any(), any(), any(), any());
        verify(fixture.aiCallRecorder, never())
                .recordFailure(any(), any(), any(), any(), any(), any(), any(), any());
    }

    private AiResult<PracticeQuestionsResult> aiResult() {
        return AiResult.of(validResult(), AiCallResult.of(
                jsonMapper.readTree("{}"), "deepseek", "deepseek-chat", 120, 240, 360));
    }

    private static PracticeQuestionsResult validResult() {
        PracticeQuestionsResult result = new PracticeQuestionsResult();
        result.setQuestions(List.of(
                questionItem("CONCEPT"), questionItem("PRINCIPLE"), questionItem("SCENARIO")));
        return result;
    }

    private static PracticeQuestionsResult.PracticeQuestionItem questionItem(String type) {
        PracticeQuestionsResult.PracticeQuestionItem item = new PracticeQuestionsResult.PracticeQuestionItem();
        item.setQuestionType(type);
        item.setTitle(type + "题");
        item.setQuestionContent("请说明该题型的核心内容");
        item.setTrainingGoal("训练目标");
        item.setReferenceAnswerPoints(List.of("要点一"));
        return item;
    }

    private static PracticeQuestion existingQuestion(Long id, String type) {
        PracticeQuestion question = new PracticeQuestion();
        question.setId(id);
        question.setWeakPointId(WEAK_POINT_ID);
        question.setUserId(USER_ID);
        question.setQuestionType(type);
        question.setTitle(type + "既有题");
        question.setQuestionContent("既有题目内容");
        question.setTrainingGoal("既有训练目标");
        question.setReferenceAnswerPoints("[\"要点一\"]");
        return question;
    }

    /**
     * 每个用例独立的 Service 装配：全部依赖为 Mockito mock，不触达 Spring 容器与数据库。
     */
    private static final class Fixture {

        private final PracticeQuestionMapper practiceQuestionMapper = mock(PracticeQuestionMapper.class);

        private final WeakPointMapper weakPointMapper = mock(WeakPointMapper.class);

        private final PracticeAiService practiceAiService = mock(PracticeAiService.class);

        private final AiCallRecorder aiCallRecorder = mock(AiCallRecorder.class);

        private final TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);

        private final PracticeServiceImpl service;

        private Fixture() {
            WeakPoint weakPoint = new WeakPoint();
            weakPoint.setId(WEAK_POINT_ID);
            weakPoint.setUserId(USER_ID);
            weakPoint.setSkill("Java");
            weakPoint.setWeaknessType("DEPTH");
            weakPoint.setDescription("Java原理深度不足");
            weakPoint.setEvidenceSummary("低分证据");
            weakPoint.setStatus(WeakPoint.STATUS_ACTIVE);
            when(weakPointMapper.selectOne(any())).thenReturn(weakPoint);

            CurrentUserProvider currentUserProvider = mock(CurrentUserProvider.class);
            when(currentUserProvider.getCurrentUserId()).thenReturn(USER_ID);

            service = new PracticeServiceImpl(
                    practiceQuestionMapper,
                    weakPointMapper,
                    currentUserProvider,
                    practiceAiService,
                    aiCallRecorder,
                    new JsonMapper(),
                    transactionTemplate);
        }
    }
}
