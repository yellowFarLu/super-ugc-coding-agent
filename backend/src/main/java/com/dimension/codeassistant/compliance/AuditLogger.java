package com.dimension.codeassistant.compliance;

import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * 审计写入：失败必须抛出，调用方不得放行高风险写操作。
 */
@Component
public class AuditLogger {

    private final AuditEventRepository repository;

    public AuditLogger(AuditEventRepository repository) {
        this.repository = repository;
    }

    public void log(AuditEvent event) {
        if (event == null || isBlank(event.userId()) || isBlank(event.toolName())
                || isBlank(event.action()) || isBlank(event.result())) {
            throw new IllegalArgumentException("audit event is missing required fields");
        }
        try {
            repository.insert(event);
        } catch (DataAccessException ex) {
            throw new AuditWriteException("audit write failed for " + event.action(), ex);
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
