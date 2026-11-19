package com.dimension.codeassistant.snapshot;

/**
 * 并发写同一工程时，版本与预期不一致。
 */
public class OptimisticLockException extends RuntimeException {

    public OptimisticLockException(String message) {
        super(message);
    }
}
