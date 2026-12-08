package com.aiinterview.aiinterviewsystem.service.interview;

/**
 * 面试状态机状态。
 *
 * 全量状态：
 * INIT → QUESTION → WAIT_ANSWER → ANALYZE → FOLLOW_UP / SWITCH → QUESTION → ... → END
 *
 * 其中 QUESTION 与 ANALYZE 是调用内瞬态（同步完成、不落库）：
 * - QUESTION：AI 生成问题并保存问题消息，随后立即进入 WAIT_ANSWER
 * - ANALYZE：AI 分析回答并保存分析消息，随后立即进入 FOLLOW_UP / SWITCH / END
 *
 * 数据库落库状态只有：INIT / WAIT_ANSWER / FOLLOW_UP / SWITCH / END。
 * 瞬态状态的产出物（问题消息、分析消息）与后续状态均已持久化，面试过程可完整还原。
 */
public enum InterviewStatus {

    INIT,
    QUESTION,
    WAIT_ANSWER,
    ANALYZE,
    FOLLOW_UP,
    SWITCH,
    END;

    public boolean isTerminal() {
        return this == END;
    }

    /**
     * 是否会在数据库中出现的状态。
     */
    public boolean isPersistent() {
        return this != QUESTION && this != ANALYZE;
    }

}
