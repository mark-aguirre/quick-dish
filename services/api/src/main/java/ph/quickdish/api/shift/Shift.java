package ph.quickdish.api.shift;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One trading period of the restaurant's one drawer: who opened it, the float they counted in, and — once it is
 * closed — what was counted out, what the server said should be there and the difference between the two.
 *
 * <p>A restaurant has at most one open shift, which a partial unique index enforces rather than this class: two
 * concurrent opens are a race no service-level read can settle. The three figures of a close are written in one
 * statement, and the database states them as one fact, so no code path can store half a close or a variance that
 * does not follow from the two numbers printed beside it.
 */
@Entity
@Table(name = "shifts")
class Shift implements TenantScoped {

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    /**
     * The drawer this trading period belongs to. It never moves: a shift opened on one register and closed against
     * another would make its count meaningless.
     */
    @Column(name = "register_id", nullable = false, updatable = false)
    private UUID registerId;

    /** The Manila date the shift was opened on. A shift that trades past midnight keeps it. */
    @Column(name = "business_date", nullable = false, updatable = false)
    private LocalDate businessDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private ShiftStatus status;

    @Column(name = "opened_by", nullable = false, updatable = false)
    private UUID openedBy;

    @Column(name = "opened_at", nullable = false, updatable = false)
    private Instant openedAt;

    @Column(name = "opening_float_centavos", nullable = false, updatable = false)
    private long openingFloatCentavos;

    @Column(name = "closed_by")
    private UUID closedBy;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "counted_centavos")
    private Long countedCentavos;

    @Column(name = "expected_centavos")
    private Long expectedCentavos;

    @Column(name = "variance_centavos")
    private Long varianceCentavos;

    @Column(name = "variance_approved_by")
    private UUID varianceApprovedBy;

    @Column(name = "variance_approved_at")
    private Instant varianceApprovedAt;

    @Column(name = "close_note", length = 280)
    private String closeNote;

    @Column(name = "open_request_id", nullable = false, updatable = false)
    private UUID openRequestId;

    @Column(name = "close_request_id")
    private UUID closeRequestId;

    protected Shift() {
    }

    /** The row one open writes. The float is what was counted into the drawer, and zero is a real answer. */
    static Shift open(TenantId tenant, UUID registerId, LocalDate businessDate, UUID openedBy,
            long openingFloatCentavos, UUID clientRequestId, Instant now) {
        Shift shift = new Shift();
        shift.id = UUID.randomUUID();
        shift.restaurantId = tenant.value();
        shift.registerId = registerId;
        shift.businessDate = businessDate;
        shift.status = ShiftStatus.OPEN;
        shift.openedBy = openedBy;
        shift.openedAt = now;
        shift.openingFloatCentavos = openingFloatCentavos;
        shift.openRequestId = clientRequestId;
        return shift;
    }

    /**
     * Records the count and closes the drawer. A variance beyond tolerance does not refuse it: the drawer holds
     * what it holds, and a refused close would leave a shift open while the money is already in a bag. The
     * approval that follows is a review of a recorded fact.
     */
    void close(UUID closedBy, long countedCentavos, long expectedCentavos, String note, UUID clientRequestId,
            Instant now) {
        this.status = ShiftStatus.CLOSED;
        this.closedBy = closedBy;
        this.closedAt = now;
        this.countedCentavos = countedCentavos;
        this.expectedCentavos = expectedCentavos;
        this.varianceCentavos = CashDrawerPolicy.variance(countedCentavos, expectedCentavos);
        this.closeNote = note;
        this.closeRequestId = clientRequestId;
    }

    /** A manager's acknowledgement of the recorded over or short. It cannot change the figure. */
    void approveVariance(UUID managerId, Instant now) {
        this.varianceApprovedBy = managerId;
        this.varianceApprovedAt = now;
    }

    /** Whether this shift's recorded variance is still waiting for a manager. */
    boolean varianceWaiting() {
        return status == ShiftStatus.CLOSED && varianceCentavos != null
                && !CashDrawerPolicy.withinTolerance(varianceCentavos) && varianceApprovedAt == null;
    }

    /**
     * Whether nothing is owed on this shift's variance: it is within tolerance, a manager has approved it, or the
     * shift is not closed and so has no variance yet.
     */
    boolean varianceApproved() {
        return !varianceWaiting();
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getRegisterId() {
        return registerId;
    }

    LocalDate getBusinessDate() {
        return businessDate;
    }

    ShiftStatus getStatus() {
        return status;
    }

    UUID getOpenedBy() {
        return openedBy;
    }

    Instant getOpenedAt() {
        return openedAt;
    }

    long getOpeningFloatCentavos() {
        return openingFloatCentavos;
    }

    UUID getClosedBy() {
        return closedBy;
    }

    Instant getClosedAt() {
        return closedAt;
    }

    Long getCountedCentavos() {
        return countedCentavos;
    }

    Long getExpectedCentavos() {
        return expectedCentavos;
    }

    Long getVarianceCentavos() {
        return varianceCentavos;
    }

    UUID getVarianceApprovedBy() {
        return varianceApprovedBy;
    }

    Instant getVarianceApprovedAt() {
        return varianceApprovedAt;
    }

    String getCloseNote() {
        return closeNote;
    }

    UUID getCloseRequestId() {
        return closeRequestId;
    }
}
