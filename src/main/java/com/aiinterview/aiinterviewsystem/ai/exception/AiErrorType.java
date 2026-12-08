package com.aiinterview.aiinterviewsystem.ai.exception;

import org.springframework.lang.Nullable;

/**
 * AI 调用失败的结构化分类（枚举名即 {@code ai_call_log.error_type} 存储值）。
 * 分类依据是抛出位置的异常类型判断，不依赖错误消息字符串匹配。
 */
public enum AiErrorType {

    /** Provider 配置缺失或不可用（API Key 缺失 / 模型未启用 / Mock 场景无法识别） */
    PROVIDER_CONFIG,

    /** 网络连接失败或读写超时 */
    TIMEOUT_NETWORK,

    /** 模型服务/API 请求失败（HTTP 4xx/5xx 等可可靠识别的服务端错误） */
    API_ERROR,

    /** 模型返回空响应或文本内容为空 */
    EMPTY_RESPONSE,

    /** 模型返回内容无法解析为 JSON */
    JSON_PARSE,

    /** JSON 结构无法映射为约定结构或缺少必要字段 */
    STRUCTURE_INVALID,

    /** AI 输出未通过场景业务校验（如 messageId 不一致、题型不完整） */
    BUSINESS_VALIDATION,

    /** 验收 AI 调用预算已耗尽，本次真实模型调用在发起前被拒绝（T2-C） */
    BUDGET_EXCEEDED,

    /** 无法可靠分类的未预期异常 */
    UNEXPECTED;

    /** 错误类型缺失或无法分类时的兜底摘要（如旧构造器抛出的未分类异常） */
    public static final String FALLBACK_SUMMARY = "解析失败，请稍后重试";

    /**
     * 本错误类型的固定安全摘要（面向用户，允许写入业务表）。
     * 固定文案，绝不携带异常原文、堆栈、API 响应或配置信息——
     * 技术细节只允许进入 ai_call_log 与服务端日志。
     */
    public String safeSummary() {
        return switch (this) {
            case PROVIDER_CONFIG -> "AI 服务未配置，请联系管理员检查配置";
            case TIMEOUT_NETWORK -> "AI 服务连接超时，请稍后重试";
            case API_ERROR -> "AI 服务调用失败，请稍后重试";
            case EMPTY_RESPONSE -> "AI 返回了空结果，请重试";
            case JSON_PARSE -> "AI 返回内容格式异常，请重试";
            case STRUCTURE_INVALID -> "AI 解析结果结构不完整，请重试";
            case BUSINESS_VALIDATION -> "AI 解析结果未通过校验，请重试";
            case BUDGET_EXCEEDED -> "AI 调用预算已耗尽，已拒绝本次调用";
            case UNEXPECTED -> "AI 解析失败，请稍后重试";
        };
    }

    /**
     * 安全摘要入口：错误类型缺失时返回兜底文案。
     */
    public static String safeSummaryOf(@Nullable AiErrorType errorType) {
        return errorType == null ? FALLBACK_SUMMARY : errorType.safeSummary();
    }

}
