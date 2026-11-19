package com.dimension.codeassistant.apply;

/**
 * 权限门拒绝写入。
 */
public class PermissionDeniedException extends RuntimeException {

    public PermissionDeniedException(String message) {
        super(message);
    }
}
