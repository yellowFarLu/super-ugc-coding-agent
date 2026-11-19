package com.dimension.codeassistant.context;

/**
 * 编辑器 bridge 出错（宿主不可达、非法位置、重复变量等）。code 为宿主返回的稳定错误码。
 */
public class EditorBridgeException extends RuntimeException {

    private final String code;

    public EditorBridgeException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
