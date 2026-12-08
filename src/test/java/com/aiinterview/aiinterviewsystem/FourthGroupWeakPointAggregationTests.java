package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.service.evaluate.WeakPointUpdater;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 薄弱点聚合状态机测试（审计 F11-2）：真实 MySQL 8.0.46 + 真实 Mapper + 真实事务。
 *
 * <p>覆盖：
 * <ul>
 *   <li>身份统一（大小写变体归入同一周期）；</li>
 *   <li>PENDING 逐条处理、id ASC、创建/关闭边界、新周期从零累计；</li>
 *   <li>legacy 全冻结（历史评分不回填、历史 weak_point 不更新不合并、可并存）；</li>
 *   <li>状态单向流转（ASSIGNED 不可回退/转移、EXCLUDED 不可重新纳入）；</li>
 *   <li>CHECK 约束与唯一索引兜底。</li>
 * </ul>
 *
 * <p>所有数据在测试事务内回滚，不触碰开发库；测试库由 DatabaseIsolationGuard 保证。
 */
class FourthGroupWeakPointAggregationTests extends BaseFlowTest {

    private static final String IDENTITY_JAVA = "java";

    private static final String IDENTITY_MYSQL = "mysql";

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private WeakPointMapper weakPointMapper;

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    @Autowired
    private WeakPointUpdater weakPointUpdater;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Long sessionId;

    private final AtomicLong messageIdSeq = new AtomicLong(9_000_000L);

    @BeforeEach
    void setUpAggregation() {
        LocalDateTime now = LocalDateTime.now();
        InterviewSession session = new InterviewSession();
        session.setUserId(testUserId);
        session.setJobDescriptionVersionId(jdVersionId);
        session.setResumeId(resumeId);
        session.setStatus("END");
        session.setEndTime(now);
        session.setCreateTime(now);
        session.setUpdateTime(now);
        interviewSessionMapper.insert(session);
        sessionId = session.getId();
    }

    // ==================== 创建阈值与身份统一 ====================

    @Test
    void lowCountThresholdCreatesPeriodAndUnifiesIdentityVariants() {
        AnswerScore first = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        insertScore("JAVA", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "4.0");
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        List<WeakPoint> rows = weakPoints();
        assertEquals(1, rows.size());
        WeakPoint row = rows.get(0);
        assertEquals(IDENTITY_JAVA, row.getSkillIdentity(), "大小写变体必须归入同一技能身份");
        assertEquals("Java", row.getSkill(), "展示名沿用首次写入的原始技能");
        assertEquals(WeakPoint.STATUS_ACTIVE, row.getStatus());
        assertEquals(2, row.getLowScoreCount());
        assertEquals(0, row.getHighScoreCount());
        assertEquals(0, row.getConsecutivePassCount());

        List<AnswerScore> assigned = answerScoreMapper.selectByWeakPointId(row.getId());
        assertEquals(2, assigned.size());
        assertTrue(assigned.stream().allMatch(score -> AnswerScore.AGGREGATION_ASSIGNED.equals(score.getAggregationState())));
        assertEquals(first.getId(), assigned.get(0).getId());
    }

    @Test
    void singleLowScoreStaysPendingAndCreatesNothing() {
        AnswerScore score = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        assertTrue(weakPoints().isEmpty());
        AnswerScore reloaded = answerScoreMapper.selectById(score.getId());
        assertEquals(AnswerScore.AGGREGATION_PENDING, reloaded.getAggregationState());
        assertNull(reloaded.getWeakPointId());
    }

    // ==================== 逐条处理与关闭边界 ====================

    @Test
    void existingActivePeriodReceivesScoresAndClosesAtThirdConsecutivePass() {
        insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "4.0");
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        List<AnswerScore> passes = List.of(
                insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "8.0"),
                insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "8.0"),
                insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "8.0"),
                insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "8.0"));
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        WeakPoint row = weakPoints().get(0);
        assertEquals(WeakPoint.STATUS_CLOSED, row.getStatus());
        assertEquals(3, row.getConsecutivePassCount(), "第 3 次连续通过立即关闭，不得继续累计到 4");
        assertEquals(3, row.getHighScoreCount());
        assertEquals(passes.get(2).getId(), row.getLastScoreId());

        assertEquals(AnswerScore.AGGREGATION_ASSIGNED,
                answerScoreMapper.selectById(passes.get(2).getId()).getAggregationState());
        AnswerScore fourth = answerScoreMapper.selectById(passes.get(3).getId());
        assertEquals(AnswerScore.AGGREGATION_PENDING, fourth.getAggregationState(),
                "关闭后的评分必须进入新周期 PENDING，不得归属已关闭周期");
        assertNull(fourth.getWeakPointId());
    }

    @Test
    void sameBatchCrossesCreateAndCloseBoundary() {
        // 规范场景 C：S1=5, S2=4, S3=8, S4=8, S5=8, S6=5（同一批待处理评分）
        AnswerScore s1 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        AnswerScore s2 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "4.0");
        AnswerScore s3 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "8.0");
        AnswerScore s4 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "8.0");
        AnswerScore s5 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "8.0");
        AnswerScore s6 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");

        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        List<WeakPoint> rows = weakPoints();
        assertEquals(1, rows.size(), "S6 低分未达 2 次，不得新建第二个周期");
        WeakPoint row = rows.get(0);
        assertEquals(WeakPoint.STATUS_CLOSED, row.getStatus());
        assertEquals(2, row.getLowScoreCount(), "关闭周期只统计 S1、S2 两次低分");
        assertEquals(3, row.getHighScoreCount());
        assertEquals(3, row.getConsecutivePassCount());
        assertEquals(s5.getId(), row.getLastScoreId(), "关闭周期的最后一条评分必须是 S5");

        for (AnswerScore assigned : List.of(s1, s2, s3, s4, s5)) {
            AnswerScore reloaded = answerScoreMapper.selectById(assigned.getId());
            assertEquals(AnswerScore.AGGREGATION_ASSIGNED, reloaded.getAggregationState());
            assertEquals(row.getId(), reloaded.getWeakPointId());
        }
        AnswerScore sixth = answerScoreMapper.selectById(s6.getId());
        assertEquals(AnswerScore.AGGREGATION_PENDING, sixth.getAggregationState());
        assertNull(sixth.getWeakPointId(), "关闭后的 S6 不得归属已关闭周期");
    }

    @Test
    void newPeriodAfterCloseStartsFromZeroAndKeepsOldRowIntact() {
        for (String score : List.of("5.0", "4.0", "8.0", "8.0", "8.0", "5.0")) {
            insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, score);
        }
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));
        WeakPoint closed = weakPoints().get(0);

        // 新周期：两次低分（其中一条是上一批遗留的 S6 + 一条新低分）
        insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "4.0");
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        List<WeakPoint> rows = weakPoints();
        assertEquals(2, rows.size(), "关闭后再次达到创建条件必须新建周期行");
        WeakPoint reopened = rows.stream()
                .filter(row -> !row.getId().equals(closed.getId()))
                .findFirst().orElseThrow();
        assertEquals(WeakPoint.STATUS_ACTIVE, reopened.getStatus());
        assertEquals(2, reopened.getLowScoreCount(), "新周期从零累计，不得继承旧周期的低分计数");
        assertEquals(0, reopened.getHighScoreCount());
        assertEquals(0, reopened.getConsecutivePassCount());

        WeakPoint closedReloaded = weakPointMapper.selectById(closed.getId());
        assertEquals(WeakPoint.STATUS_CLOSED, closedReloaded.getStatus(), "旧周期不得被新周期修改");
        assertEquals(2, closedReloaded.getLowScoreCount());
    }

    /**
     * P4（提交前审查遗留项）：PENDING 重放顺序必须严格按 {@code answer_score.id ASC}，
     * 不得依赖 {@code create_time}。
     *
     * <p>构造五条评分，其 id 与 create_time 完全逆序（id 越小，create_time 越晚），
     * 两种排序会得出**不同结论**，因此本用例能真正区分实现，而不是只检查 SQL 文本：
     * <ul>
     *   <li>按 id ASC（正确）：8,8,8,5,4 → 一次创建，low=2 / high=3 / 连续通过=0，
     *       状态 IMPROVING，lastScoreId 指向 id 最大的那条（4 分）；</li>
     *   <li>按 create_time ASC（错误）：4,5,8,8,8 → 先创建（low=2），再连续三次通过 → CLOSED，
     *       lastScoreId 指向 create_time 最晚的那条（id 最小的 8 分）。</li>
     * </ul>
     *
     * <p>数据由测试事务回滚，不触碰历史业务数据。
     */
    @Test
    void pendingReplayFollowsIdAscendingNotCreateTime() {
        LocalDateTime base = LocalDateTime.of(2026, 1, 1, 12, 0);
        // 按插入顺序 id 递增；create_time 递减，与 id 严格逆序
        AnswerScore s1 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "8.0", base.plusMinutes(40));
        AnswerScore s2 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "8.0", base.plusMinutes(30));
        AnswerScore s3 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "8.0", base.plusMinutes(20));
        AnswerScore s4 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0", base.plusMinutes(10));
        AnswerScore s5 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "4.0", base);

        // 前置断言：确认测试数据确实是"id 递增 + create_time 递减"
        assertTrue(s1.getId() < s2.getId() && s2.getId() < s3.getId()
                        && s3.getId() < s4.getId() && s4.getId() < s5.getId(),
                "测试数据的 id 必须严格递增");
        assertTrue(s1.getCreateTime().isAfter(s5.getCreateTime()),
                "测试数据的 create_time 必须与 id 逆序");

        // 通过真实 Mapper 查询 + 真实聚合逻辑验证顺序
        List<AnswerScore> pending = answerScoreMapper.selectPending(testUserId, IDENTITY_JAVA);
        assertEquals(List.of(s1.getId(), s2.getId(), s3.getId(), s4.getId(), s5.getId()),
                pending.stream().map(AnswerScore::getId).toList(),
                "selectPending 必须按 id ASC 返回，不得按 create_time");

        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        List<WeakPoint> rows = weakPoints();
        assertEquals(1, rows.size(), "五条评分应形成且仅形成一个周期");
        WeakPoint row = rows.get(0);

        assertEquals(2, row.getLowScoreCount());
        assertEquals(3, row.getHighScoreCount());
        assertEquals(0, row.getConsecutivePassCount(),
                "按 id 顺序最后一条是 4 分，连续通过必须归零；"
                        + "若按 create_time 排序会把三条 8 分排在末尾并误判为连续通过 3 次");
        assertEquals(WeakPoint.STATUS_IMPROVING, row.getStatus(),
                "high=3 判定为改善中；若按 create_time 会误判为 CLOSED");
        assertEquals(s5.getId(), row.getLastScoreId(), "最后处理的必须是 id 最大的评分");
        assertEquals(0, new BigDecimal("4.0").compareTo(row.getLastScoreValue()));

        // 统计必须与"实际归属该周期的评分集合"一致
        assertEquals(5, answerScoreMapper.selectByWeakPointId(row.getId()).size());
        for (AnswerScore score : List.of(s1, s2, s3, s4, s5)) {
            AnswerScore reloaded = answerScoreMapper.selectById(score.getId());
            assertEquals(AnswerScore.AGGREGATION_ASSIGNED, reloaded.getAggregationState());
            assertEquals(row.getId(), reloaded.getWeakPointId());
        }
    }

    @Test
    void consecutivePassIsNotMonotonicAcrossBatch() {        insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        // [8,8,8] = 3 次通过 → 关闭；随后 5 中断（但已关闭，进入新周期）；再 8 → 新周期连续 1
        for (String score : List.of("8.0", "8.0", "8.0", "5.0", "8.0")) {
            insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, score);
        }
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        WeakPoint closed = weakPoints().stream()
                .filter(row -> WeakPoint.STATUS_CLOSED.equals(row.getStatus()))
                .findFirst().orElseThrow();
        assertEquals(3, closed.getConsecutivePassCount());

        // 新周期仍在 PENDING（只有 1 次低分 + 1 次高分，未达创建条件）
        assertEquals(1, weakPoints().size());
    }

    // ==================== legacy 全冻结 ====================

    @Test
    void legacyScoresAreNeverAggregatedOrBackfilled() {
        // 历史评分：aggregation_state / skill_identity 均为 NULL（本列上线前生成）
        AnswerScore legacy1 = insertScore("Java", null, null, "4.0");
        AnswerScore legacy2 = insertScore("Java", null, null, "4.0");

        insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        assertTrue(weakPoints().isEmpty(), "历史低分不得参与新周期累计（新评分只有 1 次低分）");

        insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        WeakPoint row = weakPoints().get(0);
        assertEquals(2, row.getLowScoreCount(), "新周期从零累计，不得把历史评分计入");

        for (AnswerScore legacy : List.of(legacy1, legacy2)) {
            AnswerScore reloaded = answerScoreMapper.selectById(legacy.getId());
            assertNull(reloaded.getSkillIdentity(), "历史评分不得回填 skill_identity");
            assertNull(reloaded.getAggregationState(), "历史评分不得回填 aggregation_state");
            assertNull(reloaded.getWeakPointId(), "历史评分不得被归属周期");
            assertEquals(0, new BigDecimal("4.0").compareTo(reloaded.getScore()), "历史评分值不得被修改");
        }
    }

    @Test
    void legacyWeakPointIsNotUpdatedMergedOrDeletedAndCoexistsWithNewPeriod() {
        AnswerScore legacyScore = insertScore("Java", null, null, "4.0");
        WeakPoint legacy = new WeakPoint();
        legacy.setUserId(testUserId);
        legacy.setSkill("Java");
        legacy.setSkillIdentity(null);
        legacy.setWeaknessType("DEPTH");
        legacy.setDescription("历史薄弱点");
        legacy.setStatus(WeakPoint.STATUS_ACTIVE);
        legacy.setLowScoreCount(9);
        legacy.setHighScoreCount(1);
        legacy.setConsecutivePassCount(1);
        legacy.setLastScoreId(legacyScore.getId());
        legacy.setLastScoreValue(new BigDecimal("4.0"));
        legacy.setCreateTime(LocalDateTime.now());
        legacy.setUpdateTime(LocalDateTime.now());
        weakPointMapper.insert(legacy);

        insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));

        List<WeakPoint> rows = weakPoints();
        assertEquals(2, rows.size(), "legacy 与新周期必须并存");

        WeakPoint legacyReloaded = weakPointMapper.selectById(legacy.getId());
        assertNull(legacyReloaded.getSkillIdentity(), "legacy 的 skill_identity 必须保持 NULL");
        assertEquals(WeakPoint.STATUS_ACTIVE, legacyReloaded.getStatus());
        assertEquals(9, legacyReloaded.getLowScoreCount(), "legacy 计数不得被新周期修改");
        assertEquals(1, legacyReloaded.getHighScoreCount());
        assertEquals(legacyScore.getId(), legacyReloaded.getLastScoreId());

        WeakPoint created = rows.stream()
                .filter(row -> !row.getId().equals(legacy.getId()))
                .findFirst().orElseThrow();
        assertEquals(IDENTITY_JAVA, created.getSkillIdentity());
        assertEquals(2, created.getLowScoreCount(), "新周期不得继承 legacy 计数");
    }

    // ==================== 状态单向流转 ====================

    @Test
    void assignedScoreCannotBeReassignedOrReverted() {
        AnswerScore s1 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        AnswerScore s2 = insertScore("Java", IDENTITY_JAVA, AnswerScore.AGGREGATION_PENDING, "5.0");
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));
        WeakPoint period = weakPoints().get(0);

        // 已 ASSIGNED：再次归属（同周期或其他周期）必须 0 行受影响
        assertEquals(0, answerScoreMapper.assignToWeakPoint(
                s1.getId(), testUserId, IDENTITY_JAVA, period.getId()));
        assertEquals(0, answerScoreMapper.assignToWeakPoint(
                s1.getId(), testUserId, IDENTITY_JAVA, period.getId() + 999));
        // 状态保持 ASSIGNED，归属不变
        AnswerScore reloaded = answerScoreMapper.selectById(s1.getId());
        assertEquals(AnswerScore.AGGREGATION_ASSIGNED, reloaded.getAggregationState());
        assertEquals(period.getId(), reloaded.getWeakPointId());

        // selectPending 不再返回已归属评分
        List<AnswerScore> pending = answerScoreMapper.selectPending(testUserId, IDENTITY_JAVA);
        assertTrue(pending.isEmpty());
        assertTrue(s2.getId() > s1.getId(), "同一批评分 id 单调递增");
    }

    @Test
    void excludedScoresNeverParticipateInAggregation() {
        AnswerScore excluded1 = insertScore("Java", null, AnswerScore.AGGREGATION_EXCLUDED, "4.0");
        AnswerScore excluded2 = insertScore("Java", null, AnswerScore.AGGREGATION_EXCLUDED, "4.0");

        assertTrue(answerScoreMapper.selectPending(testUserId, IDENTITY_JAVA).isEmpty(),
                "EXCLUDED 不得被 selectPending 命中");
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));
        assertTrue(weakPoints().isEmpty());

        // EXCLUDED 永久不可重新纳入：任何归属尝试都必须失败
        assertEquals(0, answerScoreMapper.assignToWeakPoint(
                excluded1.getId(), testUserId, IDENTITY_JAVA, 1L));
        assertEquals(AnswerScore.AGGREGATION_EXCLUDED,
                answerScoreMapper.selectById(excluded1.getId()).getAggregationState());
        assertNull(answerScoreMapper.selectById(excluded2.getId()).getWeakPointId());
    }

    @Test
    void nullStateRowsAreInvisibleToPendingQuery() {
        insertScore("Java", null, null, "5.0");
        assertTrue(answerScoreMapper.selectPending(testUserId, IDENTITY_JAVA).isEmpty());
        weakPointUpdater.updateForIdentities(testUserId, Set.of(IDENTITY_JAVA));
        assertTrue(weakPoints().isEmpty());
    }

    // ==================== 数据库约束 ====================

    @Test
    void checkConstraintRejectsIllegalFieldCombinations() {
        // 先建一条真实周期行，确保"带 weak_point_id"的用例只会被 CHECK 拒绝，而不是被外键拒绝
        WeakPoint anchor = newWeakPoint("Java", IDENTITY_JAVA, WeakPoint.STATUS_ACTIVE);
        weakPointMapper.insert(anchor);
        Long validWeakPointId = anchor.getId();

        assertCheckRejected(null, AnswerScore.AGGREGATION_PENDING, null, "PENDING 缺少身份");
        assertCheckRejected(null, AnswerScore.AGGREGATION_PENDING, validWeakPointId, "PENDING 不得带 weak_point_id");
        assertCheckRejected(IDENTITY_JAVA, AnswerScore.AGGREGATION_ASSIGNED, null, "ASSIGNED 必须有 weak_point_id");
        assertCheckRejected(IDENTITY_JAVA, AnswerScore.AGGREGATION_EXCLUDED, validWeakPointId, "EXCLUDED 不得带 weak_point_id");
        assertCheckRejected(IDENTITY_JAVA, null, null, "NULL 状态不得带身份");
        assertCheckRejected("", AnswerScore.AGGREGATION_PENDING, null, "空字符串身份必须被拒绝");
        assertCheckRejected(IDENTITY_JAVA, "BOGUS", null, "非法枚举值必须被拒绝");
    }

    @Test
    void uniqueIndexRejectsSecondActiveRowForSameIdentity() {
        WeakPoint first = newWeakPoint("Java", IDENTITY_JAVA, WeakPoint.STATUS_ACTIVE);
        weakPointMapper.insert(first);

        WeakPoint second = newWeakPoint("JAVA", IDENTITY_JAVA, WeakPoint.STATUS_ACTIVE);
        assertThrows(DuplicateKeyException.class, () -> weakPointMapper.insert(second),
                "同一用户同一技能身份最多一条非 CLOSED 记录");

        // CLOSED 记录不占用活跃唯一键，可以并存
        WeakPoint closed = newWeakPoint("Java", IDENTITY_JAVA, WeakPoint.STATUS_CLOSED);
        closed.setCloseTime(LocalDateTime.now());
        weakPointMapper.insert(closed);
        assertEquals(2, weakPoints().size());
    }

    // ==================== 辅助方法 ====================

    private List<WeakPoint> weakPoints() {
        return weakPointMapper.selectList(new LambdaQueryWrapper<WeakPoint>()
                .eq(WeakPoint::getUserId, testUserId)
                .orderByAsc(WeakPoint::getId));
    }

    private AnswerScore insertScore(String skill, String identity, String state, String score) {
        return insertScore(skill, identity, state, score, LocalDateTime.now());
    }

    /**
     * 指定 create_time 的重载（P4 顺序专项测试用）：用于构造
     * "id 顺序与 create_time 顺序相反"的数据，验证重放严格按 id 而非时间戳。
     */
    private AnswerScore insertScore(String skill, String identity, String state, String score,
                                    LocalDateTime createTime) {
        AnswerScore entity = new AnswerScore();
        entity.setSessionId(sessionId);
        entity.setUserId(testUserId);
        entity.setMessageId(messageIdSeq.incrementAndGet());
        entity.setSkill(skill);
        entity.setSkillIdentity(identity);
        entity.setAggregationState(state);
        entity.setWeakPointId(null);
        entity.setCapabilityLevel("L2");
        entity.setScore(new BigDecimal(score));
        entity.setConfidence(new BigDecimal("0.900"));
        entity.setReasoning("测试评分");
        entity.setWeaknesses("[\"细节不足\"]");
        entity.setCreateTime(createTime);
        answerScoreMapper.insert(entity);
        assertNotNull(entity.getId());
        return entity;
    }

    private WeakPoint newWeakPoint(String skill, String identity, String status) {
        WeakPoint row = new WeakPoint();
        row.setUserId(testUserId);
        row.setSkill(skill);
        row.setSkillIdentity(identity);
        row.setWeaknessType("DEPTH");
        row.setDescription("测试薄弱点");
        row.setStatus(status);
        row.setLowScoreCount(2);
        row.setHighScoreCount(0);
        row.setConsecutivePassCount(0);
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        return row;
    }

    private void assertCheckRejected(String identity, String state, Long weakPointId, String message) {
        // MySQL CHECK 违反（error 3819）在 Spring 中映射为 UncategorizedSQLException，
        // 与 DataIntegrityViolationException 同属 DataAccessException，故按父类型断言并校验约束名
        DataAccessException exception = assertThrows(DataAccessException.class,
                () -> jdbcTemplate.update("""
                                INSERT INTO answer_score
                                    (session_id, user_id, message_id, skill, capability_level, score, confidence,
                                     reasoning, create_time, skill_identity, aggregation_state, weak_point_id)
                                VALUES (?, ?, ?, 'Java', 'L2', 5.0, 0.900, '约束测试', NOW(), ?, ?, ?)
                                """,
                        sessionId, testUserId, messageIdSeq.incrementAndGet(), identity, state, weakPointId),
                message);
        assertTrue(exception.getMessage() != null
                        && exception.getMessage().contains("chk_answer_score_aggregation_state"),
                "必须由 CHECK 约束拒绝：" + message + "，实际：" + exception.getMessage());
    }

}
