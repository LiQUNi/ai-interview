package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.practice.prompt.PracticePrompts;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 练习生成 Prompt 质量锚点测试（U 层，不启动 Spring、不调用模型）。
 *
 * 锁定 F-10 的 Prompt 规则：技能锚点、版本适用性、技术前提、防编造、待核验、
 * 三题型答案结构、题目与答案一致性、证据边界；同时锁定结构化契约与 Mock 场景路由关键词不被破坏。
 */
class PracticePromptsTests {

    private final String prompt = PracticePrompts.PRACTICE_SYSTEM;

    /** 其他 Mock 场景的识别关键词：练习 Prompt 中出现任一都会导致路由漂移 */
    private static final List<String> OTHER_SCENE_KEYWORDS = List.of(
            "综合评分", "对当前问题的回答", "下一个面试问题", "解析候选人简历", "解析岗位 JD", "题目技能一致性");

    @Test
    void keepsPracticeSceneKeyword() {
        assertTrue(prompt.contains("面试辅导教练"), "必须保留练习场景识别关键词");
    }

    @Test
    void keepsStructuredJsonContract() {
        assertTrue(prompt.contains("\"questions\""), "必须保留 questions 根字段");
        assertTrue(prompt.contains("\"questionType\""), "必须保留 questionType 字段");
        assertTrue(prompt.contains("\"title\""), "必须保留 title 字段");
        assertTrue(prompt.contains("\"questionContent\""), "必须保留 questionContent 字段");
        assertTrue(prompt.contains("\"trainingGoal\""), "必须保留 trainingGoal 字段");
        assertTrue(prompt.contains("\"referenceAnswerPoints\""), "必须保留 referenceAnswerPoints 字段");
        assertFalse(prompt.contains("```"), "不得输出 markdown 代码块示例");
    }

    @Test
    void requiresExactlyThreeQuestionTypes() {
        assertTrue(prompt.contains("CONCEPT"));
        assertTrue(prompt.contains("PRINCIPLE"));
        assertTrue(prompt.contains("SCENARIO"));
        assertTrue(prompt.contains("恰好 3 题"), "必须保留恰好三题的硬约束");
    }

    @Test
    void requiresVersionApplicability() {
        assertTrue(prompt.contains("版本适用性"), "必须具备版本适用性规则");
        assertTrue(prompt.contains("Java/JDK"), "版本规则必须点名 Java/JDK");
        assertTrue(prompt.contains("MySQL"), "版本规则必须点名 MySQL");
        assertTrue(prompt.contains("Spring Boot"), "版本规则必须点名 Spring Boot");
        assertTrue(prompt.contains("必须明确区分"), "不同版本行为不一致时必须区分");
    }

    @Test
    void requiresTechnicalPrerequisitesAndMechanism() {
        assertTrue(prompt.contains("技术前提"), "必须具备技术前提规则");
        assertTrue(prompt.contains("机制"), "必须要求说明机制");
        assertTrue(prompt.contains("生效前提"), "必须要求说明生效前提");
        assertTrue(prompt.contains("取舍理由"), "场景题必须给出取舍理由");
    }

    @Test
    void forbidsFabrication() {
        assertTrue(prompt.contains("不得编造"), "必须具备防编造规则");
        assertTrue(prompt.contains("API"));
        assertTrue(prompt.contains("注解"));
        assertTrue(prompt.contains("配置项"));
        assertFalse(prompt.contains("skillIdentity"), "不得引入技能身份字段");
    }

    @Test
    void allowsExplicitPendingVerificationButForbidsCamouflage() {
        assertTrue(prompt.contains("待核验"), "不确定内容必须允许标注待核验");
        assertTrue(prompt.contains("不得把不确定内容伪装成确定事实"), "不得把不确定内容伪装成确定事实");
        assertTrue(prompt.contains("直接省略"), "不确定内容也允许省略");
    }

    @Test
    void requiresAnswerPointsStructureAndConsistency() {
        assertTrue(prompt.contains("至少 1 条"), "参考答案要点至少一条");
        assertTrue(prompt.contains("空数组"), "必须禁止空数组");
        assertTrue(prompt.contains("null 元素"), "必须禁止 null 元素");
        assertTrue(prompt.contains("答案要点必须直接对应本题问法"), "答案要点必须与题目一致");
        assertTrue(prompt.contains("不得答非所问"), "不得答非所问");
    }

    @Test
    void boundsEvidenceScope() {
        assertTrue(prompt.contains("证据摘要"), "必须声明证据来源边界");
        assertTrue(prompt.contains("不得虚构"), "不得虚构候选人经历");
        assertFalse(prompt.contains("targetSkill"), "不得引入 targetSkill 字段");
        assertFalse(prompt.contains("sessionId"), "不得引入 sessionId 字段");
        assertFalse(prompt.contains("answerStructure"), "不得引入答案结构字段");
    }

    @Test
    void doesNotContainOtherSceneKeywords() {
        for (String keyword : OTHER_SCENE_KEYWORDS) {
            assertFalse(prompt.contains(keyword), "练习 Prompt 不得包含其他场景关键词：" + keyword);
        }
    }

}
