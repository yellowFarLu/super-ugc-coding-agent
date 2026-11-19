package com.dimension.codeassistant.apply;

/**
 * 冲突类型，与计划 Review Focus 一一对应。
 */
public enum ConflictType {
    DUPLICATE_VARIABLE,
    ILLEGAL_POSITION,
    UNRESOLVED_SYMBOL,
    SCOPE_VIOLATION
}
