package com.aiinterview.aiinterviewsystem.ai.budget;

import com.aiinterview.aiinterviewsystem.ai.AiScene;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 验收 AI 调用预算配置（T2-C）。
 *
 * <p>默认值来自 T2-D 验收执行路径的真实调用上界推导（单次验收流程，不含无限重试）：
 * <ul>
 *   <li>JD_ANALYSIS：1 次（一次 JD 解析）；</li>
 *   <li>RESUME_ANALYSIS：1 次（一次简历解析）；</li>
 *   <li>QUESTION_GENERATION：8 次（1 次开场出题 + 3 轮回答后各 1 轮新题，每轮最多 2 次生成）；</li>
 *   <li>QUESTION_CONSISTENCY：8 次（每轮出题最多 2 次一致性判定，与生成次数对齐）；</li>
 *   <li>ANSWER_ANALYSIS：3 次（验收流程固定 3 轮有效回答）；</li>
 *   <li>EVALUATION：1 次（一次报告生成）；</li>
 *   <li>PRACTICE_GENERATION：1 次（验收流程只对 1 个有效弱项生成练习题）。</li>
 * </ul>
 * 合计 23 次；全局默认上限 24，保留 1 次余量用于判定抖动后的人工重试，
 * 不采用任何历史固定值（如 35/36）。所有上限均可通过配置覆盖，且场景上限与全局上限同时生效。
 *
 * <p>预算功能默认关闭；只有 acceptance profile 显式开启。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "ai.budget")
public class AiBudgetProperties {

    /**
     * 场景默认上限（推导依据见类注释）。
     */
    public static final Map<AiScene, Integer> DEFAULT_SCENE_LIMITS = defaultSceneLimits();

    public static final int DEFAULT_GLOBAL_LIMIT = 24;

    /**
     * 是否启用预算计数与拒绝（仅 acceptance 环境开启）。
     */
    private boolean enabled = false;

    /**
     * run 级全局调用尝试上限。
     */
    private int globalLimit = DEFAULT_GLOBAL_LIMIT;

    /**
     * run 计数生命周期：最后一次访问超过该时长后允许清理，避免内存无限增长。
     */
    private Duration runTtl = Duration.ofHours(6);

    /**
     * 清理任务执行间隔（毫秒）。
     */
    private long cleanupIntervalMs = 600_000L;

    /**
     * 场景级尝试上限。
     */
    private Map<AiScene, Integer> sceneLimits = defaultSceneLimits();

    /**
     * 返回场景上限；未配置的场景回退到推导默认值。
     */
    public int sceneLimit(AiScene scene) {
        Integer configured = sceneLimits == null ? null : sceneLimits.get(scene);
        if (configured != null) {
            return configured;
        }
        Integer fallback = DEFAULT_SCENE_LIMITS.get(scene);
        return fallback == null ? 0 : fallback;
    }

    private static Map<AiScene, Integer> defaultSceneLimits() {
        Map<AiScene, Integer> limits = new LinkedHashMap<>();
        limits.put(AiScene.JD_ANALYSIS, 1);
        limits.put(AiScene.RESUME_ANALYSIS, 1);
        limits.put(AiScene.QUESTION_GENERATION, 8);
        limits.put(AiScene.QUESTION_CONSISTENCY, 8);
        limits.put(AiScene.ANSWER_ANALYSIS, 3);
        limits.put(AiScene.EVALUATION, 1);
        limits.put(AiScene.PRACTICE_GENERATION, 1);
        return limits;
    }

}
