package com.aiinterview.aiinterviewsystem.service.interview.skill;

/**
 * JD 技能重要程度（内部统一枚举）。
 *
 * 持久化仍沿用项目既有中文值（高/中/低），见 {@link #persistedValue()}，
 * 不引入新的数据库枚举或迁移。
 */
public enum Importance {

    HIGH("高", 3),
    MEDIUM("中", 2),
    LOW("低", 1);

    private final String persistedValue;

    private final int rank;

    Importance(String persistedValue, int rank) {
        this.persistedValue = persistedValue;
        this.rank = rank;
    }

    /**
     * 持久化/展示用的原始值（与 JD 分析结果中的既有取值一致）。
     */
    public String persistedValue() {
        return persistedValue;
    }

    /**
     * 排序权重：高 3 > 中 2 > 低 1。
     */
    public int rank() {
        return rank;
    }

    /**
     * 是否为"高"重要程度（唯一参与技能覆盖统计的等级）。
     */
    public boolean isHigh() {
        return this == HIGH;
    }

}
