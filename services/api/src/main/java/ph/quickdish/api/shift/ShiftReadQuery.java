package ph.quickdish.api.shift;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.shift.ShiftViews.DrawerBlockView;
import ph.quickdish.api.shift.ShiftViews.ReadChannelsView;
import ph.quickdish.api.shift.ShiftViews.ReadDiscountsView;
import ph.quickdish.api.shift.ShiftViews.ReadOpenTabsView;
import ph.quickdish.api.shift.ShiftViews.ReadReceiptsView;
import ph.quickdish.api.shift.ShiftViews.ReadRefundsView;
import ph.quickdish.api.shift.ShiftViews.ReadSalesView;
import ph.quickdish.api.shift.ShiftViews.ReadTenderRowView;
import ph.quickdish.api.shift.ShiftViews.ReadTendersView;
import ph.quickdish.api.shift.ShiftViews.ReadVatView;
import ph.quickdish.api.shift.ShiftViews.ReadVoidsView;
import ph.quickdish.api.shift.ShiftViews.ShiftActor;

/**
 * Every figure an X-read and a Z-read state, as hand-written SQL scoped by restaurant id in its first predicate.
 * This feature owns the shift tables and reads every other feature's through this one module, which is the
 * {@code reports} precedent: it holds no other feature's entity or repository, so it cannot reach their
 * persistence types at all.
 *
 * <p>Both documents come through here, parameterised by a {@link Scope} and nothing else, so an X-read and a
 * Z-read cannot disagree about what a figure means. The scope is either a window of instants or the attribution
 * key a stored Z-read stamped: a settled row is attributed once, by an update that only ever touches an
 * unattributed row, so a payment that committed after a read's queries but with a timestamp inside its window is
 * picked up by the next read instead of being lost to both.
 *
 * <p>The VAT classes and the receipted sales are summed from the frozen {@code receipts} rows and never
 * recomputed. The rate is national law, the inclusive-price arithmetic belongs to the receipt, and a read that
 * re-derived either could disagree with the document in a diner's hand.
 *
 * <p><strong>A sale is counted once; a tender is counted once.</strong> Since {@code V42} a bill may be settled by
 * several payments, so {@code paid} holds one row per tender rather than one per sale. The tender block and the
 * channel split are summed over every row, which is exactly what makes PHP 500 in cash and PHP 300 on a card show
 * up as one cash tender and one card tender that still reconcile to the drawer; the sale block, the discount
 * block, the tax block and every count of sales are summed over {@code tender_seq = 1} only, so a bill is one sale
 * however many tenders settled it. The identity a Z-read asserts — receipted sales equal what those sales were
 * paid — therefore still holds: the left side is each receipt's frozen total counted once, the right side is every
 * tender of those same bills, and a settled bill's tenders add up to its amount due by constraint. On an undivided
 * sale {@code tender_seq} is always 1 and every figure is the figure it always was.
 */
@Service
class ShiftReadQuery {

    /** The five rails a read reports, in the order the document prints them. */
    private static final List<String> RAILS = List.of("cash", "card", "gcash", "paymaya", "qrph");

    /** The first half of the advisory lock key, so a day close can never collide with another feature's lock. */
    private static final int DAY_CLOSE_LOCK = 0x5A_EAD;

    /**
     * The window's settled sales, as one definition both documents share: a payment this restaurant took that
     * reached {@code PAID}, joined to its order or its share and to the frozen calculation it was charged under.
     * A split bill is counted once per share, which is once per purchaser.
     */
    private static final String PAID = """
            with paid as (
                select o.id                             as subject_id,
                       o.id                             as order_id,
                       null::uuid                       as tab_share_id,
                       row_number() over (partition by p.restaurant_id, p.order_id
                                          order by p.paid_at, p.id) as tender_seq,
                       p.payment_method,
                       p.provider,
                       p.amount_centavos,
                       o.channel,
                       cs.gross_centavos,
                       cs.merchant_discount_centavos,
                       cs.discount_centavos,
                       o.service_charge_centavos,
                       cs.claim_type
                  from payments p
                  join orders o
                    on o.restaurant_id = p.restaurant_id and o.id = p.order_id
                  join calculation_snapshots cs
                    on cs.restaurant_id = o.restaurant_id and cs.id = o.frozen_calculation_snapshot_id
                 where p.restaurant_id = :tenant and p.status = 'PAID' and %s
                union all
                select s.id                             as subject_id,
                       null::uuid                       as order_id,
                       s.id                             as tab_share_id,
                       row_number() over (partition by p.restaurant_id, p.tab_share_id
                                          order by p.paid_at, p.id) as tender_seq,
                       p.payment_method,
                       p.provider,
                       p.amount_centavos,
                       -- A share is paid against a bill, not against one round, so its channel is the one the
                       -- table ordered under: the channel of the tab's first round.
                       coalesce((select o2.channel from orders o2
                                  where o2.restaurant_id = s.restaurant_id and o2.tab_id = s.tab_id
                                  order by o2.created_at limit 1), 'DINE_IN_QR') as channel,
                       cs.gross_centavos,
                       cs.merchant_discount_centavos,
                       cs.discount_centavos,
                       s.service_charge_centavos,
                       cs.claim_type
                  from payments p
                  join tab_shares s
                    on s.restaurant_id = p.restaurant_id and s.id = p.tab_share_id
                  join calculation_snapshots cs
                    on cs.restaurant_id = s.restaurant_id and cs.id = s.calculation_snapshot_id
                 where p.restaurant_id = :tenant and p.status = 'PAID' and %s
            )
            """;

    private final JdbcClient jdbc;

    ShiftReadQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * How a read decides which settled rows are its own: the instants it covers, or the key a stored Z-read
     * stamped on them.
     */
    sealed interface Scope {

        /** Every row that settled in {@code [start, until)}. */
        record Window(Instant start, Instant until) implements Scope {
        }

        /** Every row one stored Z-read claimed, which is the set its figures are summed over for ever. */
        record Attributed(UUID zReadId) implements Scope {
        }

        /** Which settled payments this scope covers, as a predicate on {@code p}. */
        default String paymentPredicate() {
            return this instanceof Window ? "p.paid_at >= :from and p.paid_at < :until" : "p.z_read_id = :zReadId";
        }

        /** Which settled refunds it covers, as a predicate on {@code r}. */
        default String refundPredicate() {
            return this instanceof Window
                    ? "r.settled_at >= :from and r.settled_at < :until"
                    : "r.z_read_id = :zReadId";
        }
    }

    // ------------------------------------------------------------------------------------------- the blocks

    /** The sale, discount, VAT, tender, channel and receipt blocks, which one pass over the window answers. */
    @Transactional(readOnly = true)
    Sales sales(TenantId tenant, Scope scope) {
        String paid = PAID.formatted(scope.paymentPredicate(), scope.paymentPredicate());
        return bind(jdbc.sql(paid + """
                select count(*) filter (where pd.tender_seq = 1)                       as sale_count,
                       coalesce(sum(pd.gross_centavos)
                           filter (where pd.tender_seq = 1), 0)                        as gross_centavos,
                       coalesce(sum(pd.merchant_discount_centavos)
                           filter (where pd.tender_seq = 1), 0)                        as merchant_discount,
                       -- The statutory discount is taken from the frozen receipts, not from the calculations,
                       -- and split by the claim the sale was priced under. Taking it from the calculations would
                       -- include a sale whose receipt is not issued yet, whose VAT classes are absent, and the
                       -- class identity this block has to satisfy would break on exactly that sale.
                       coalesce(sum(rc.statutory_discount_centavos)
                           filter (where pd.tender_seq = 1), 0)                        as statutory_discount,
                       coalesce(sum(rc.statutory_discount_centavos) filter (
                           where pd.tender_seq = 1 and pd.claim_type = 'SENIOR_CITIZEN'), 0) as senior_discount,
                       coalesce(sum(rc.statutory_discount_centavos) filter (
                           where pd.tender_seq = 1 and pd.claim_type = 'PWD'), 0)      as pwd_discount,
                       coalesce(sum(pd.service_charge_centavos)
                           filter (where pd.tender_seq = 1), 0)                        as service_charge,
                       coalesce(sum(rc.vatable_sales_centavos)
                           filter (where pd.tender_seq = 1), 0)                        as vatable_sales,
                       coalesce(sum(rc.vat_amount_centavos)
                           filter (where pd.tender_seq = 1), 0)                        as vat_amount,
                       coalesce(sum(rc.vat_exempt_sales_centavos)
                           filter (where pd.tender_seq = 1), 0)                        as vat_exempt_sales,
                       coalesce(sum(rc.zero_rated_sales_centavos)
                           filter (where pd.tender_seq = 1), 0)                        as zero_rated_sales,
                       coalesce(sum(rc.non_vat_sales_centavos)
                           filter (where pd.tender_seq = 1), 0)                        as non_vat_sales,
                       coalesce(sum(rc.total_due_centavos)
                           filter (where pd.tender_seq = 1), 0)                        as receipted_sales,
                       -- What those same sales were actually paid: the third identity a Z-read asserts, which is
                       -- what ties the document's tax block to money that moved rather than to a calculation.
                       coalesce(sum(pd.amount_centavos) filter (where rc.id is not null), 0)
                                                                                       as receipted_payments,
                       count(rc.id) filter (where pd.tender_seq = 1)                   as receipt_count,
                       min(rc.sequence_number)                                         as first_sequence,
                       max(rc.sequence_number)                                         as last_sequence,
                       count(*) filter (where pd.tender_seq = 1 and rc.id is null)     as unreceipted_count,
                       coalesce(sum(pd.amount_centavos) filter (where rc.id is null), 0) as unreceipted_amount,
                       coalesce(sum(pd.amount_centavos)
                           filter (where pd.provider = 'CASH'), 0)                     as cash_centavos,
                       count(*) filter (where pd.provider = 'CASH')                    as cash_count,
                       coalesce(sum(pd.amount_centavos) filter (
                           where pd.provider <> 'CASH' and pd.payment_method = 'card'), 0)    as card_centavos,
                       count(*) filter (
                           where pd.provider <> 'CASH' and pd.payment_method = 'card')        as card_count,
                       coalesce(sum(pd.amount_centavos) filter (
                           where pd.provider <> 'CASH' and pd.payment_method = 'gcash'), 0)   as gcash_centavos,
                       count(*) filter (
                           where pd.provider <> 'CASH' and pd.payment_method = 'gcash')       as gcash_count,
                       coalesce(sum(pd.amount_centavos) filter (
                           where pd.provider <> 'CASH' and pd.payment_method = 'paymaya'), 0) as paymaya_centavos,
                       count(*) filter (
                           where pd.provider <> 'CASH' and pd.payment_method = 'paymaya')     as paymaya_count,
                       coalesce(sum(pd.amount_centavos) filter (
                           where pd.provider <> 'CASH' and pd.payment_method = 'qrph'), 0)    as qrph_centavos,
                       count(*) filter (
                           where pd.provider <> 'CASH' and pd.payment_method = 'qrph')        as qrph_count,
                       coalesce(sum(pd.amount_centavos)
                           filter (where pd.channel = 'DINE_IN_QR'), 0)                as dine_in_qr_centavos,
                       coalesce(sum(pd.amount_centavos)
                           filter (where pd.channel = 'DINE_IN_STAFF'), 0)             as dine_in_staff_centavos,
                       coalesce(sum(pd.amount_centavos)
                           filter (where pd.channel = 'TAKEOUT'), 0)                   as takeout_centavos
                  from paid pd
                  left join receipts rc on rc.restaurant_id = :tenant
                                       and coalesce(rc.tab_share_id, rc.order_id) = pd.subject_id
                """), tenant, scope)
                .query((rs, row) -> new Sales(rs.getLong("sale_count"), rs.getLong("gross_centavos"),
                        rs.getLong("service_charge"),
                        new ReadDiscountsView(rs.getLong("merchant_discount"), rs.getLong("statutory_discount"),
                                rs.getLong("senior_discount"), rs.getLong("pwd_discount")),
                        new ReadVatView(rs.getLong("vatable_sales"), rs.getLong("vat_amount"),
                                rs.getLong("vat_exempt_sales"), rs.getLong("zero_rated_sales"),
                                rs.getLong("non_vat_sales")),
                        rs.getLong("receipted_sales"), rs.getLong("receipted_payments"),
                        tenders(rs), channels(rs), receipts(rs)))
                .single();
    }

    /** What went back in the window, and how much of it reverses a sale settled before the window opened. */
    @Transactional(readOnly = true)
    ReadRefundsView refunds(TenantId tenant, Scope scope, Instant windowStart) {
        return bind(jdbc.sql("""
                select count(*)                                   as refund_count,
                       coalesce(sum(r.amount_centavos), 0)        as refunded_centavos,
                       coalesce(sum(r.amount_centavos) filter (
                           where p.paid_at < :windowStart), 0)     as prior_period_centavos
                  from order_refunds r
                  join payments p on p.restaurant_id = r.restaurant_id and p.id = r.payment_id
                 where r.restaurant_id = :tenant and r.status = 'SUCCEEDED' and %s
                """.formatted(scope.refundPredicate())), tenant, scope)
                .param("windowStart", timestamp(windowStart))
                .query((rs, row) -> new ReadRefundsView(rs.getLong("refund_count"),
                        rs.getLong("refunded_centavos"), rs.getLong("prior_period_centavos")))
                .single();
    }

    /**
     * Staff acts that unmade a sale in the window, by when the act was performed. A cancel of an unpaid order
     * unmade no sale and is deliberately not here: no money had arrived for it to reverse.
     */
    @Transactional(readOnly = true)
    ReadVoidsView voids(TenantId tenant, Instant start, Instant until) {
        return jdbc.sql("""
                select count(*) as void_count
                  from order_staff_actions a
                 where a.restaurant_id = :tenant and a.action = 'CANCEL_PAID'
                   and a.created_at >= :from and a.created_at < :until
                """)
                .param("tenant", tenant.value())
                .param("from", timestamp(start))
                .param("until", timestamp(until))
                .query((rs, row) -> new ReadVoidsView(rs.getLong("void_count")))
                .single();
    }

    /** Tables still eating at closing time. A memo: their money has not arrived, so none of it is revenue. */
    @Transactional(readOnly = true)
    ReadOpenTabsView openTabs(TenantId tenant) {
        return jdbc.sql("""
                select count(*)                                                            as open_tab_count,
                       coalesce(sum(greatest(amount_due_centavos - paid_centavos, 0)), 0)  as unsettled_centavos
                  from tabs
                 where restaurant_id = :tenant and status <> 'CLOSED'
                """)
                .param("tenant", tenant.value())
                .query((rs, row) -> new ReadOpenTabsView(rs.getLong("open_tab_count"),
                        rs.getLong("unsettled_centavos")))
                .single();
    }

    /** The drawer of one shift, which is what an X-read reconciles and what a close states. */
    @Transactional(readOnly = true)
    Drawer drawerOfShift(TenantId tenant, UUID shiftId) {
        return jdbc.sql("""
                select s.opening_float_centavos,
                       coalesce((select sum(p.amount_centavos) from payments p
                                  where p.restaurant_id = s.restaurant_id and p.shift_id = s.id
                                    and p.provider = 'CASH' and p.status = 'PAID'), 0) as cash_sales,
                       coalesce((select count(*) from payments p
                                  where p.restaurant_id = s.restaurant_id and p.shift_id = s.id
                                    and p.provider = 'CASH' and p.status = 'PAID'), 0) as cash_sale_count,
                       coalesce((select sum(r.amount_centavos) from order_refunds r
                                  where r.restaurant_id = s.restaurant_id and r.shift_id = s.id
                                    and r.provider = 'CASH' and r.status = 'SUCCEEDED'), 0) as cash_refunded,
                       coalesce((select sum(m.amount_centavos) from cash_movements m
                                  where m.restaurant_id = s.restaurant_id and m.shift_id = s.id
                                    and m.kind = 'PAID_IN'), 0) as paid_in,
                       coalesce((select sum(m.amount_centavos) from cash_movements m
                                  where m.restaurant_id = s.restaurant_id and m.shift_id = s.id
                                    and m.kind = 'PAID_OUT'), 0) as paid_out
                  from shifts s
                 where s.restaurant_id = :tenant and s.id = :shiftId
                """)
                .param("tenant", tenant.value())
                .param("shiftId", shiftId)
                .query((rs, row) -> new Drawer(1, rs.getLong("opening_float_centavos"), rs.getLong("cash_sales"),
                        rs.getLong("cash_sale_count"), rs.getLong("cash_refunded"), rs.getLong("paid_in"),
                        rs.getLong("paid_out")))
                .single();
    }

    /**
     * The drawers a Z-read's window closed, added together. A shift that opened at 18:00 and closed at 02:00
     * belongs to the read that covers the instant it was counted, which is the only attribution a count agrees
     * with.
     */
    @Transactional(readOnly = true)
    Drawer drawerOfClosedShifts(TenantId tenant, Instant start, Instant until) {
        return jdbc.sql("""
                with closed as (
                    select s.id, s.opening_float_centavos
                      from shifts s
                     where s.restaurant_id = :tenant and s.status = 'CLOSED'
                       and s.closed_at >= :from and s.closed_at < :until
                )
                select (select count(*) from closed)                                    as shift_count,
                       coalesce((select sum(opening_float_centavos) from closed), 0)    as opening_float,
                       coalesce((select sum(p.amount_centavos) from payments p
                                  where p.restaurant_id = :tenant and p.provider = 'CASH'
                                    and p.status = 'PAID'
                                    and p.shift_id in (select id from closed)), 0)      as cash_sales,
                       coalesce((select count(*) from payments p
                                  where p.restaurant_id = :tenant and p.provider = 'CASH'
                                    and p.status = 'PAID'
                                    and p.shift_id in (select id from closed)), 0)      as cash_sale_count,
                       coalesce((select sum(r.amount_centavos) from order_refunds r
                                  where r.restaurant_id = :tenant and r.provider = 'CASH'
                                    and r.status = 'SUCCEEDED'
                                    and r.shift_id in (select id from closed)), 0)      as cash_refunded,
                       coalesce((select sum(m.amount_centavos) from cash_movements m
                                  where m.restaurant_id = :tenant and m.kind = 'PAID_IN'
                                    and m.shift_id in (select id from closed)), 0)      as paid_in,
                       coalesce((select sum(m.amount_centavos) from cash_movements m
                                  where m.restaurant_id = :tenant and m.kind = 'PAID_OUT'
                                    and m.shift_id in (select id from closed)), 0)      as paid_out
                """)
                .param("tenant", tenant.value())
                .param("from", timestamp(start))
                .param("until", timestamp(until))
                .query((rs, row) -> new Drawer(rs.getLong("shift_count"), rs.getLong("opening_float"),
                        rs.getLong("cash_sales"), rs.getLong("cash_sale_count"), rs.getLong("cash_refunded"),
                        rs.getLong("paid_in"), rs.getLong("paid_out")))
                .single();
    }

    /** What those shifts counted and what the server expected of them, which is the pair a variance follows from. */
    @Transactional(readOnly = true)
    Counted countedOfClosedShifts(TenantId tenant, Instant start, Instant until) {
        return jdbc.sql("""
                select coalesce(sum(counted_centavos), 0)  as counted_centavos,
                       coalesce(sum(expected_centavos), 0) as expected_centavos,
                       count(*) filter (
                           where abs(variance_centavos) > :tolerance and variance_approved_at is null)
                           as unapproved_count
                  from shifts
                 where restaurant_id = :tenant and status = 'CLOSED'
                   and closed_at >= :from and closed_at < :until
                """)
                .param("tenant", tenant.value())
                .param("tolerance", CashDrawerPolicy.TOLERANCE_CENTAVOS)
                .param("from", timestamp(start))
                .param("until", timestamp(until))
                .query((rs, row) -> new Counted(rs.getLong("counted_centavos"), rs.getLong("expected_centavos"),
                        rs.getLong("unapproved_count")))
                .single();
    }

    /**
     * Cash in the window that names no shift at all: the detector that stands in for the check constraint a
     * populated database could not take. Cash settled before this restaurant's enforcement instant legitimately
     * has none — it was taken before a drawer existed — so only cash after it is counted here. Zero on a healthy
     * restaurant; anything above zero is money a variance would otherwise absorb in silence.
     */
    @Transactional(readOnly = true)
    Unattributed unattributedCash(TenantId tenant, Instant start, Instant until) {
        return jdbc.sql("""
                select (select count(*) from payments p
                         join restaurants t on t.id = p.restaurant_id
                        where p.restaurant_id = :tenant and p.provider = 'CASH' and p.status = 'PAID'
                          and p.shift_id is null and p.paid_at >= :from and p.paid_at < :until
                          and p.paid_at >= t.cash_shift_enforced_from)
                     + (select count(*) from order_refunds r
                         join restaurants t on t.id = r.restaurant_id
                        where r.restaurant_id = :tenant and r.provider = 'CASH' and r.status = 'SUCCEEDED'
                          and r.shift_id is null and r.settled_at >= :from and r.settled_at < :until
                          and r.settled_at >= t.cash_shift_enforced_from)                     as row_count,
                       (select coalesce(sum(p.amount_centavos), 0) from payments p
                         join restaurants t on t.id = p.restaurant_id
                        where p.restaurant_id = :tenant and p.provider = 'CASH' and p.status = 'PAID'
                          and p.shift_id is null and p.paid_at >= :from and p.paid_at < :until
                          and p.paid_at >= t.cash_shift_enforced_from)
                     + (select coalesce(sum(r.amount_centavos), 0) from order_refunds r
                         join restaurants t on t.id = r.restaurant_id
                        where r.restaurant_id = :tenant and r.provider = 'CASH' and r.status = 'SUCCEEDED'
                          and r.shift_id is null and r.settled_at >= :from and r.settled_at < :until
                          and r.settled_at >= t.cash_shift_enforced_from)                     as amount_centavos
                """)
                .param("tenant", tenant.value())
                .param("from", timestamp(start))
                .param("until", timestamp(until))
                .query((rs, row) -> new Unattributed(rs.getLong("row_count"), rs.getLong("amount_centavos")))
                .single();
    }

    /** The printed numbers of two sequence numbers, read back as they were printed, prefix included. */
    @Transactional(readOnly = true)
    List<String> receiptNumbers(TenantId tenant, Long firstSequence, Long lastSequence) {
        if (firstSequence == null || lastSequence == null) {
            return List.of();
        }
        return jdbc.sql("""
                select sequence_number, receipt_number
                  from receipts
                 where restaurant_id = :tenant and sequence_number in (:first, :last)
                 order by sequence_number
                """)
                .param("tenant", tenant.value())
                .param("first", firstSequence)
                .param("last", lastSequence)
                .query((rs, row) -> rs.getString("receipt_number"))
                .list();
    }

    /** The instant this restaurant first took money, which is where its first Z-read's window opens. */
    @Transactional(readOnly = true)
    Optional<Instant> earliestPaymentAt(TenantId tenant) {
        return jdbc.sql("select min(paid_at) as earliest from payments where restaurant_id = :tenant")
                .param("tenant", tenant.value())
                .query((rs, row) -> {
                    OffsetDateTime earliest = rs.getObject("earliest", OffsetDateTime.class);
                    return earliest == null ? null : earliest.toInstant();
                })
                .optional();
    }

    /** The name of one of this restaurant's drawers, for a shift row that names which drawer it is. */
    @Transactional(readOnly = true)
    String registerName(TenantId tenant, UUID registerId) {
        if (registerId == null) {
            return null;
        }
        return jdbc.sql("select name from registers where restaurant_id = :tenant and id = :id")
                .param("tenant", tenant.value())
                .param("id", registerId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /**
     * The manager whose grant authorised one drawer movement, or empty when the member who recorded it held the
     * permission outright.
     *
     * <p>It is read from the trail rather than from a column on {@code cash_movements}, which is append-only and
     * carries no approver: the {@code CASH_DRAWER_ADJUSTED} row written in the same transaction as the movement
     * names the grant through {@code override_grant_id}, and the grant names the manager who approved. The trail
     * key {@code (restaurant, client_request_id, event)} is unique, so there is at most one row to find.
     */
    @Transactional(readOnly = true)
    Optional<ShiftActor> movementApprover(TenantId tenant, UUID clientRequestId) {
        if (clientRequestId == null) {
            return Optional.empty();
        }
        return jdbc.sql("""
                select u.id as approver_id, u.display_name
                  from audit_events a
                  join staff_override_grants g
                    on g.restaurant_id = a.restaurant_id and g.id = a.override_grant_id
                  join staff_users u on u.restaurant_id = g.restaurant_id and u.id = g.granted_by
                 where a.restaurant_id = :tenant and a.event = 'CASH_DRAWER_ADJUSTED'
                   and a.client_request_id = :clientRequestId
                """)
                .param("tenant", tenant.value())
                .param("clientRequestId", clientRequestId)
                .query((rs, row) -> new ShiftActor(rs.getObject("approver_id", UUID.class),
                        rs.getString("display_name")))
                .optional();
    }

    /** The approving manager of every movement of one shift that had one, by movement id. */
    @Transactional(readOnly = true)
    Map<UUID, ShiftActor> movementApprovers(TenantId tenant, UUID shiftId) {
        return jdbc.sql("""
                select m.id as movement_id, u.id as approver_id, u.display_name
                  from cash_movements m
                  join audit_events a
                    on a.restaurant_id = m.restaurant_id and a.client_request_id = m.client_request_id
                   and a.event = 'CASH_DRAWER_ADJUSTED'
                  join staff_override_grants g
                    on g.restaurant_id = a.restaurant_id and g.id = a.override_grant_id
                  join staff_users u on u.restaurant_id = g.restaurant_id and u.id = g.granted_by
                 where m.restaurant_id = :tenant and m.shift_id = :shiftId
                """)
                .param("tenant", tenant.value())
                .param("shiftId", shiftId)
                .query((rs, row) -> Map.entry(rs.getObject("movement_id", UUID.class),
                        new ShiftActor(rs.getObject("approver_id", UUID.class), rs.getString("display_name"))))
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (first, second) -> first));
    }

    /** The display name of one of this restaurant's staff members, for a document that names who acted. */
    @Transactional(readOnly = true)
    String staffDisplayName(TenantId tenant, UUID staffId) {
        if (staffId == null) {
            return null;
        }
        return jdbc.sql("select display_name from staff_users where restaurant_id = :tenant and id = :id")
                .param("tenant", tenant.value())
                .param("id", staffId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    // -------------------------------------------------------------------------------------- the attribution

    /**
     * Claims every settled row of this window that no Z-read has claimed yet, which is what makes "exactly one
     * Z-read" a column rather than an inference. It runs inside the inserting transaction and only ever touches an
     * unattributed row, so no row can be claimed twice and a row that commits after this read's queries is still
     * unattributed when the next read runs.
     *
     * @return how many rows this read claimed
     */
    @Transactional(propagation = Propagation.MANDATORY)
    int attribute(TenantId tenant, UUID zReadId, Instant cutoffAt) {
        int payments = jdbc.sql("""
                update payments set z_read_id = :zReadId
                 where restaurant_id = :tenant and z_read_id is null and status = 'PAID'
                   and paid_at < :cutoff
                """)
                .param("zReadId", zReadId)
                .param("tenant", tenant.value())
                .param("cutoff", timestamp(cutoffAt))
                .update();
        int refunds = jdbc.sql("""
                update order_refunds set z_read_id = :zReadId
                 where restaurant_id = :tenant and z_read_id is null and status = 'SUCCEEDED'
                   and settled_at < :cutoff
                """)
                .param("zReadId", zReadId)
                .param("tenant", tenant.value())
                .param("cutoff", timestamp(cutoffAt))
                .update();
        return payments + refunds;
    }

    /**
     * Serialises the day close of one restaurant against itself. Two managers closing at the same moment meet
     * here rather than on a unique key, and the lock is released by the transaction that took it.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void lockDayClose(TenantId tenant) {
        jdbc.sql("select pg_advisory_xact_lock(:classifier, :key)")
                .param("classifier", DAY_CLOSE_LOCK)
                .param("key", tenant.value().hashCode())
                .query((rs, row) -> Boolean.TRUE)
                .single();
    }

    // -------------------------------------------------------------------------------------------- plumbing

    private JdbcClient.StatementSpec bind(JdbcClient.StatementSpec statement, TenantId tenant, Scope scope) {
        JdbcClient.StatementSpec bound = statement.param("tenant", tenant.value());
        if (scope instanceof Scope.Window window) {
            return bound.param("from", timestamp(window.start())).param("until", timestamp(window.until()));
        }
        return bound.param("zReadId", ((Scope.Attributed) scope).zReadId());
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static ReadTendersView tenders(java.sql.ResultSet rs) throws java.sql.SQLException {
        long cash = rs.getLong("cash_centavos");
        long card = rs.getLong("card_centavos");
        long gcash = rs.getLong("gcash_centavos");
        long paymaya = rs.getLong("paymaya_centavos");
        long qrph = rs.getLong("qrph_centavos");
        List<ReadTenderRowView> rows = List.of(
                new ReadTenderRowView(RAILS.get(0), rs.getLong("cash_count"), cash),
                new ReadTenderRowView(RAILS.get(1), rs.getLong("card_count"), card),
                new ReadTenderRowView(RAILS.get(2), rs.getLong("gcash_count"), gcash),
                new ReadTenderRowView(RAILS.get(3), rs.getLong("paymaya_count"), paymaya),
                new ReadTenderRowView(RAILS.get(4), rs.getLong("qrph_count"), qrph));
        // The provider total is the sum of the four provider rails, not "everything that is not cash": that is
        // what keeps the stored row's tender split true even for a payment whose method the provider never named.
        return new ReadTendersView(rows, cash, card + gcash + paymaya + qrph);
    }

    private static ReadChannelsView channels(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ReadChannelsView(rs.getLong("dine_in_qr_centavos"), rs.getLong("dine_in_staff_centavos"),
                rs.getLong("takeout_centavos"));
    }

    private static ReadReceiptsView receipts(java.sql.ResultSet rs) throws java.sql.SQLException {
        Long firstSequence = (Long) rs.getObject("first_sequence");
        Long lastSequence = (Long) rs.getObject("last_sequence");
        return new ReadReceiptsView(rs.getLong("receipt_count"), firstSequence, lastSequence, null, null,
                rs.getLong("unreceipted_count"), rs.getLong("unreceipted_amount"));
    }

    /**
     * The sale block as the query answers it, before the service turns it into a document.
     *
     * @param receiptedPaymentsCentavos what the receipted sales of the window were paid, which must equal the sum
     *        of their frozen receipt totals: the identity that ties the tax block to money that actually moved
     */
    record Sales(long saleCount, long grossCentavos, long serviceChargeCentavos, ReadDiscountsView discounts,
            ReadVatView vat, long receiptedSalesCentavos, long receiptedPaymentsCentavos,
            ReadTendersView tenders, ReadChannelsView channels, ReadReceiptsView receipts) {

        ReadSalesView salesView(long refundedCentavos) {
            return new ReadSalesView(saleCount, grossCentavos, serviceChargeCentavos, receiptedSalesCentavos,
                    refundedCentavos, Math.subtractExact(receiptedSalesCentavos, refundedCentavos));
        }
    }

    /** What moved through one drawer, or through the drawers a window closed. */
    record Drawer(long shiftCount, long openingFloatCentavos, long cashSalesCentavos, long cashSaleCount,
            long cashRefundedCentavos, long paidInCentavos, long paidOutCentavos) {

        long expectedCentavos() {
            return CashDrawerPolicy.expected(openingFloatCentavos, cashSalesCentavos, cashRefundedCentavos,
                    paidInCentavos, paidOutCentavos);
        }

        DrawerBlockView view(Long countedCentavos, boolean varianceApproved, long unattributedCount,
                long unattributedCentavos) {
            long expected = expectedCentavos();
            Long variance = countedCentavos == null ? null
                    : CashDrawerPolicy.variance(countedCentavos, expected);
            return new DrawerBlockView(openingFloatCentavos, cashSalesCentavos, cashSaleCount,
                    cashRefundedCentavos, paidInCentavos, paidOutCentavos, expected, countedCentavos, variance,
                    variance == null ? null : CashDrawerPolicy.withinTolerance(variance), varianceApproved,
                    CashDrawerPolicy.TOLERANCE_CENTAVOS, shiftCount, unattributedCount, unattributedCentavos);
        }
    }

    /** What the closed shifts of a window counted, and how many of them still owe a manager's approval. */
    record Counted(long countedCentavos, long expectedCentavos, long unapprovedVarianceCount) {
    }

    /** Cash that moved through no drawer at all. */
    record Unattributed(long count, long amountCentavos) {
    }
}
