package ph.quickdish.api.audit;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What the audit screen reads. A row names the act, when it happened, who performed it, the roles they held at
 * that moment, what it was performed on, and the manager who approved it when it took an override.
 *
 * <p>It carries no restaurant id, no email, no diner name, no ID reference, no token, no storage key and no
 * provider identifier. {@code OpenApiContractTest} screens the schema for those names; this is the Java side of
 * the same rule.
 */
public final class AuditViews {

    private AuditViews() {
    }

    /**
     * The member who performed the act, with the roles they held at that moment: a current role list cannot answer
     * what someone was allowed to do last March, which is the question an auditor asks.
     */
    public record AuditActorView(UUID id, String displayName, List<String> roles) {
    }

    /** The manager who authorised an act they did not perform. */
    public record AuditOverrideApprovalView(UUID grantId, UUID managerId, String managerDisplayName) {
    }

    /** One recorded act. */
    public record AuditEventView(UUID id, Instant occurredAt, String event, String category, String source,
            AuditActorView actor, String subjectType, UUID subjectId, String subjectLabel,
            Map<String, Object> details, AuditOverrideApprovalView overrideApprovedBy, String requestId) {
    }

    /** One page, in the shape every other staff list in this product pages by. */
    public record AuditEventPageView(List<AuditEventView> items, int page, int size, long totalElements,
            int totalPages) {
    }
}
