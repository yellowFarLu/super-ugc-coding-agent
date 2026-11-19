package com.dimension.codeassistant.compliance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 真实 MySQL 验证 DANGER 二次授权、参数绑定与审计失败阻断。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class ApprovalServiceIT {

    private static final ToolDefinition DROP_PROJECT =
            ToolDefinition.of("drop_project", ToolPermission.DANGER);

    @Autowired
    private ApprovalService approvalService;

    @Autowired
    private AuditLogger auditLogger;

    @Autowired
    private ApprovalTicketRepository ticketRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @BeforeEach
    void reset() {
        ticketRepository.deleteAll();
        auditEventRepository.deleteAll();
    }

    @Test
    void danger_tool_requires_ticket_and_writes_audit() {
        ApprovalResult first = approvalService.request("u1", DROP_PROJECT, Map.of("project", "p1"));

        assertThat(first.approved()).isFalse();
        assertThat(first.requiresApproval()).isTrue();
        assertThat(first.ticketId()).isNotBlank();
        assertThat(ticketRepository.count()).isEqualTo(1);
        assertThat(auditEventRepository.listByUser("u1"))
                .extracting(AuditEvent::action)
                .containsExactly("APPROVAL_REQUESTED");
    }

    @Test
    void write_tool_does_not_require_ticket() {
        ApprovalResult result = approvalService.request(
                "u1", ToolDefinition.of("apply_patch", ToolPermission.WRITE), Map.of());

        assertThat(result.approved()).isTrue();
        assertThat(result.requiresApproval()).isFalse();
        assertThat(ticketRepository.count()).isZero();
    }

    @Test
    void approval_is_owner_bound_and_execution_requires_matching_args() {
        ApprovalResult requested = approvalService.request("u1", DROP_PROJECT, Map.of("project", "p1"));

        assertThatThrownBy(() -> approvalService.approve("u2", requested.ticketId()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> approvalService.requireApproved(
                "u1", requested.ticketId(), DROP_PROJECT, Map.of("project", "p1")))
                .isInstanceOf(ApprovalRequiredException.class);

        ApprovalResult approved = approvalService.approve("u1", requested.ticketId());
        assertThat(approved.approved()).isTrue();

        approvalService.requireApproved("u1", requested.ticketId(), DROP_PROJECT, Map.of("project", "p1"));
        assertThatThrownBy(() -> approvalService.requireApproved(
                "u1", requested.ticketId(), DROP_PROJECT, Map.of("project", "p2")))
                .isInstanceOf(ApprovalRequiredException.class);
        assertThatThrownBy(() -> approvalService.approve("u1", requested.ticketId()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void audit_write_failure_is_not_swallowed() {
        AuditEvent oversized = new AuditEvent(
                "evt-1", null, "u1", "drop_project", "EXECUTED",
                Digests.sha256Prefix("args"), "OK", "R".repeat(100));

        assertThatThrownBy(() -> auditLogger.log(oversized))
                .isInstanceOf(AuditWriteException.class);
    }

    @Test
    void audit_event_validation_requires_identity_and_action() {
        AuditEvent missingUser = new AuditEvent(
                "evt-2", null, " ", "drop_project", "EXECUTED", "d", "OK", "rule");

        assertThatThrownBy(() -> auditLogger.log(missingUser))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
