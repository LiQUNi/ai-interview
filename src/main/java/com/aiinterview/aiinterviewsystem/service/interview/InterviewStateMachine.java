package com.aiinterview.aiinterviewsystem.service.interview;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

/**
 * 面试状态机：状态迁移规则由后端代码唯一决定，AI 只能提供分析结果与建议动作。
 */
@Component
public class InterviewStateMachine {

    private static final Map<InterviewStatus, Set<InterviewStatus>> ALLOWED_TRANSITIONS = Map.of(
            InterviewStatus.INIT, Set.of(InterviewStatus.QUESTION),
            InterviewStatus.QUESTION, Set.of(InterviewStatus.WAIT_ANSWER),
            InterviewStatus.WAIT_ANSWER, Set.of(InterviewStatus.ANALYZE),
            InterviewStatus.ANALYZE, Set.of(InterviewStatus.FOLLOW_UP, InterviewStatus.SWITCH, InterviewStatus.END),
            InterviewStatus.FOLLOW_UP, Set.of(InterviewStatus.QUESTION),
            InterviewStatus.SWITCH, Set.of(InterviewStatus.QUESTION),
            InterviewStatus.END, Set.of());

    /**
     * 校验状态迁移是否合法；非法时抛出可理解的业务异常。
     */
    public void assertTransitionAllowed(InterviewStatus from, InterviewStatus to) {
        Set<InterviewStatus> allowed = ALLOWED_TRANSITIONS.getOrDefault(from, Set.of());
        if (!allowed.contains(to)) {
            throw new IllegalArgumentException(
                    "非法状态迁移：" + from + " -> " + to);
        }
    }

    /**
     * 操作前置校验：当前状态必须等于期望状态。
     *
     * @param current   会话当前落库状态
     * @param expected  操作要求的状态
     * @param operation 操作名称（用于错误信息）
     */
    public void assertStatus(InterviewStatus current, InterviewStatus expected, String operation) {
        if (current != expected) {
            throw new IllegalArgumentException(
                    "当前状态不允许" + operation + "（当前状态：" + current + "，需要状态：" + expected + "）");
        }
    }

    /**
     * 解析落库状态字符串；未知值视为数据异常。
     */
    public InterviewStatus parse(String status) {
        try {
            return InterviewStatus.valueOf(status);
        } catch (Exception e) {
            throw new IllegalStateException("会话状态数据异常：" + status);
        }
    }

}
