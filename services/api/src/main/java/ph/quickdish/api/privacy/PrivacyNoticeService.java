package ph.quickdish.api.privacy;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.privacy.PrivacyViews.PrivacyNoticeDocumentView;
import ph.quickdish.api.privacy.PrivacyViews.PrivacyNoticeStateView;
import ph.quickdish.api.tenant.PrivacyPolicyStore;
import ph.quickdish.api.tenant.PrivacyPolicyStore.ControllerIdentity;
import ph.quickdish.api.tenant.PrivacyPolicyStore.NoticeState;

/**
 * Reading and publishing the restaurant's privacy notice.
 *
 * <p>There is nothing to author, so publication is a decision rather than a document: the administrator records
 * that this restaurant publishes the version the build ships. What publication needs is somebody to contact, which
 * is why a missing Data Protection Officer is the one refusal here.
 */
@Service
public class PrivacyNoticeService {

    private static final Logger LOG = LoggerFactory.getLogger(PrivacyNoticeService.class);

    /** The stable slug a client branches on when the notice cannot be published yet. */
    private static final String NOTICE_UNPUBLISHED = "privacy-notice-unpublished";

    private static final String NOT_FOUND_DETAIL = "The requested resource was not found.";

    private final PrivacyPolicyStore policies;
    private final AuditTrail audit;
    private final Clock clock;

    PrivacyNoticeService(PrivacyPolicyStore policies, AuditTrail audit, Clock clock) {
        this.policies = policies;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * The notice rendered with this restaurant's own facts, so the console previews exactly what a diner reads.
     * A restaurant that has published nothing still reads a document, with the officer block absent: an
     * unpublished notice never stops a Senior Citizen or PWD discount being claimed.
     */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @Transactional(readOnly = true)
    public PrivacyNoticeDocumentView read() {
        TenantId tenant = TenantContext.requireTenantId();
        ControllerIdentity controller = controller(tenant);
        PrivacyNotice.Document document = PrivacyNotice.render(controller);
        return new PrivacyNoticeDocumentView(PrivacyNotice.VERSION, controller.publishedVersion(),
                controller.publishedAt(), publisher(tenant), controller.dpo() != null,
                document.controllerName(), document.retentionYears(), document.dpo(), document.sections());
    }

    /**
     * Records that this restaurant publishes the version this build ships. Idempotent: publishing a version
     * already published answers with the state as it stands and writes nothing.
     *
     * @throws ApiProblemException 404 when the restaurant row is gone; 409
     *         {@code privacy-notice-unpublished} when no officer name and address are stored, because a notice
     *         that names nobody to contact answers no data subject
     */
    @PreAuthorize("hasAuthority('PERM_PRIVACY_WRITE')")
    @Transactional
    public PrivacyNoticeStateView publish() {
        TenantId tenant = TenantContext.requireTenantId();
        CurrentStaff actor = CurrentStaff.current();
        NoticeState before = policies.noticeState(tenant).orElseThrow(this::tenantMissing);
        if (!before.dpoContactPresent()) {
            LOG.info("Privacy notice publication refused: no Data Protection Officer contact is stored");
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "Add a Data Protection Officer contact before publishing.", NOTICE_UNPUBLISHED);
        }
        NoticeState after = policies
                .publishNotice(tenant, PrivacyNotice.VERSION, actor.userId(), clock.instant())
                .orElseThrow(this::tenantMissing);
        if (!PrivacyNotice.VERSION.equals(before.publishedVersion())) {
            audit.record(AuditEvent.PRIVACY_NOTICE_PUBLISHED, tenant.value(), null,
                    AuditDetails.of(AuditEvent.PRIVACY_NOTICE_PUBLISHED)
                            .text("noticeVersion", PrivacyNotice.VERSION)
                            .flag("dpoContactPresent", true)
                            .build());
            LOG.info("Privacy notice published version={}", PrivacyNotice.VERSION);
        }
        return state(after);
    }

    private ControllerIdentity controller(TenantId tenant) {
        return policies.controllerFor(tenant).orElseThrow(this::tenantMissing);
    }

    private java.util.UUID publisher(TenantId tenant) {
        return policies.noticeState(tenant).map(NoticeState::publishedBy).orElse(null);
    }

    private static PrivacyNoticeStateView state(NoticeState stored) {
        return new PrivacyNoticeStateView(PrivacyNotice.VERSION, stored.publishedVersion(), stored.publishedAt(),
                stored.publishedBy(), stored.dpoContactPresent());
    }

    private ApiProblemException tenantMissing() {
        LOG.warn("The privacy notice was requested for a restaurant that no longer exists");
        return new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL);
    }
}
