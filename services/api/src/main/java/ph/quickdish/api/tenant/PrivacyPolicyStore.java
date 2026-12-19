package ph.quickdish.api.tenant;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The third cross-feature port of the tenant feature, beside {@link RestaurantDirectory} and
 * {@link PaymentCredentialService}: what the privacy program reads and writes on the restaurant row.
 *
 * <p>It exists because the retention periods, the notice-publication columns and the consent cutoff all live on
 * {@code restaurants}, which this feature owns as the {@link Restaurant} entity, so the privacy feature reaching
 * them directly is exactly the import the module boundary refuses. {@link RestaurantDirectory} is the <em>read</em>
 * port every feature already depends on, and widening it with a notice write and a cross-tenant paging read for one
 * caller would turn a narrow contract into a general one.
 *
 * <p><strong>{@link #tenantsAfter} is the one query in this program's dependency graph that names no tenant.</strong>
 * The retention job has no authenticated restaurant and cannot ask "which restaurants are there" from inside one,
 * so instead of pretending the product-wide rule holds, the single statement that breaks it is named here, owned by
 * the feature that owns the table, and returns nothing but ids. Everything the job then does per restaurant runs
 * inside {@code TenantContext.runAs} and is scoped.
 */
@Service
public class PrivacyPolicyStore {

    private final RestaurantRepository restaurants;
    private final JdbcClient jdbc;

    PrivacyPolicyStore(RestaurantRepository restaurants, JdbcClient jdbc) {
        this.restaurants = restaurants;
        this.jdbc = jdbc;
    }

    /** The three retention periods in force. */
    public record RetentionPolicy(int claimEvidenceDays, int staffChangeDays, int dsrRecordDays) {
    }

    /** The contact a data subject is told to write to, which the Act requires the controller to publish. */
    public record DpoContact(String name, String email, String phone) {
    }

    /**
     * What a restaurant publishes about its notice.
     *
     * @param publishedVersion the version the restaurant published, or null when it has published none
     * @param dpoContactPresent whether a name and an address are stored, which is what publication needs
     */
    public record NoticeState(String publishedVersion, Instant publishedAt, UUID publishedBy,
            boolean dpoContactPresent) {
    }

    /**
     * Everything the rendered notice interpolates: who the controller is, how to reach their officer, and how long
     * the evidence it is about is kept.
     */
    public record ControllerIdentity(String restaurantName, DpoContact dpo, int claimEvidenceRetentionDays,
            int claimEvidenceRetentionYears, String publishedVersion, Instant publishedAt) {
    }

    /**
     * One page of restaurant ids in id order, for the retention job's outer loop. The only statement here with no
     * {@code restaurant_id} in its where clause, and it returns ids and nothing else.
     *
     * @param lastId the last id of the previous page, or null for the first page
     */
    @Transactional(readOnly = true)
    public List<TenantId> tenantsAfter(UUID lastId, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1");
        }
        return jdbc.sql("""
                select id from restaurants
                 where active and (cast(:lastId as uuid) is null or id > cast(:lastId as uuid))
                 order by id
                 limit :limit
                """)
                .param("lastId", lastId)
                .param("limit", limit)
                .query((row, number) -> new TenantId(row.getObject("id", UUID.class)))
                .list();
    }

    /** The periods this restaurant's purge runs on, or empty when the restaurant is gone. */
    @Transactional(readOnly = true)
    public Optional<RetentionPolicy> policyFor(TenantId tenant) {
        return program(tenant).map(program -> new RetentionPolicy(program.claimEvidenceRetentionDays(),
                program.staffChangeRetentionDays(), program.dsrRecordRetentionDays()));
    }

    /**
     * From when a statutory claim of this restaurant must carry an acknowledgement. A restaurant row that is gone
     * reads empty, and the claim path it was asked for is already failing on that same absence.
     */
    @Transactional(readOnly = true)
    public Optional<Instant> consentRequiredFrom(TenantId tenant) {
        return program(tenant).map(PrivacyProgram::consentRequiredFrom);
    }

    /** The facts the rendered notice interpolates, or empty when the restaurant is gone. */
    @Transactional(readOnly = true)
    public Optional<ControllerIdentity> controllerFor(TenantId tenant) {
        return restaurants.findById(tenant.value()).map(restaurant -> {
            PrivacyProgram program = restaurant.privacyProgram();
            return new ControllerIdentity(restaurant.getName(), contactOf(program),
                    program.claimEvidenceRetentionDays(), program.claimEvidenceRetentionYears(),
                    restaurant.getPrivacyNoticeVersion(), restaurant.getPrivacyNoticePublishedAt());
        });
    }

    /** What this restaurant publishes today, or empty when the restaurant is gone. */
    @Transactional(readOnly = true)
    public Optional<NoticeState> noticeState(TenantId tenant) {
        return restaurants.findById(tenant.value()).map(PrivacyPolicyStore::noticeStateOf);
    }

    /**
     * Records that this restaurant publishes the given version. Idempotent: publishing a version already published
     * leaves the stored instant and publisher alone, so the console can press the button twice without restating
     * when the restaurant decided.
     *
     * @return the state after publication, or empty when the restaurant is gone
     */
    @Transactional
    public Optional<NoticeState> publishNotice(TenantId tenant, String version, UUID publishedBy, Instant at) {
        return restaurants.findWithWriteLockById(tenant.value()).map(restaurant -> {
            if (!version.equals(restaurant.getPrivacyNoticeVersion())) {
                restaurant.publishPrivacyNotice(version, publishedBy, at);
                restaurants.saveAndFlush(restaurant);
            }
            return noticeStateOf(restaurant);
        });
    }

    private Optional<PrivacyProgram> program(TenantId tenant) {
        return restaurants.findById(tenant.value()).map(Restaurant::privacyProgram);
    }

    private static NoticeState noticeStateOf(Restaurant restaurant) {
        return new NoticeState(restaurant.getPrivacyNoticeVersion(), restaurant.getPrivacyNoticePublishedAt(),
                restaurant.getPrivacyNoticePublishedBy(), restaurant.privacyProgram().dpoContactPresent());
    }

    /** Null rather than a half-filled block: a contact with no address answers no data subject. */
    static DpoContact contactOf(PrivacyProgram program) {
        return program.dpoContactPresent()
                ? new DpoContact(program.dpoName(), program.dpoEmail(), program.dpoPhone())
                : null;
    }
}
