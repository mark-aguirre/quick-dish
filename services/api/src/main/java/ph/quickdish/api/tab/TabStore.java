package ph.quickdish.api.tab;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;

/**
 * The hand-written statements this feature needs beside its own entities: resolving a diner's token into a tab,
 * reading the rounds and their frozen lines, and recomputing the two sums the database keeps honest. It is also the
 * implementation of {@link TabQuery}, which is the only way another feature sees any of it.
 *
 * <p>Every statement is scoped by restaurant id, and no filter value is ever concatenated into the SQL. The one
 * exception to "tenant first" is {@link #authorize}, which starts from a token hash and has no tenant yet: it is
 * the same shape the order status route already uses, and the row it finds is what scopes every later read.
 */
@Component
class TabStore implements TabQuery {

    /** The statuses a round contributes nothing from: cancelled food and food that was never paid for. */
    private static final String LIVE_ROUND = "o.status not in ('CANCELLED', 'PAYMENT_FAILED')";

    /** The {@code order_items.source} value of a line a merchant campaign added. */
    private static final String REWARD_SOURCE = "PROMOTION_REWARD";

    private final JdbcClient jdbc;

    TabStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** A tab the caller proved they hold, with the restaurant that then scopes everything. */
    record AuthorizedTab(UUID tabId, TenantId tenantId) {
    }

    /**
     * One round of a tab, as the diner's page and the staff console show it.
     *
     * @param netCentavos what this round contributes to the bill: its line totals less the promotions on it
     * @param live false for a cancelled round or one that never reached the kitchen, which contributes nothing
     */
    record Round(UUID orderId, UUID publicId, String orderNumber, int roundSequence, UUID chairId,
            String chairLabel, OrderStatus status, Instant placedAt, long netCentavos, boolean live) {
    }

    /**
     * One frozen line of one live round, in the shape an allocation and a statutory calculation both need.
     *
     * @param rewardLine whether a campaign added the line, which puts it out of a statutory claim's reach
     * @param bundleLine whether the line belongs to a bundle instance, for the same reason
     */
    record RoundLine(UUID orderId, UUID orderItemId, int position, String productName, int quantity,
            long lineTotalCentavos, long merchantDiscountCentavos, TaxTreatment taxTreatment,
            boolean statutoryDiscountEligible, boolean rewardLine, boolean bundleLine, UUID chairId,
            String chairLabel) {

        /** The amount the statutory layer works from: the catalog gross less the promotion the line kept. */
        long netCentavos() {
            return Math.subtractExact(lineTotalCentavos, merchantDiscountCentavos);
        }
    }

    /** What one merchant promotion application took off one line of one round. */
    record Footprint(UUID orderId, UUID applicationId, PromotionType promotionType,
            long applicationDiscountCentavos, UUID orderItemId, long discountCentavos) {
    }

    /** One tab as the staff list shows it, with the counts the console needs beside the money. */
    record Summary(UUID id, int tabNumber, String tableLabel, TabStatus status, TabCloseReason closedReason,
            Instant openedAt, Instant closedAt, Instant flaggedAt, long roundCount, long shareCount,
            long paidShareCount, int serviceChargeRateBasisPoints, long amountDueCentavos, long paidCentavos,
            long unpaidCentavos) {
    }

    // ------------------------------------------------------------------------------------- the capability

    /**
     * Validates the public-id and token pair without exposing whether either value exists. A missing, malformed or
     * wrong token, another tab's token and an unknown tab all answer the same empty result.
     */
    @Transactional(readOnly = true)
    Optional<AuthorizedTab> authorize(String publicId, String token) {
        if (!TabTokens.isWellFormed(token)) {
            return Optional.empty();
        }
        Optional<UUID> id = parseUuid(publicId);
        if (id.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql("""
                select id, restaurant_id
                  from tabs
                 where public_id = :publicId and access_token_hash = :hash
                """)
                .param("publicId", id.get())
                .param("hash", TabTokens.hash(token))
                .query((rs, row) -> new AuthorizedTab(rs.getObject("id", UUID.class),
                        new TenantId(rs.getObject("restaurant_id", UUID.class))))
                .optional();
    }

    /**
     * The tab one token names, for the one route that has no public id to match it against: a round is addressed
     * by the chair's scene token, and the tab token only says which bill to add it to. The token's SHA-256 is
     * still the only form compared, and a token that names nothing answers empty rather than an error, so the
     * caller refuses with the same {@code 404} everything else does.
     */
    @Transactional(readOnly = true)
    Optional<AuthorizedTab> authorizeByToken(String token) {
        if (!TabTokens.isWellFormed(token)) {
            return Optional.empty();
        }
        return jdbc.sql("select id, restaurant_id from tabs where access_token_hash = :hash")
                .param("hash", TabTokens.hash(token))
                .query((rs, row) -> new AuthorizedTab(rs.getObject("id", UUID.class),
                        new TenantId(rs.getObject("restaurant_id", UUID.class))))
                .optional();
    }

    /** A path value that must be a UUID, which every tab route matches together with the tenant. */
    static Optional<UUID> parseUuid(String value) {
        if (value == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    // ------------------------------------------------------------------------------------------- rounds

    /** Every round of one tab, oldest first. A cancelled round is present and contributes nothing. */
    @Transactional(readOnly = true)
    List<Round> rounds(TenantId tenant, UUID tabId) {
        return jdbc.sql("""
                select o.id, o.public_id, o.order_number, o.tab_round_sequence, o.chair_id, o.chair_label,
                       o.status, o.created_at,
                       coalesce((select sum(i.line_total_centavos - i.merchant_discount_centavos)
                                   from order_items i
                                  where i.restaurant_id = o.restaurant_id and i.order_id = o.id), 0) as net_centavos
                  from orders o
                 where o.restaurant_id = :tenant and o.tab_id = :tabId
                 order by o.tab_round_sequence
                """)
                .param("tenant", tenant.value())
                .param("tabId", tabId)
                .query((rs, row) -> {
                    OrderStatus status = OrderStatus.valueOf(rs.getString("status"));
                    boolean live = status != OrderStatus.CANCELLED && status != OrderStatus.PAYMENT_FAILED;
                    return new Round(rs.getObject("id", UUID.class), rs.getObject("public_id", UUID.class),
                            rs.getString("order_number"), rs.getInt("tab_round_sequence"),
                            rs.getObject("chair_id", UUID.class), rs.getString("chair_label"), status,
                            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                            live ? rs.getLong("net_centavos") : 0, live);
                })
                .list();
    }

    /**
     * One round's lines as the diner's page shows them, with the options they chose, the units the restaurant
     * took back and the stored line id a split assignment names. It is the order status page's shape plus that id,
     * so a round reads exactly like the order it is and its units can still be assigned to a share.
     */
    @Transactional(readOnly = true)
    List<TabViews.RoundItem> roundItems(TenantId tenant, UUID orderId) {
        Map<UUID, List<ph.quickdish.api.ordering.PublicOrderView.Modifier>> chosen = new LinkedHashMap<>();
        jdbc.sql("""
                select order_item_id, group_name, option_name, price_delta_centavos
                  from order_item_modifiers
                 where restaurant_id = :tenant and order_id = :orderId
                 order by position
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> Map.entry(rs.getObject("order_item_id", UUID.class),
                        new ph.quickdish.api.ordering.PublicOrderView.Modifier(rs.getString("group_name"),
                                rs.getString("option_name"), rs.getLong("price_delta_centavos"))))
                .list()
                .forEach(entry -> chosen.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                        .add(entry.getValue()));
        return jdbc.sql("""
                select i.id, i.product_name, i.quantity, i.unit_price_centavos, i.note, i.line_total_centavos,
                       i.merchant_discount_centavos, i.reward_promotion_name, i.bundle_promotion_name,
                       coalesce((select sum(l.quantity) from order_refund_lines l
                                  join order_refunds r
                                    on r.restaurant_id = l.restaurant_id and r.id = l.refund_id
                                 where l.restaurant_id = i.restaurant_id and l.order_item_id = i.id
                                   and r.status <> 'FAILED'), 0) as cancelled_quantity
                  from order_items i
                 where i.restaurant_id = :tenant and i.order_id = :orderId
                 order by i.position
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> {
                    long lineTotal = rs.getLong("line_total_centavos");
                    long discount = rs.getLong("merchant_discount_centavos");
                    UUID orderItemId = rs.getObject("id", UUID.class);
                    return TabViews.RoundItem.of(orderItemId,
                            new ph.quickdish.api.ordering.PublicOrderView.Item(rs.getString("product_name"),
                                    rs.getInt("quantity"), rs.getLong("unit_price_centavos"), rs.getString("note"),
                                    lineTotal, discount, Math.subtractExact(lineTotal, discount),
                                    rs.getString("reward_promotion_name"), rs.getString("bundle_promotion_name"),
                                    List.copyOf(chosen.getOrDefault(orderItemId, List.of())),
                                    rs.getInt("cancelled_quantity")));
                })
                .list();
    }

    /** The frozen lines of this tab's live rounds, which is what a plan allocates and a share is priced from. */
    @Transactional(propagation = Propagation.MANDATORY)
    List<RoundLine> liveRoundLines(TenantId tenant, UUID tabId) {
        return jdbc.sql("""
                select i.order_id, i.id as order_item_id, i.position, i.product_name, i.quantity,
                       i.line_total_centavos, i.merchant_discount_centavos, i.tax_treatment,
                       i.statutory_discount_eligible, i.source, i.bundle_instance_id,
                       o.chair_id, o.chair_label, o.tab_round_sequence
                  from order_items i
                  join orders o on o.restaurant_id = i.restaurant_id and o.id = i.order_id
                 where i.restaurant_id = :tenant and o.tab_id = :tabId and %s
                 order by o.tab_round_sequence, i.position
                """.formatted(LIVE_ROUND))
                .param("tenant", tenant.value())
                .param("tabId", tabId)
                .query((rs, row) -> new RoundLine(rs.getObject("order_id", UUID.class),
                        rs.getObject("order_item_id", UUID.class), rs.getInt("position"),
                        rs.getString("product_name"), rs.getInt("quantity"),
                        rs.getLong("line_total_centavos"), rs.getLong("merchant_discount_centavos"),
                        TaxTreatment.valueOf(rs.getString("tax_treatment")),
                        rs.getBoolean("statutory_discount_eligible"),
                        REWARD_SOURCE.equals(rs.getString("source")),
                        rs.getObject("bundle_instance_id", UUID.class) != null,
                        rs.getObject("chair_id", UUID.class), rs.getString("chair_label")))
                .list();
    }

    /**
     * What each of this tab's live rounds received from the restaurant's own promotions, line by line. A claimed
     * share's merchant candidate is built by scaling these onto that share's weights, so the candidate is the
     * promotion the diner actually received rather than one recomputed from today's campaigns.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    List<Footprint> promotionFootprints(TenantId tenant, UUID tabId) {
        return jdbc.sql("""
                select d.order_id,
                       a.id                as application_id,
                       a.promotion_type    as promotion_type,
                       a.discount_centavos as application_discount_centavos,
                       d.order_item_id     as order_item_id,
                       sum(d.discount_centavos) as discount_centavos
                  from order_promotion_adjustments d
                  join order_promotion_applications a
                    on a.restaurant_id = d.restaurant_id and a.order_id = d.order_id and a.id = d.application_id
                  join orders o on o.restaurant_id = d.restaurant_id and o.id = d.order_id
                 where d.restaurant_id = :tenant and o.tab_id = :tabId and %s
                 group by d.order_id, a.id, a.promotion_type, a.discount_centavos, d.order_item_id
                 order by a.id, d.order_item_id
                """.formatted(LIVE_ROUND))
                .param("tenant", tenant.value())
                .param("tabId", tabId)
                .query((rs, row) -> new Footprint(rs.getObject("order_id", UUID.class),
                        rs.getObject("application_id", UUID.class),
                        PromotionType.valueOf(rs.getString("promotion_type")),
                        rs.getLong("application_discount_centavos"),
                        rs.getObject("order_item_id", UUID.class), rs.getLong("discount_centavos")))
                .list();
    }

    /** The net of this tab's live rounds, which is the base of its running total while it is open. */
    @Transactional(propagation = Propagation.MANDATORY)
    long liveRoundNet(TenantId tenant, UUID tabId) {
        return jdbc.sql("""
                select coalesce(sum(i.line_total_centavos - i.merchant_discount_centavos), 0)
                  from order_items i
                  join orders o on o.restaurant_id = i.restaurant_id and o.id = i.order_id
                 where i.restaurant_id = :tenant and o.tab_id = :tabId and %s
                """.formatted(LIVE_ROUND))
                .param("tenant", tenant.value())
                .param("tabId", tabId)
                .query(Long.class)
                .single();
    }

    /**
     * How many split plans this tab has had, cancelled ones included. A cancelled plan keeps its shares and their
     * payment references for ever, so the next plan's references have to be told apart from them.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    int countSplits(TenantId tenant, UUID tabId) {
        return jdbc.sql("select count(*) from tab_splits where restaurant_id = :tenant and tab_id = :tabId")
                .param("tenant", tenant.value())
                .param("tabId", tabId)
                .query(Integer.class)
                .single();
    }

    /**
     * Whether this caller key already placed a round on this tab. The staff round path asks it so a repeat is
     * answered whatever the tab's state has become: a replay creates nothing, so refusing it because the table has
     * since asked for the bill would turn a lost response into a refusal of work that was already done. A new
     * round still needs an open tab.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean hasRoundForRequestKey(TenantId tenant, UUID tabId, UUID clientRequestId) {
        if (clientRequestId == null) {
            return false;
        }
        return jdbc.sql("""
                select exists(
                    select 1
                      from orders
                     where restaurant_id = :tenant and tab_id = :tabId and client_request_id = :key)
                """)
                .param("tenant", tenant.value())
                .param("tabId", tabId)
                .param("key", clientRequestId)
                .query(Boolean.class)
                .single();
    }

    /** The next round number of one tab, which the unique key on the pair makes gap-free within the tab. */
    @Transactional(propagation = Propagation.MANDATORY)
    int nextRoundSequence(TenantId tenant, UUID tabId) {
        Integer last = jdbc.sql("""
                select max(tab_round_sequence)
                  from orders
                 where restaurant_id = :tenant and tab_id = :tabId
                """)
                .param("tenant", tenant.value())
                .param("tabId", tabId)
                .query(Integer.class)
                .optional()
                .orElse(null);
        return last == null ? 1 : last + 1;
    }

    /**
     * The tab one round belongs to, or empty when the order is not a round at all. The staff cancel path asks it
     * so a round whose share is paid can be refused with a sentence that points at the refund instead.
     */
    @Transactional(readOnly = true)
    Optional<UUID> tabOfRound(TenantId tenant, UUID orderId) {
        return jdbc.sql("select tab_id from orders where restaurant_id = :tenant and id = :orderId")
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query(UUID.class)
                .optional();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean roundIsSettled(TenantId tenant, UUID orderId) {
        return jdbc.sql("""
                select exists(
                    select 1
                      from tab_share_items si
                      join tab_shares s on s.restaurant_id = si.restaurant_id and s.id = si.share_id
                     where si.restaurant_id = :tenant and si.order_id = :orderId and s.status = 'PAID')
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query(Boolean.class)
                .single();
    }

    // -------------------------------------------------------------------------------------------- money

    /**
     * The sum of this tab's paid shares, recomputed rather than incremented. The settlement reads it while holding
     * the tab's row lock, so a lost update cannot close a tab that is a share short.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    long paidShareTotal(TenantId tenant, UUID tabId) {
        return jdbc.sql("""
                select coalesce(sum(amount_due_centavos), 0)
                  from tab_shares
                 where restaurant_id = :tenant and tab_id = :tabId and status = 'PAID'
                """)
                .param("tenant", tenant.value())
                .param("tabId", tabId)
                .query(Long.class)
                .single();
    }

    // --------------------------------------------------------------------------------------- staff list

    @Transactional(readOnly = true)
    long countTabs(TenantId tenant, TabStatus status) {
        return jdbc.sql("""
                select count(*)
                  from tabs t
                 where t.restaurant_id = :tenant
                   and (:status::text is null and t.status <> 'CLOSED' or t.status = :status::text)
                """)
                .param("tenant", tenant.value())
                .param("status", status == null ? null : status.name())
                .query(Long.class)
                .single();
    }

    /** One page of tabs, newest first. An absent status filter lists the open and settling ones. */
    @Transactional(readOnly = true)
    List<Summary> listTabs(TenantId tenant, TabStatus status, int page, int size) {
        return jdbc.sql("""
                select t.id, t.tab_number, t.table_label, t.status, t.closed_reason, t.created_at, t.closed_at,
                       t.flagged_at, t.service_charge_rate_bp, t.amount_due_centavos, t.paid_centavos,
                       t.unpaid_centavos,
                       (select count(*) from orders o
                         where o.restaurant_id = t.restaurant_id and o.tab_id = t.id)            as round_count,
                       (select count(*) from tab_shares s
                         join tab_splits sp on sp.restaurant_id = s.restaurant_id and sp.id = s.split_id
                        where s.restaurant_id = t.restaurant_id and s.tab_id = t.id
                          and sp.cancelled_at is null)                                          as share_count,
                       (select count(*) from tab_shares s
                        where s.restaurant_id = t.restaurant_id and s.tab_id = t.id
                          and s.status = 'PAID')                                                as paid_share_count
                  from tabs t
                 where t.restaurant_id = :tenant
                   and (:status::text is null and t.status <> 'CLOSED' or t.status = :status::text)
                 order by t.created_at desc, t.id desc
                 limit :limit offset :offset
                """)
                .param("tenant", tenant.value())
                .param("status", status == null ? null : status.name())
                .param("limit", size)
                .param("offset", (long) page * size)
                .query(TabStore::summaryRow)
                .list();
    }

    private static Summary summaryRow(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Summary(rs.getObject("id", UUID.class), rs.getInt("tab_number"), rs.getString("table_label"),
                TabStatus.valueOf(rs.getString("status")),
                rs.getString("closed_reason") == null ? null
                        : TabCloseReason.valueOf(rs.getString("closed_reason")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                instant(rs.getObject("closed_at", OffsetDateTime.class)),
                instant(rs.getObject("flagged_at", OffsetDateTime.class)),
                rs.getLong("round_count"), rs.getLong("share_count"), rs.getLong("paid_share_count"),
                rs.getInt("service_charge_rate_bp"), rs.getLong("amount_due_centavos"),
                rs.getLong("paid_centavos"), rs.getLong("unpaid_centavos"));
    }

    /** One tab's summary, with the same counts the list carries, whatever its status. */
    @Transactional(readOnly = true)
    Optional<Summary> summary(TenantId tenant, UUID tabId) {
        return jdbc.sql("""
                select t.id, t.tab_number, t.table_label, t.status, t.closed_reason, t.created_at, t.closed_at,
                       t.flagged_at, t.service_charge_rate_bp, t.amount_due_centavos, t.paid_centavos,
                       t.unpaid_centavos,
                       (select count(*) from orders o
                         where o.restaurant_id = t.restaurant_id and o.tab_id = t.id)            as round_count,
                       (select count(*) from tab_shares s
                         join tab_splits sp on sp.restaurant_id = s.restaurant_id and sp.id = s.split_id
                        where s.restaurant_id = t.restaurant_id and s.tab_id = t.id
                          and sp.cancelled_at is null)                                          as share_count,
                       (select count(*) from tab_shares s
                        where s.restaurant_id = t.restaurant_id and s.tab_id = t.id
                          and s.status = 'PAID')                                                as paid_share_count
                  from tabs t
                 where t.restaurant_id = :tenant and t.id = :tabId
                """)
                .param("tenant", tenant.value())
                .param("tabId", tabId)
                .query(TabStore::summaryRow)
                .optional();
    }

    /** The tabs a sweep may flag: not closed, never flagged, and with no activity since the cutoff. */
    @Transactional(readOnly = true)
    List<UUID> tabsIdleSince(Instant cutoff, int batchSize) {
        return jdbc.sql("""
                select id
                  from tabs
                 where status <> 'CLOSED' and flagged_at is null and updated_at < :cutoff
                 order by updated_at
                 limit :batch
                """)
                .param("cutoff", OffsetDateTime.ofInstant(cutoff, java.time.ZoneOffset.UTC))
                .param("batch", batchSize)
                .query(UUID.class)
                .list();
    }

    /** The restaurant one tab belongs to, for a pass that reads across all of them. */
    @Transactional(readOnly = true)
    Optional<TenantId> tenantOfTab(UUID tabId) {
        return jdbc.sql("select restaurant_id from tabs where id = :tabId")
                .param("tabId", tabId)
                .query(UUID.class)
                .optional()
                .map(TenantId::new);
    }

    // ---------------------------------------------------------------------------------- the exported port

    @Override
    @Transactional(readOnly = true)
    public Optional<TabShareFacts> findShare(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        if (shareId == null) {
            return Optional.empty();
        }
        return jdbc.sql("""
                select s.id, s.tab_id, t.tab_number, s.share_index, s.label, s.chair_label, s.payment_reference,
                       s.status, s.calculation_snapshot_id, s.claim_id, s.gross_centavos,
                       s.merchant_discount_centavos, s.payable_centavos, s.service_charge_centavos,
                       s.amount_due_centavos
                  from tab_shares s
                  join tabs t on t.restaurant_id = s.restaurant_id and t.id = s.tab_id
                 where s.restaurant_id = :tenant and s.id = :shareId
                """)
                .param("tenant", tenant.value())
                .param("shareId", shareId)
                .query((rs, row) -> new TabShareFacts(rs.getObject("id", UUID.class),
                        rs.getObject("tab_id", UUID.class), rs.getInt("tab_number"), rs.getInt("share_index"),
                        rs.getString("label"), rs.getString("chair_label"), rs.getString("payment_reference"),
                        TabShareStatus.valueOf(rs.getString("status")),
                        rs.getObject("calculation_snapshot_id", UUID.class),
                        rs.getObject("claim_id", UUID.class), rs.getLong("gross_centavos"),
                        rs.getLong("merchant_discount_centavos"), rs.getLong("payable_centavos"),
                        rs.getLong("service_charge_centavos"), rs.getLong("amount_due_centavos")))
                .optional();
    }

    @Override
    @Transactional(readOnly = true)
    public List<TabShareLine> shareLines(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        if (shareId == null) {
            return List.of();
        }
        return jdbc.sql("""
                select si.order_id, si.order_item_id, si.quantity, si.gross_centavos,
                       si.merchant_discount_centavos, si.tax_treatment, si.statutory_discount_eligible
                  from tab_share_items si
                  join order_items i
                    on i.restaurant_id = si.restaurant_id and i.order_id = si.order_id and i.id = si.order_item_id
                  join orders o on o.restaurant_id = si.restaurant_id and o.id = si.order_id
                 where si.restaurant_id = :tenant and si.share_id = :shareId
                 order by o.tab_round_sequence, i.position
                """)
                .param("tenant", tenant.value())
                .param("shareId", shareId)
                .query((rs, row) -> new TabShareLine(rs.getObject("order_id", UUID.class),
                        rs.getObject("order_item_id", UUID.class), (Integer) rs.getObject("quantity"),
                        rs.getLong("gross_centavos"), rs.getLong("merchant_discount_centavos"),
                        TaxTreatment.valueOf(rs.getString("tax_treatment")),
                        rs.getBoolean("statutory_discount_eligible")))
                .list();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> singleShareOf(TenantId tenant, UUID orderId, Collection<UUID> orderItemIds) {
        Objects.requireNonNull(tenant, "tenant");
        if (orderId == null || orderItemIds == null || orderItemIds.isEmpty()) {
            return Optional.empty();
        }
        // A row with no unit count is a portion of a line, which no line refund can name; a line whose units sit
        // in more than one share answers more than one row here and is refused by the caller.
        List<UUID> shares = jdbc.sql("""
                select distinct si.share_id
                  from tab_share_items si
                 where si.restaurant_id = :tenant and si.order_id = :orderId
                   and si.order_item_id in (:orderItemIds)
                   and si.quantity is not null
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .param("orderItemIds", List.copyOf(orderItemIds))
                .query(UUID.class)
                .list();
        if (shares.size() != 1) {
            return Optional.empty();
        }
        long named = jdbc.sql("""
                select count(distinct si.order_item_id)
                  from tab_share_items si
                 where si.restaurant_id = :tenant and si.share_id = :shareId and si.order_id = :orderId
                   and si.order_item_id in (:orderItemIds) and si.quantity is not null
                """)
                .param("tenant", tenant.value())
                .param("shareId", shares.getFirst())
                .param("orderId", orderId)
                .param("orderItemIds", List.copyOf(orderItemIds))
                .query(Long.class)
                .single();
        return named == orderItemIds.stream().distinct().count() ? Optional.of(shares.getFirst())
                : Optional.empty();
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> liveTabTableLabels(TenantId tenant, int limit) {
        Objects.requireNonNull(tenant, "tenant");
        return jdbc.sql("""
                select table_label
                  from tabs
                 where restaurant_id = :tenant and status <> 'CLOSED'
                 order by created_at desc
                 limit :limit
                """)
                .param("tenant", tenant.value())
                .param("limit", limit)
                .query(String.class)
                .list();
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
