package ph.quickdish.api.receipt;

import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * How far one restaurant's receipt counter has run, for the features that need to know whether it has started.
 *
 * <p>The settings screen needs exactly one fact from the receipt feature: has this restaurant issued a receipt
 * yet. If it has, the invoice series range is frozen, because moving the start would mint a number that is
 * already printed and the unique key would refuse it at the worst possible moment — inside a paid sale's first
 * receipt read. The same number says whether the series has run past the last number the permit authorises.
 *
 * <p>It is a read of the counter row rather than of {@code receipts}: the counter is what allocates, it is one row
 * per restaurant, and it answers without scanning a table that grows with sales.
 */
@Component
public class ReceiptNumberLedger {

    private final JdbcClient jdbc;

    ReceiptNumberLedger(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The last number this restaurant allocated, or empty when it has issued no receipt at all. */
    @Transactional(readOnly = true)
    public Optional<Long> lastSequenceNumber(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        return jdbc.sql("select last_number from restaurant_receipt_counters where restaurant_id = :restaurantId")
                .param("restaurantId", tenant.value())
                .query(Long.class)
                .optional();
    }
}
