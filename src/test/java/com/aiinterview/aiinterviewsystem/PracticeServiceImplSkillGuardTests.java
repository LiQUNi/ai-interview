package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.AiCallRecorder;
import com.aiinterview.aiinterviewsystem.ai.practice.PracticeAiService;
import com.aiinterview.aiinterviewsystem.entity.PracticeQuestion;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.PracticeQuestionMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.security.CurrentUserProvider;
import com.aiinterview.aiinterviewsystem.service.impl.PracticeServiceImpl;
import com.aiinterview.aiinterviewsystem.vo.PracticeQuestionVO;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 练习生成技能与状态前置校验的服务层单元测试（不启动 Spring、不连数据库）。
 *
 * 覆盖数据库中不可构造的 {@code skill == null} 分支，并锁定校验顺序：
 * 归属 → 状态白名单 → 已有题幂等 → 技能校验 → AI 调用。
 */
class PracticeServiceImplSkillGuardTests {

    private static final Long USER_ID = 1L;

    private static final Long WEAK_POINT_ID = 10L;

    @Test
    void nullSkill_withoutQuestions_rejectedWithoutAiCall() {
        assertRejectedWithoutAiCall(null);
    }

    @Test
    void blankSkill_withoutQuestions_rejectedWithoutAiCall() {
        assertRejectedWithoutAiCall("   ");
    }

    @Test
    void emptySkill_withoutQuestions_rejectedWithoutAiCall() {
        assertRejectedWithoutAiCall("");
    }

    @Test
    void blankSkill_withExistingQuestions_returnsExistingWithoutAiCall() {
        Fixture fixture = new Fixture();
        fixture.weakPoint.setSkill(" ");
        when(fixture.practiceQuestionMapper.selectList(any()))
                .thenReturn(List.of(existingQuestion(1L, "CONCEPT"), existingQuestion(2L, "PRINCIPLE"),
                        existingQuestion(3L, "SCENARIO")));

        List<PracticeQuestionVO> result = fixture.service.generatePracticeQuestions(WEAK_POINT_ID);

        assertEquals(3, result.size(), "幂等优先：已有题目必须原样返回");
        verify(fixture.practiceAiService, never()).generate(any());
        verify(fixture.aiCallRecorder, never()).recordSuccess(any(), any(), any(), any(), any(), any());
    }

    @Test
    void closedStatus_rejectedWithoutAiCall() {
        Fixture fixture = new Fixture();
        fixture.weakPoint.setStatus(WeakPoint.STATUS_CLOSED);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> fixture.service.generatePracticeQuestions(WEAK_POINT_ID));

        assertEquals("薄弱点已关闭，无需生成练习", e.getMessage());
        assertNoAiCall(fixture);
    }

    @Test
    void nullStatus_rejectedWithoutAiCall() {
        Fixture fixture = new Fixture();
        fixture.weakPoint.setStatus(null);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> fixture.service.generatePracticeQuestions(WEAK_POINT_ID));

        assertEquals("薄弱点当前状态不允许生成练习", e.getMessage());
        assertNoAiCall(fixture);
    }

    @Test
    void unknownStatus_rejectedWithoutAiCall() {
        Fixture fixture = new Fixture();
        fixture.weakPoint.setStatus("RESOLVED");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> fixture.service.generatePracticeQuestions(WEAK_POINT_ID));

        assertEquals("薄弱点当前状态不允许生成练习", e.getMessage());
        assertNoAiCall(fixture);
    }

    @Test
    void activeAndImprovingStatuses_passGateAndReachAiService() {
        assertReachesAiService(WeakPoint.STATUS_ACTIVE);
        assertReachesAiService(WeakPoint.STATUS_IMPROVING);
    }

    private void assertReachesAiService(String status) {
        Fixture fixture = new Fixture();
        fixture.weakPoint.setStatus(status);
        fixture.weakPoint.setSkill("Java");
        RuntimeException stop = new RuntimeException("stop-after-ai-entry");
        when(fixture.practiceAiService.generate(any())).thenThrow(stop);

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> fixture.service.generatePracticeQuestions(WEAK_POINT_ID));

        assertEquals("stop-after-ai-entry", e.getMessage());
        verify(fixture.practiceAiService).generate(any());
    }

    private void assertNoAiCall(Fixture fixture) {
        verify(fixture.practiceAiService, never()).generate(any());
        verify(fixture.aiCallRecorder, never()).recordSuccess(any(), any(), any(), any(), any(), any());
    }

    private void assertRejectedWithoutAiCall(String skill) {
        Fixture fixture = new Fixture();
        fixture.weakPoint.setSkill(skill);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> fixture.service.generatePracticeQuestions(WEAK_POINT_ID));

        assertEquals("薄弱点技能信息缺失，无法生成练习", e.getMessage());
        verify(fixture.practiceAiService, never()).generate(any());
        verify(fixture.aiCallRecorder, never()).recordSuccess(any(), any(), any(), any(), any(), any());
    }

    private PracticeQuestion existingQuestion(Long id, String type) {
        PracticeQuestion question = new PracticeQuestion();
        question.setId(id);
        question.setWeakPointId(WEAK_POINT_ID);
        question.setUserId(USER_ID);
        question.setQuestionType(type);
        question.setTitle(type + "题");
        question.setQuestionContent("题目内容");
        question.setTrainingGoal("训练目标");
        question.setReferenceAnswerPoints("[\"要点\"]");
        return question;
    }

    private static final class Fixture {

        private final WeakPoint weakPoint = new WeakPoint();

        private final PracticeQuestionMapper practiceQuestionMapper = mock(PracticeQuestionMapper.class);

        private final WeakPointMapper weakPointMapper = mock(WeakPointMapper.class);

        private final PracticeAiService practiceAiService = mock(PracticeAiService.class);

        private final AiCallRecorder aiCallRecorder = mock(AiCallRecorder.class);

        private final PracticeServiceImpl service;

        private Fixture() {
            weakPoint.setId(WEAK_POINT_ID);
            weakPoint.setUserId(USER_ID);
            weakPoint.setStatus(WeakPoint.STATUS_ACTIVE);
            when(weakPointMapper.selectOne(any())).thenReturn(weakPoint);
            when(practiceQuestionMapper.selectList(any())).thenReturn(List.of());
            CurrentUserProvider currentUserProvider = mock(CurrentUserProvider.class);
            when(currentUserProvider.getCurrentUserId()).thenReturn(USER_ID);
            service = new PracticeServiceImpl(practiceQuestionMapper, weakPointMapper, currentUserProvider,
                    practiceAiService, aiCallRecorder, new JsonMapper(), mock(TransactionTemplate.class));
        }
    }

}
