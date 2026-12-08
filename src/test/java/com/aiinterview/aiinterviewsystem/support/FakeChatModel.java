package com.aiinterview.aiinterviewsystem.support;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * 可编程的 ChatModel 测试替身：
 * 测试中通过 respondWith / failWith 控制单次调用行为，
 * 通过 enqueueResponses 脚本化多轮面试（按调用顺序弹出响应，弹空后回退到 respondWith 的设置）。
 * 通过 blockNextCall 提供一次性阻塞钩子，用于确定性构造并发交错（替代 sleep）。
 * 通过 respondWithMetadata 让下一次响应携带指定元数据（模型/Token），
 * 用于验证调用日志的元数据记录链路（默认无元数据，与既有行为一致）。
 *
 * <p><b>两类调用独立计数（审计 F-06 / 决策 D-05）：</b>
 * 出题门禁会先规则判定、规则无法判定时才调用模型做一致性判定，两者都是"一次模型调用"但业务含义不同，
 * 因此本替身按 Prompt 中的场景关键词分流：
 * <ul>
 *   <li>{@link #getGenerationCalls()}：题目生成调用次数（最多 2 次）；</li>
 *   <li>{@link #getConsistencyJudgeCalls()}：一致性判定调用次数（独立计数，不能算作第三次出题）。</li>
 * </ul>
 * 判定调用走独立脚本队列 {@link #enqueueConsistencyResponses(String...)}，
 * 不与出题脚本队列混用，避免"判定吃掉下一条出题响应"导致的脚本错位；
 * 未编程判定响应时默认返回 {@code CONSISTENT}（表示"题目没问题"）。
 */
public class FakeChatModel implements ChatModel {

    /** 与 InterviewPrompts.QUESTION_SKILL_CONSISTENCY_SYSTEM 中的稳定关键词一致 */
    private static final String CONSISTENCY_KEYWORD = "题目技能一致性";

    /** 未编程判定响应时的默认判定：一致（不放行未校验题目的场景必须显式编程） */
    private static final String DEFAULT_CONSISTENCY_RESPONSE =
            "{\"verdict\":\"CONSISTENT\",\"reason\":\"FakeChatModel 默认判定：一致\"}";

    private String nextResponse;

    private RuntimeException nextException;

    private ChatResponseMetadata nextMetadata;

    private final Deque<String> responseQueue = new ArrayDeque<>();

    private final Deque<String> consistencyQueue = new ArrayDeque<>();

    private String nextConsistencyResponse;

    private RuntimeException nextConsistencyException;

    private boolean blockNextCall;

    private CountDownLatch callEntered;

    private CountDownLatch callRelease;

    /**
     * 自最近一次 reset() 以来的调用次数，供测试断言"AI 未被调用"。
     */
    private int callCount;

    /**
     * 自最近一次 reset() 以来的题目生成调用次数。
     */
    private int generationCalls;

    /**
     * 自最近一次 reset() 以来的题目一致性判定调用次数。
     */
    private int consistencyJudgeCalls;

    /**
     * 最近一次调用的完整 Prompt 文本（系统提示词 + 用户内容），
     * 供测试断言"实际发送给 AI 的上下文里到底有什么"（审计 F-09 的序列化验证）。
     */
    private String lastPromptText;

    /**
     * 最近一次调用的最后一条指令文本（即用户内容，通常是结构化 JSON）。
     * 用于精确断言"实际发送给模型的数据字段"，不受系统提示词措辞干扰。
     */
    private String lastUserContent;

    public void respondWith(String content) {
        this.nextResponse = content;
        this.nextException = null;
    }

    /**
     * 下一次响应附带指定响应元数据（一次性；reset 清除）。
     */
    public void respondWithMetadata(String content, ChatResponseMetadata metadata) {
        respondWith(content);
        this.nextMetadata = metadata;
    }

    public void failWith(RuntimeException exception) {
        this.nextException = exception;
        this.nextResponse = null;
    }

    /**
     * 下一次一致性判定的响应（一次性；reset 清除）。优先于队列与默认值。
     */
    public void respondConsistencyWith(String content) {
        this.nextConsistencyResponse = content;
        this.nextConsistencyException = null;
    }

    /**
     * 按顺序入队多个一致性判定响应（判定脚本，与出题脚本队列相互独立）。
     */
    public void enqueueConsistencyResponses(String... responses) {
        for (String response : responses) {
            consistencyQueue.addLast(response);
        }
    }

    /**
     * 下一次一致性判定抛出指定异常（用于验证"判定失败不放行未校验题目"）。
     */
    public void failConsistencyWith(RuntimeException exception) {
        this.nextConsistencyException = exception;
        this.nextConsistencyResponse = null;
    }

    /**
     * 阻塞下一次 AI 调用（一次性钩子，用于确定性构造并发交错）：
     * 调用进入时 countDown(entered) 并阻塞在 release 上；
     * 测试主线程在 entered 上等待确认"该请求已进入 AI 调用（无锁、零写入）"，
     * 完成所需的中间步骤后 countDown(release) 放行。响应内容在放行时读取（可先 respondWith 再放行）。
     */
    public void blockNextCall(CountDownLatch entered, CountDownLatch release) {
        this.blockNextCall = true;
        this.callEntered = entered;
        this.callRelease = release;
    }

    /**
     * 按顺序入队多个响应（用于多轮面试脚本）。
     */
    public void enqueueResponses(String... responses) {
        for (String response : responses) {
            responseQueue.addLast(response);
        }
    }

    /**
     * 清空所有待处理状态（队列 / 单次响应 / 异常 / 阻塞钩子）。
     * 由于相同注解配置的测试类共享 Spring 上下文（同一个 Bean 实例），
     * 每个测试方法开始前必须调用本方法，避免状态跨测试残留。
     */
    public void reset() {
        responseQueue.clear();
        consistencyQueue.clear();
        nextResponse = null;
        nextException = null;
        nextMetadata = null;
        nextConsistencyResponse = null;
        nextConsistencyException = null;
        blockNextCall = false;
        callEntered = null;
        callRelease = null;
        callCount = 0;
        generationCalls = 0;
        consistencyJudgeCalls = 0;
        lastPromptText = null;
        lastUserContent = null;
    }

    /**
     * 最近一次调用的完整 Prompt 文本（系统提示词 + 用户内容）。
     */
    public String getLastPromptText() {
        return lastPromptText;
    }

    /**
     * 最近一次调用的最后一条指令文本（用户内容 / 结构化 JSON）。
     */
    public String getLastUserContent() {
        return lastUserContent;
    }

    /**
     * 自最近一次 reset() 以来的调用次数（含出题与一致性判定）。
     */
    public int getCallCount() {
        return callCount;
    }

    /**
     * 自最近一次 reset() 以来的题目生成调用次数。
     */
    public int getGenerationCalls() {
        return generationCalls;
    }

    /**
     * 自最近一次 reset() 以来的题目一致性判定调用次数（独立计数）。
     */
    public int getConsistencyJudgeCalls() {
        return consistencyJudgeCalls;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        lastPromptText = joinInstructions(prompt);
        lastUserContent = lastInstruction(prompt);
        boolean consistencyCall = isConsistencyPrompt(prompt);
        callCount++;
        if (consistencyCall) {
            consistencyJudgeCalls++;
        } else {
            generationCalls++;
        }
        if (blockNextCall) {
            // 一次性：仅阻塞下一次调用；已进入信号 + 放行信号由测试控制
            blockNextCall = false;
            CountDownLatch entered = callEntered;
            CountDownLatch release = callRelease;
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("测试阻塞钩子被中断", e);
            }
        }
        if (consistencyCall) {
            return respondConsistency();
        }
        if (nextException != null) {
            throw nextException;
        }
        String content;
        if (!responseQueue.isEmpty()) {
            content = responseQueue.pollFirst();
        } else {
            content = nextResponse == null ? "" : nextResponse;
        }
        if (nextMetadata != null) {
            ChatResponseMetadata metadata = nextMetadata;
            nextMetadata = null;
            return new ChatResponse(List.of(new Generation(new AssistantMessage(content))), metadata);
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
    }

    /**
     * 一致性判定调用：单次响应 > 判定队列 > 默认 CONSISTENT。
     * 判定异常为一次性（抛出后清除），与出题路径的 failWith 语义一致。
     */
    private ChatResponse respondConsistency() {
        if (nextConsistencyException != null) {
            RuntimeException exception = nextConsistencyException;
            nextConsistencyException = null;
            throw exception;
        }
        String content;
        if (nextConsistencyResponse != null) {
            content = nextConsistencyResponse;
            nextConsistencyResponse = null;
        } else if (!consistencyQueue.isEmpty()) {
            content = consistencyQueue.pollFirst();
        } else {
            content = DEFAULT_CONSISTENCY_RESPONSE;
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
    }

    /**
     * 把 Prompt 的全部指令文本拼成一段，便于断言上下文内容。
     */
    private String joinInstructions(Prompt prompt) {
        if (prompt == null || prompt.getInstructions() == null) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        for (Message message : prompt.getInstructions()) {
            String text = message.getText();
            if (text != null) {
                builder.append(text).append('\n');
            }
        }
        return builder.toString();
    }

    /**
     * 最后一条指令文本（用户内容）。
     */
    private String lastInstruction(Prompt prompt) {
        if (prompt == null || prompt.getInstructions() == null || prompt.getInstructions().isEmpty()) {
            return null;
        }
        java.util.List<Message> instructions = prompt.getInstructions();
        return instructions.get(instructions.size() - 1).getText();
    }

    /**
     * 按 Prompt 内容识别场景：系统提示词包含一致性判定关键词即为判定调用。
     * 该关键词只在题目一致性判定 Prompt 中出现，不会与出题 / 分析 / 评分场景混淆。
     */
    private boolean isConsistencyPrompt(Prompt prompt) {
        if (prompt == null || prompt.getInstructions() == null) {
            return false;
        }
        for (Message message : prompt.getInstructions()) {
            String text = message.getText();
            if (text != null && text.contains(CONSISTENCY_KEYWORD)) {
                return true;
            }
        }
        return false;
    }

}
