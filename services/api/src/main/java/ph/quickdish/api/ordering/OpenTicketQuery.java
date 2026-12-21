package ph.quickdish.api.ordering;

import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The one question another feature asks about an order's open work, so {@code order_destination_tickets} keeps a
 * single owner. The kitchen must refuse to remove a station whose own board still has unfinished orders, and it
 * cannot reach this feature's tables, so it asks here — exactly as this feature reads refunds through
 * {@code payment.OrderRefundQuery}.
 *
 * <p>It is a leaf on {@link JdbcClient} and nothing else, which keeps the two features out of a
 * constructor-injection cycle, and it runs inside the caller's transaction, which {@link Propagation#MANDATORY}
 * enforces: the answer and the delete it gates are one decision.
 */
@Service
public class OpenTicketQuery {

    private final JdbcClient jdbc;

    OpenTicketQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Whether this restaurant has an order whose work at this station a cook has not finished.
     *
     * @param stationId the station whose own board is asked about; the order's kitchen-board tickets are never
     *        counted, because they belong to no station
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean hasOpenTicket(TenantId tenant, UUID stationId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(stationId, "stationId");
        return jdbc.sql("""
                select exists (select 1 from order_destination_tickets
                                where restaurant_id = :tenant and station_id = :stationId
                                  and status in ('NEW', 'PREPARING'))
                """)
                .param("tenant", tenant.value())
                .param("stationId", stationId)
                .query(Boolean.class)
                .single();
    }
}
