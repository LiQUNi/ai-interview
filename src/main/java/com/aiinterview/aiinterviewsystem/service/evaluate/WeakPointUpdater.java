package com.aiinterview.aiinterviewsystem.service.evaluate;

import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 薄弱点更新器（审计 F11-2）：在报告生成事务内，按"用户 × 统一技能身份"处理新评分。
 *
 * <p><b>数据边界（legacy 全冻结）</b>：
 * <ul>
 *   <li>只处理 {@code answer_score.aggregation_state='PENDING'} 的新评分；</li>
 *   <li>历史评分（aggregation_state 为 NULL）永不查询、永不回填、永不参与聚合；</li>
 *   <li>只按 {@code weak_point.skill_identity} 匹配周期；历史 weak_point（skill_identity 为 NULL）
 *       永不被更新、合并或删除，允许与新周期并存。</li>
 * </ul>
 *
 * <p><b>确定性顺序</b>：所有评分严格按 {@code answer_score.id ASC} 逐条处理，
 * 不依赖 create_time；每处理一条评分后检查关闭条件，绝不允许把同一批评分当作集合一次性定态。
 *
 * <p><b>状态流转</b>：PENDING → ASSIGNED 为唯一允许的迁移，通过条件 UPDATE 完成并校验受影响行数；
 * 行数不一致立即抛异常，让整个报告事务回滚（不允许"周期已建但部分评分未归属"）。
 * ASSIGNED / EXCLUDED / NULL 永远不会被本类重新处理。
 *
 * <p><b>周期模型</b>：
 * <ul>
 *   <li>存在活跃周期（非 CLOSED）→ 新评分逐条归属该周期，统计按该周期实际评分集合累计；</li>
 *   <li>不存在活跃周期 → 新评分保持 PENDING 并累计，首次达到 lowCount ≥ 2 时建周期，
 *       把形成该周期的全部 PENDING 评分归属进去；</li>
 *   <li>连续通过 ≥ 3 → 关闭当前周期，后续评分重新累计（可再建新周期），
 *       新周期绝不继承上一周期统计。</li>
 * </ul>
 *
 * <p>并发兜底：同一用户的报告事务已由 users 行锁串行化；唯一索引
 * {@code uk_user_active_identity(user_id, active_identity)} 作为最后防线，
 * 冲突直接抛出并回滚整个事务，不吞异常、不重试。
 */
@Slf4j
@Component
public class WeakPointUpdater {

    private final WeakPointRuleEngine ruleEngine;

    private final AnswerScoreMapper answerScoreMapper;

    private final WeakPointMapper weakPointMapper;

    private final JsonMapper jsonMapper;

    public WeakPointUpdater(WeakPointRuleEngine ruleEngine,
                            AnswerScoreMapper answerScoreMapper,
                            WeakPointMapper weakPointMapper,
                            JsonMapper jsonMapper) {
        this.ruleEngine = ruleEngine;
        this.answerScoreMapper = answerScoreMapper;
        this.weakPointMapper = weakPointMapper;
        this.jsonMapper = jsonMapper;
    }

    /**
     * 处理指定用户的一批技能身份（报告事务内调用）。
     *
     * @param skillIdentities 本次报告写入的有效技能身份（已归一化、已通过长度检查）
     */
    public void updateForIdentities(Long userId, Set<String> skillIdentities) {
        if (skillIdentities == null || skillIdentities.isEmpty()) {
            return;
        }
        for (String identity : skillIdentities) {
            if (identity == null || identity.isBlank()) {
                continue;
            }
            processIdentity(userId, identity);
        }
    }

    /**
     * 单个技能身份的逐条状态机。
     */
    private void processIdentity(Long userId, String identity) {
        List<AnswerScore> pending = answerScoreMapper.selectPending(userId, identity);
        if (pending.isEmpty()) {
            // 没有待归属评分：不触碰任何既有周期（legacy 冻结）
            return;
        }

        WeakPoint activeRow = weakPointMapper.selectActiveByIdentity(userId, identity);
        Period period = activeRow == null
                ? null
                : Period.restore(activeRow, answerScoreMapper.selectByWeakPointId(activeRow.getId()));

        // 无活跃周期时的候选集合：形成下一个周期的 PENDING 评分（id ASC）
        List<AnswerScore> candidate = new ArrayList<>();

        for (AnswerScore score : pending) {
            if (period == null) {
                candidate.add(score);
                WeakPointRuleEngine.SkillCounters counters = ruleEngine.compute(candidate);
                if (!ruleEngine.shouldCreate(counters)) {
                    continue; // 未达到创建条件：继续保持 PENDING
                }
                period = createPeriod(userId, identity, candidate);
                candidate = new ArrayList<>();
                if (period.isClosed()) {
                    period = null; // 防御性：创建即关闭时后续评分重新累计
                }
                continue;
            }
            // 存在活跃周期：逐条归属，处理一条检查一次关闭条件
            assignToPeriod(score, userId, identity, period.row().getId());
            period.add(score);
            persistPeriodState(period);
            if (period.isClosed()) {
                period = null;
            }
        }
    }

    /**
     * 创建新周期并把"形成该周期的全部 PENDING 评分"归属进去。
     * 受影响行数必须与预期集合大小一致，否则抛异常回滚整个事务。
     */
    private Period createPeriod(Long userId, String identity, List<AnswerScore> seedScores) {
        WeakPointRuleEngine.SkillCounters counters = ruleEngine.compute(seedScores);
        String displaySkill = seedScores.get(0).getSkill();
        LocalDateTime now = LocalDateTime.now();

        WeakPoint row = new WeakPoint();
        row.setUserId(userId);
        row.setSkill(displaySkill);
        row.setSkillIdentity(identity);
        row.setWeaknessType(ruleEngine.deriveWeaknessType(lowScoresMostRecentFirst(seedScores)));
        row.setDescription(buildDescription(displaySkill, counters));
        row.setEvidenceSummary(buildEvidenceSummary(lowScoresMostRecentFirst(seedScores)));
        // 先以 ACTIVE 建行，最终状态由 persistPeriodState 按规则引擎确定（ACTIVE / IMPROVING / CLOSED）
        row.setStatus(WeakPoint.STATUS_ACTIVE);
        row.setLowScoreCount(counters.lowCount());
        row.setHighScoreCount(counters.highCount());
        row.setConsecutivePassCount(counters.consecutivePassCount());
        row.setLastScoreId(counters.lastScoreId());
        row.setLastScoreValue(counters.lastScoreValue());
        row.setCreateTime(now);
        row.setUpdateTime(now);
        // 唯一索引冲突（并发兜底）直接抛出，由上层让整个事务回滚；不重试、不吞异常
        weakPointMapper.insert(row);

        int expected = seedScores.size();
        int affected = 0;
        for (AnswerScore seed : seedScores) {
            affected += assignToPeriod(seed, userId, identity, row.getId());
        }
        if (affected != expected) {
            throw new IllegalStateException("PENDING 评分回填行数不一致：预期 " + expected + " 条，实际 " + affected
                    + " 条，userId=" + userId + "，identity=" + identity + "，weakPointId=" + row.getId());
        }

        Period period = Period.restore(row, seedScores);
        persistPeriodState(period);
        log.info("创建薄弱点周期：weakPointId={}，userId={}，identity={}，归属评分={} 条",
                row.getId(), userId, identity, expected);
        return period;
    }

    /**
     * 把一条 PENDING 评分归属到指定周期（条件 UPDATE + 受影响行数校验）。
     */
    private int assignToPeriod(AnswerScore score, Long userId, String identity, Long weakPointId) {
        int affected = answerScoreMapper.assignToWeakPoint(score.getId(), userId, identity, weakPointId);
        if (affected != 1) {
            throw new IllegalStateException("评分归属失败（状态或归属已被改变）：scoreId=" + score.getId()
                    + "，userId=" + userId + "，identity=" + identity + "，weakPointId=" + weakPointId
                    + "，affected=" + affected);
        }
        return affected;
    }

    /**
     * 将周期当前状态与统计写入数据库（条件更新，记录已 CLOSED 则失败并回滚）。
     * 统计全部来自该周期实际 ASSIGNED 评分集合（按 id ASC 累计），不复用任何历史计数。
     */
    private void persistPeriodState(Period period) {
        boolean shouldClose = period.isClosed()
                || period.consecutivePassCount() >= WeakPointRuleEngine.CLOSE_PASS_COUNT;
        String status = shouldClose ? WeakPoint.STATUS_CLOSED : ruleEngine.decideStatus(period.counters());
        LocalDateTime closeTime = shouldClose
                ? (period.closeTime() != null ? period.closeTime() : LocalDateTime.now())
                : null;
        LocalDateTime now = LocalDateTime.now();

        int updated = weakPointMapper.updateActivePeriodStats(
                period.row().getId(), status,
                period.lowCount(), period.highCount(), period.consecutivePassCount(),
                period.lastScoreId(), period.lastScoreValue(),
                buildEvidenceSummary(lowScoresMostRecentFirst(period.scores())),
                closeTime, now);
        if (updated != 1) {
            throw new IllegalStateException("薄弱点周期统计更新失败（记录已关闭或被并发改变）：weakPointId="
                    + period.row().getId() + "，affected=" + updated);
        }
        if (shouldClose) {
            period.markClosed(closeTime);
        }
    }

    // ==================== 周期状态 ====================

    /**
     * 内存中的周期状态：分数集合按 id ASC 累计，统计与集合严格一致。
     */
    private static final class Period {

        private final WeakPoint row;

        private final List<AnswerScore> scores;

        private int lowCount;

        private int highCount;

        private int consecutivePassCount;

        private Long lastScoreId;

        private BigDecimal lastScoreValue;

        private boolean closed;

        private LocalDateTime closeTime;

        private Period(WeakPoint row, List<AnswerScore> scores) {
            this.row = row;
            this.scores = scores;
        }

        /**
         * 从数据库恢复周期：按该周期实际归属评分（id ASC）重新累计，不信任已存计数。
         */
        static Period restore(WeakPoint row, List<AnswerScore> assignedScores) {
            Period period = new Period(row, new ArrayList<>(assignedScores));
            for (AnswerScore score : assignedScores) {
                period.apply(score);
            }
            period.closed = WeakPoint.STATUS_CLOSED.equals(row.getStatus());
            period.closeTime = row.getCloseTime();
            return period;
        }

        void add(AnswerScore score) {
            scores.add(score);
            apply(score);
        }

        private void apply(AnswerScore score) {
            BigDecimal value = score.getScore();
            if (value.compareTo(WeakPointRuleEngine.LOW_THRESHOLD) < 0) {
                lowCount++;
            }
            if (value.compareTo(WeakPointRuleEngine.HIGH_THRESHOLD) > 0) {
                highCount++;
            }
            if (value.compareTo(WeakPointRuleEngine.PASS_THRESHOLD) >= 0) {
                consecutivePassCount++;
            } else {
                consecutivePassCount = 0;
            }
            lastScoreId = score.getId();
            lastScoreValue = value;
        }

        void markClosed(LocalDateTime time) {
            this.closed = true;
            this.closeTime = time;
        }

        WeakPointRuleEngine.SkillCounters counters() {
            return new WeakPointRuleEngine.SkillCounters(
                    lowCount, highCount, consecutivePassCount, lastScoreId, lastScoreValue);
        }

        WeakPoint row() {
            return row;
        }

        List<AnswerScore> scores() {
            return scores;
        }

        int lowCount() {
            return lowCount;
        }

        int highCount() {
            return highCount;
        }

        int consecutivePassCount() {
            return consecutivePassCount;
        }

        Long lastScoreId() {
            return lastScoreId;
        }

        BigDecimal lastScoreValue() {
            return lastScoreValue;
        }

        boolean isClosed() {
            return closed;
        }

        LocalDateTime closeTime() {
            return closeTime;
        }

    }

    // ==================== 展示辅助 ====================

    /**
     * 低分记录按"最近优先"排列：严格用自增ID倒序，不依赖 create_time。
     */
    private List<AnswerScore> lowScoresMostRecentFirst(List<AnswerScore> scores) {
        return scores.stream()
                .filter(score -> score.getScore() != null
                        && score.getScore().compareTo(WeakPointRuleEngine.LOW_THRESHOLD) < 0)
                .sorted(Comparator.comparing(AnswerScore::getId, Comparator.reverseOrder()))
                .toList();
    }

    private String buildDescription(String skill, WeakPointRuleEngine.SkillCounters counters) {
        return "技能 " + skill + " 累计 " + counters.lowCount() + " 次低分（低于6分），"
                + (counters.lastScoreValue() == null ? "暂无最近评分" : "最近一次得分 " + counters.lastScoreValue());
    }

    private String buildEvidenceSummary(List<AnswerScore> lowScoresMostRecentFirst) {
        List<String> points = new ArrayList<>();
        for (AnswerScore score : lowScoresMostRecentFirst) {
            for (String weakness : parseStringArray(score.getWeaknesses())) {
                if (!weakness.isBlank() && !points.contains(weakness)) {
                    points.add(weakness);
                }
            }
            if (points.size() >= 5) {
                break;
            }
        }
        if (points.isEmpty()) {
            return null;
        }
        String summary = String.join("；", points);
        return summary.length() > 500 ? summary.substring(0, 500) : summary;
    }

    private List<String> parseStringArray(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = jsonMapper.readTree(json);
            if (!node.isArray()) {
                return List.of();
            }
            List<String> values = new ArrayList<>();
            node.forEach(item -> {
                if (item.isTextual()) {
                    values.add(item.asText());
                }
            });
            return values;
        } catch (Exception e) {
            return List.of();
        }
    }

}
