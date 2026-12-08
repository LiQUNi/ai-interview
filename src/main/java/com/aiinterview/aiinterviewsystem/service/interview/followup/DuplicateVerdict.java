package com.aiinterview.aiinterviewsystem.service.interview.followup;

/**
 * 问题重复检测结果。
 *
 * @param duplicate       是否判定为重复（命中即不得持久化该问题）
 * @param kind            EXACT 确定性重复 / SIMILAR 高相似度疑似重复；未重复时为 null
 * @param matchedQuestion 命中的历史问题正文（用于日志诊断）；未重复时为 null
 */
public record DuplicateVerdict(boolean duplicate, String kind, String matchedQuestion) {

    public static DuplicateVerdict unique() {
        return new DuplicateVerdict(false, null, null);
    }

    public static DuplicateVerdict exact(String matchedQuestion) {
        return new DuplicateVerdict(true, "EXACT", matchedQuestion);
    }

    public static DuplicateVerdict similar(String matchedQuestion) {
        return new DuplicateVerdict(true, "SIMILAR", matchedQuestion);
    }

}
