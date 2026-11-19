package com.dimension.codeassistant.orchestration;

/**
 * 模型不可用（未配置密钥、网络失败、非 2xx 响应）。errorCode 用于埋点与前端提示。
 */
public class ModelUnavailableException extends RuntimeException {

    private final String errorCode;

    public ModelUnavailableException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public ModelUnavailableException(String errorCode) {
        super(errorCode);
        this.errorCode = errorCode;
    }

    public String errorCode() {
        return errorCode;
    }
}
