package ph.quickdish.api.shift;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.offline.OfflineCommandStore;
import ph.quickdish.api.receipt.ReceiptIssuance;
import ph.quickdish.api.receipt.ReceiptViews.RestaurantView;
import ph.quickdish.api.shift.ShiftReadQuery.Scope;
import ph.quickdish.api.shift.ShiftRequests.ZReadCommand;
import ph.quickdish.api.shift.ShiftViews.DrawerBlockView;
import ph.quickdish.api.shift.ShiftViews.RegisterReadKind;
import ph.quickdish.api.shift.ShiftViews.RegisterReadView;
import ph.quickdish.api.shift.ShiftViews.ZReadGrandTotalView;
import ph.quickdish.api.shift.ShiftViews.ZReadPageView;
import ph.quickdish.api.shift.ShiftViews.ZReadView;
import ph.quickdish.api.tenant.RestaurantDirectory;
import ph.quickdish.api.tenant.RestaurantDirectory.LegalIdentity;
import ph.quickdish.api.tenant.TaxSettings;

/**
 * The Z-read: the numbered, stored, immutable document that closes a business date.
 *
 * <p>It covers {@code [previous cutoff, this cutoff)} rather than {@code [midnight, now)}, which is what a Z-read
 * on a real register is — a reading since the last reading — and what makes consecutive documents meet with no gap
 * and no overlap. Attribution is by key rather than by timestamp: inside the inserting transaction the read claims
 * every settled row no read has claimed yet, so a provider webhook that stamped its payment a millisecond before
 * the cutoff and committed after the read's queries is picked up by the <em>next</em> read instead of being lost to
 * both. "Every settled peso belongs to exactly one Z-read" is therefore a column a query can check.
 *
 * <p>There is one read per business date for the whole restaurant, however many registers it runs: the drawer
 * block sums every register's shifts that were counted inside the window, and the read is refused while any of
 * them is still trading. A per-register reading is the X-read, which is the document a cashier takes of their own
 * drawer.
 *
 * <p>Taking it locks the business day for drawer and counter activity and leaves the provider rail running: no
 * shift may be opened for that date or an earlier one, which makes every cash write unreachable, while webhooks
 * keep settling and whatever settles after the cutoff is carried into the next read. Refusing a webhook to protect
 * a report would lose a sale the customer already paid for.
 *
 * <p>It runs <strong>outside</strong> a transaction and opens its own around each step, because the receipt
 * issuance of step 3 runs in transactions of its own.
 */
@Service
public class ZReadService {

    private static final Logger LOG = LoggerFactory.getLogger(ZReadService.class);

    /**
     * How many receipts one read will issue before it computes anything. Ten times the background sweep's batch,
     * which covers a busy day with room to spare; a restaurant past it takes a second read once the sweep has
     * caught up, and the document names what was left.
     */
    private static final int ISSUE_LIMIT = 2_000;

    private static final int PAGE_SIZE_MAX = 100;
    private static final int PAGE_SIZE_DEFAULT = 20;

    private final ZReadRepository zReads;
    private final ShiftRepository shifts;
    private final ZReadNumbers numbers;
    private final ShiftReadQuery query;
    private final RegisterReads reads;
    private final ShiftService shiftService;
    private final ReceiptIssuance receipts;
    private final RestaurantDirectory restaurants;
    private final OfflineCommandStore offlineCommands;
    private final AuditTrail audit;
    private final TransactionTemplate transaction;
    private final Clock clock;

    ZReadService(ZReadRepository zReads, ShiftRepository shifts, ZReadNumbers numbers, ShiftReadQuery query,
            RegisterReads reads, ShiftService shiftService, ReceiptIssuance receipts,
            RestaurantDirectory restaurants, OfflineCommandStore offlineCommands, AuditTrail audit,
            PlatformTransactionManager transactionManager, Clock clock) {
        this.offlineCommands = offlineCommands;
        this.zReads = zReads;
        this.shifts = shifts;
        this.numbers = numbers;
        this.query = query;
        this.reads = reads;
        this.shiftService = shiftService;
        this.receipts = receipts;
        this.restaurants = restaurants;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /**
     * Takes the read that closes a business date. Must be called without a transaction.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400 business-date-invalid} for a date this
     *         read may not name, and for an absent date between midnight and 04:00; {@code 409 shift-open} while a
     *         drawer is still trading; {@code 409 business-day-locked} when a read has already closed this date or
     *         a later one
     */
    @PreAuthorize("hasAuthority('PERM_SHIFT_READ_Z')")
    public Taken take(ZReadCommand command) {
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();

        Optional<ZRead> replay = zReads.findByRestaurantIdAndClientRequestId(tenant.value(),
                command.clientRequestId());
        if (replay.isPresent()) {
            LOG.debug("Z-read replayed");
            return new Taken(stored(tenant, replay.get()), true);
        }

        // One capture, used by the gates, the figures and the chain to the next read. Taking the clock again per
        // step would give three windows and a document that does not add up.
        Instant cutoffAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        LocalDate businessDate = BusinessDay.resolve(command.businessDate(), cutoffAt);
        requireGates(tenant, businessDate);
        Instant windowStart = windowStart(tenant, cutoffAt);

        // Before anything is computed, and outside any transaction of ours: the tax block is summed from frozen
        // receipts, so a settled sale with no receipt would be in the sales figures and in none of the VAT
        // classes. Whatever cannot be issued is reported on the document rather than hidden.
        int issued = receipts.issueSettledBefore(tenant, cutoffAt, ISSUE_LIMIT);
        if (issued > 0) {
            LOG.info("Z-read issued the window's missing receipts count={}", issued);
        }

        ZReadView document = transaction.execute(status ->
                store(tenant, actor, command, businessDate, windowStart, cutoffAt));
        LOG.info("Z-read taken businessDate={} zNumber={}", businessDate,
                Objects.requireNonNull(document, "document").zNumber());
        return new Taken(document, false);
    }

    /** One page of stored Z-reads, newest business date first. Each row is the document as it was taken. */
    @PreAuthorize("hasAuthority('PERM_SHIFT_READ_Z')")
    public ZReadPageView list(LocalDate from, LocalDate to, Integer page, Integer size) {
        TenantId tenant = TenantContext.requireTenantId();
        LocalDate start = from == null ? LocalDate.EPOCH : from;
        LocalDate until = to == null ? LocalDate.of(9999, 12, 31) : to;
        int pageNumber = page == null || page < 0 ? 0 : page;
        int pageSize = size == null || size < 1 ? PAGE_SIZE_DEFAULT : Math.min(size, PAGE_SIZE_MAX);
        List<ZReadView> items = zReads
                .findByRestaurantIdAndBusinessDateBetweenOrderByBusinessDateDesc(tenant.value(), start, until,
                        PageRequest.of(pageNumber, pageSize))
                .stream()
                .map(read -> stored(tenant, read))
                .toList();
        long total = zReads.countByRestaurantIdAndBusinessDateBetween(tenant.value(), start, until);
        return new ZReadPageView(items, pageNumber, pageSize, total,
                (int) Math.ceilDiv(total, (long) pageSize));
    }

    /** One stored Z-read, exactly as it was taken, for ever. */
    @PreAuthorize("hasAuthority('PERM_SHIFT_READ_Z')")
    public ZReadView get(UUID zReadId) {
        TenantId tenant = TenantContext.requireTenantId();
        return stored(tenant, zReads.findByRestaurantIdAndId(tenant.value(), zReadId)
                .orElseThrow(ShiftRules::notFound));
    }

    // ----------------------------------------------------------------------------------------- the taking

    /**
     * The one write: the lock, the gates again under it, the number, the attribution stamp, the figures over the
     * rows it just claimed, the identities, the row, and the two audit rows.
     */
    private ZReadView store(TenantId tenant, UUID actor, ZReadCommand command, LocalDate businessDate,
            Instant windowStart, Instant cutoffAt) {
        query.lockDayClose(tenant);
        requireGates(tenant, businessDate);

        UUID zReadId = UUID.randomUUID();
        long zNumber = numbers.next(tenant);
        // The foreign key is deferred, so the rows may name this read before the row that names them exists.
        query.attribute(tenant, zReadId, cutoffAt);

        RegisterReads.Composed composed = compose(tenant, actor, windowStart, cutoffAt, zReadId);
        RegisterReadView document = composed.document();
        assertMoneyAddsUp(composed);

        Optional<ZRead> previous = zReads.findFirstByRestaurantIdOrderByBusinessDateDesc(tenant.value());
        long grandGross = Math.addExact(previous.map(ZRead::getGrandTotalGrossCentavos).orElse(0L),
                document.sales().grossCentavos());
        long grandNet = Math.addExact(previous.map(ZRead::getGrandTotalNetCentavos).orElse(0L),
                document.sales().netSalesCentavos());

        ZRead stored;
        try {
            stored = zReads.saveAndFlush(ZRead.take(zReadId, tenant, zNumber, businessDate, actor,
                    command.clientRequestId(), cutoffAt, document, grandGross, grandNet));
        } catch (DataIntegrityViolationException conflict) {
            // Two reads racing past the gates meet on the business-date key. The loser's number rolls back with
            // its transaction, so the series stays gap-free.
            LOG.info("Z-read refused by the one-read-per-date key businessDate={}", businessDate);
            throw ShiftRules.businessDayLocked("A Z-read for " + businessDate + " has already been taken.");
        }
        audit.record(AuditEvent.Z_READ_TAKEN, zReadId, businessDate.toString(),
                AuditDetails.of(AuditEvent.Z_READ_TAKEN)
                        .number("zNumber", zNumber)
                        .text("businessDate", businessDate.toString())
                        .centavos("netSalesCentavos", document.sales().netSalesCentavos())
                        .number("receiptCount", document.receipts().receiptCount())
                        .build(),
                command.clientRequestId(), null);
        audit.record(AuditEvent.BUSINESS_DAY_LOCKED, tenant.value(), businessDate.toString(),
                AuditDetails.of(AuditEvent.BUSINESS_DAY_LOCKED)
                        .text("businessDate", businessDate.toString())
                        .number("zNumber", zNumber)
                        .build());
        return view(tenant, stored, document);
    }

    /** The document over the rows this read claimed, with the drawers its window closed. */
    private RegisterReads.Composed compose(TenantId tenant, UUID actor, Instant windowStart, Instant cutoffAt,
            UUID zReadId) {
        ShiftReadQuery.Drawer drawer = query.drawerOfClosedShifts(tenant, windowStart, cutoffAt);
        ShiftReadQuery.Counted counted = query.countedOfClosedShifts(tenant, windowStart, cutoffAt);
        ShiftReadQuery.Unattributed unattributed = query.unattributedCash(tenant, windowStart, cutoffAt);
        DrawerBlockView drawerBlock = drawer.view(counted.countedCentavos(),
                counted.unapprovedVarianceCount() == 0, unattributed.count(), unattributed.amountCentavos());
        return reads.compose(tenant, RegisterReadKind.Z, null, windowStart, cutoffAt,
                new Scope.Attributed(zReadId), drawerBlock, shiftService.actor(tenant, actor), cutoffAt);
    }

    /**
     * The three identities, asserted before anything is stored. Printing a document that does not add up is worse
     * than refusing to print one, and a Z-read is the document an auditor reads first. A failure is a {@code 500}
     * and nothing is stored; the message carries the sums that disagree and no personal data.
     */
    private void assertMoneyAddsUp(RegisterReads.Composed composed) {
        ShiftReadQuery.Sales sales = composed.sales();
        RegisterReadView document = composed.document();
        long receipted = sales.receiptedSalesCentavos();
        if (receipted != sales.receiptedPaymentsCentavos()) {
            throw new IllegalStateException("A Z-read's receipted sales do not equal what those sales were paid: "
                    + receipted + " against " + sales.receiptedPaymentsCentavos());
        }
        long classes = sales.vat().vatableSalesCentavos() + sales.vat().vatAmountCentavos()
                + sales.vat().vatExemptSalesCentavos() + sales.vat().zeroRatedSalesCentavos()
                + sales.vat().nonVatSalesCentavos() - sales.discounts().statutoryDiscountCentavos();
        if (receipted != classes) {
            throw new IllegalStateException("A Z-read's tax classes do not reconcile with its receipted sales: "
                    + receipted + " against " + classes);
        }
        long net = Math.subtractExact(receipted, document.sales().refundedCentavos());
        if (net != document.sales().netSalesCentavos()) {
            throw new IllegalStateException("A Z-read's net sales do not follow from its two components: "
                    + document.sales().netSalesCentavos() + " against " + net);
        }
    }

    // -------------------------------------------------------------------------------------------- plumbing

    /** No drawer may still be trading, and no read may already have closed this date or a later one. */
    private void requireGates(TenantId tenant, LocalDate businessDate) {
        transaction.executeWithoutResult(status -> {
            // Every register, not one: a day whose second drawer is still trading is not a day that can be
            // closed, and the document below sums every register's closed shifts.
            if (shifts.existsByRestaurantIdAndStatus(tenant.value(), ShiftStatus.OPEN)) {
                LOG.info("Z-read refused: a shift is still open");
                throw ShiftRules.shiftOpen();
            }
            // Nor may a day be filed while any register still has cash acts it took offline and has not
            // replayed: the document would state net sales that are missing money the restaurant has taken, and
            // a Z-read is immutable once it is stored.
            long unsynced = offlineCommands.unsyncedFor(tenant);
            if (unsynced > 0) {
                LOG.info("Z-read refused: offline acts are still unsynced count={}", unsynced);
                throw ShiftRules.offlineCommandsUnsynced(unsynced);
            }
            zReads.findFirstByRestaurantIdOrderByBusinessDateDesc(tenant.value()).ifPresent(last -> {
                if (!businessDate.isAfter(last.getBusinessDate())) {
                    LOG.info("Z-read refused: the business day is locked");
                    throw ShiftRules.businessDayLocked("Z-read " + last.getZNumber() + " already closed "
                            + last.getBusinessDate() + ", so this read must name a later date.");
                }
            });
        });
    }

    /**
     * Where this read's window opens: the previous read's cutoff, the restaurant's earliest payment, or — for a
     * restaurant that has never taken one — a window of the smallest width the stored row allows, whose document
     * then says it had no sales.
     */
    private Instant windowStart(TenantId tenant, Instant cutoffAt) {
        Instant previousCutoff = zReads.findFirstByRestaurantIdOrderByBusinessDateDesc(tenant.value())
                .map(ZRead::getCutoffAt)
                .orElse(null);
        Instant earliest = previousCutoff == null ? query.earliestPaymentAt(tenant).orElse(null) : null;
        return BusinessDay.windowStart(previousCutoff, earliest, cutoffAt);
    }

    /** A stored read, rebuilt from its own figures and from nothing that has moved since. */
    private ZReadView stored(TenantId tenant, ZRead read) {
        return view(tenant, read, read.document(shiftService.actor(tenant, read.getTakenBy())));
    }

    /**
     * The document plus the stored read's own number, date and grand total, and the restaurant's legal identity.
     *
     * <p>The identity is read as it stands now rather than frozen on the row: what a tax document has to freeze is
     * the identity of each <em>sale</em>, which every receipt already does per row, and the numbers this document
     * states are summed from those frozen receipts. None of its figures can move.
     */
    private ZReadView view(TenantId tenant, ZRead read, RegisterReadView document) {
        LegalIdentity identity = restaurants.findLegalIdentity(tenant)
                .orElseThrow(() -> new IllegalStateException("The restaurant of a Z-read no longer exists"));
        TaxSettings tax = identity.tax();
        RestaurantView restaurant = new RestaurantView(identity.registeredName(), identity.tradeName(),
                tax.formattedTin(), tax.businessAddress(), tax.branchCode(), tax.birPermit(),
                tax.invoiceSeries(), tax.birPermitNumber(), tax.birMin(), tax.birSerialNumber(),
                tax.birAccreditationNumber(), tax.birPermitValidUntil(), tax.invoiceSeriesPrefix(),
                tax.vatRegistration());
        return ZReadView.of(document, read.getId(), read.getZNumber(), read.getBusinessDate(),
                new ZReadGrandTotalView(read.getGrandTotalGrossCentavos(), read.getGrandTotalNetCentavos()),
                restaurant, tax.official());
    }

    /** A taken read, and whether the answer is a replay of a request key that already took one. */
    public record Taken(ZReadView read, boolean replayed) {
    }
}
