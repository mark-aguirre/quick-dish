package ph.quickdish.api.kitchen;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.ordering.CheckoutItems.Line;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.ordering.OrderPaymentRelease;
import ph.quickdish.api.ordering.PendingCheckout;
import ph.quickdish.api.ordering.StartCheckoutCommand;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * Where an order's work goes, end to end: a line is routed at checkout and frozen on the order, the release opens
 * one ticket per destination the order's lines belong to, each board works its own ticket, and the order itself is
 * the aggregate of them. Every order here is placed through the real checkout and released through the real
 * payment release, because ticket creation only happens on that path.
 *
 * <p>The cases cover the five things a restaurant can observe: a mixed order split across two boards and
 * completing only when both have; an order whose every line needs no ticket, which is completed at release and
 * reaches no board at all; a product override beating its category, the null-station override included; a
 * transition that names no station, which moves the only ticket and is refused when the work is split across
 * station boards alone; and a configuration change, which never moves an order already being cooked. The
 * migration's backfill is covered here too, against orders seeded after Flyway has run, because the harness
 * migrates to the head at bootstrap and cannot stage a target version.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class OrderRoutingIT {

    private static final String BOARD = "/api/staff/v1/kitchen/orders";
    private static final String STATIONS = "/api/staff/v1/kitchen/stations";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private CheckoutService checkout;
    @Autowired
    private OrderPaymentRelease release;
    @Autowired
    private PlatformTransactionManager transactions;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private TransactionTemplate transaction;
    private UUID casaId;
    private UUID azulId;
    private TableResolution casaTable;
    private String casaAdmin;
    private String casaKitchen;
    private String azulKitchen;
    private UUID mains;
    private UUID drinks;
    private UUID sinigang;
    private UUID beer;
    private int requests;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        transaction = new TransactionTemplate(transactions);
        casaId = restaurant("casa-verde", "Casa Verde");
        azulId = restaurant("casa-azul", "Casa Azul");
        casaTable = table(casaId, "Casa Verde", "casa-verde", "Table 7");
        casaAdmin = token(casaId, "ADMIN");
        casaKitchen = token(casaId, "KITCHEN");
        azulKitchen = token(azulId, "KITCHEN");
        mains = category(casaId, "Mains");
        drinks = category(casaId, "Drinks");
        sinigang = product(casaId, mains, "Sinigang", 18_000);
        beer = product(casaId, drinks, "San Miguel", 9_000);
        requests = 0;
    }

    // --------------------------------------------------------------- a mixed order across two boards

    @Test
    void aMixedOrderOpensOneTicketPerBoardAndCompletesOnlyWhenEveryBoardHas() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        routeCategory(drinks, bar);
        UUID orderId = placeAndRelease(new Line(sinigang, 1, null, List.of()), new Line(beer, 2, null, List.of()));

        assertThat(orderStatus(orderId)).isEqualTo("NEW");
        assertThat(ticketRows(orderId)).containsExactly(Map.entry("kitchen", "NEW"), Map.entry("Bar", "NEW"));

        Response board = http.get(BOARD, casaKitchen);
        assertThat(board.status()).isEqualTo(200);
        assertThat(board.<List<String>>json("$.orders[0].tickets[*].stationName")).containsExactly(null, "Bar");
        assertThat(board.<List<String>>json("$.orders[0].items[*].destination"))
                .containsExactly("KITCHEN_BOARD", "SEPARATE_BOARD");
        assertThat(board.<List<String>>json("$.orders[0].items[*].stationName")).containsExactly(null, "Bar");

        // The bar works its own ticket. The order starts preparing, and completing that ticket does not complete
        // the order, because the kitchen still has food on the pass.
        assertThat(advance(casaKitchen, orderId, version(orderId), bar, "PREPARING").status()).isEqualTo(200);
        assertThat(orderStatus(orderId)).isEqualTo("PREPARING");
        assertThat(advance(casaKitchen, orderId, version(orderId), bar, "COMPLETED").status()).isEqualTo(200);
        assertThat(orderStatus(orderId)).as("the kitchen has not finished").isEqualTo("PREPARING");
        assertThat(ticketRows(orderId)).containsExactly(Map.entry("kitchen", "NEW"), Map.entry("Bar", "COMPLETED"));
        assertThat(http.get(BOARD, casaKitchen).<List<String>>json("$.orders[*].id"))
                .as("the order is still on the board, because one board still has work")
                .containsExactly(orderId.toString());

        assertThat(advance(casaKitchen, orderId, version(orderId), null, "PREPARING").status()).isEqualTo(200);
        assertThat(orderStatus(orderId)).isEqualTo("PREPARING");
        assertThat(advance(casaKitchen, orderId, version(orderId), null, "COMPLETED").status()).isEqualTo(200);

        assertThat(orderStatus(orderId)).isEqualTo("COMPLETED");
        assertThat(http.get(BOARD, casaKitchen).<List<String>>json("$.orders[*].id")).isEmpty();
        // The customer's progress list: one entry per status it really reached, and PREPARING only once however
        // many boards started.
        assertThat(timeline(orderId)).containsExactly("AWAITING_PAYMENT", "NEW", "PREPARING", "COMPLETED");
    }

    @Test
    void everyTicketTapRaisesTheVersionSoAnotherBoardSeesTheChange() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        routeCategory(drinks, bar);
        UUID orderId = placeAndRelease(new Line(sinigang, 1, null, List.of()), new Line(beer, 1, null, List.of()));
        long first = version(orderId);

        assertThat(advance(casaKitchen, orderId, first, bar, "PREPARING").status()).isEqualTo(200);
        long afterBar = version(orderId);
        assertThat(afterBar).isEqualTo(first + 1);

        // The kitchen starting its own ticket leaves the derived status PREPARING, so the version still rises and
        // the timeline still gains nothing.
        assertThat(advance(casaKitchen, orderId, afterBar, null, "PREPARING").status()).isEqualTo(200);
        assertThat(version(orderId)).isEqualTo(afterBar + 1);
        assertThat(timeline(orderId)).containsExactly("AWAITING_PAYMENT", "NEW", "PREPARING");
    }

    // --------------------------------------------------------------- an order nobody has to make

    @Test
    void anOrderWhoseEveryLineNeedsNoTicketIsCompletedAtReleaseAndReachesNoBoard() {
        UUID bottles = station("Bottles", "NO_TICKET");
        routeCategory(drinks, bottles);

        UUID orderId = placeAndRelease(new Line(beer, 2, null, List.of()));

        assertThat(orderStatus(orderId)).isEqualTo("COMPLETED");
        assertThat(ticketRows(orderId)).as("no board ever shows it, so no ticket is opened").isEmpty();
        assertThat(timeline(orderId)).containsExactly("AWAITING_PAYMENT", "NEW", "COMPLETED");
        assertThat(http.get(BOARD, casaKitchen).<List<String>>json("$.orders[*].id")).isEmpty();
        assertThat(jdbc.queryForList("select destination from order_items where order_id = ?", String.class,
                orderId)).containsOnly("NO_TICKET");
    }

    @Test
    void aNoTicketLineBesideKitchenWorkIsOnNoBoardWhileTheOrderStillGoesToTheKitchen() {
        UUID bottles = station("Bottles", "NO_TICKET");
        routeCategory(drinks, bottles);

        UUID orderId = placeAndRelease(new Line(sinigang, 1, null, List.of()), new Line(beer, 1, null, List.of()));

        assertThat(orderStatus(orderId)).isEqualTo("NEW");
        assertThat(ticketRows(orderId)).containsExactly(Map.entry("kitchen", "NEW"));
        Response board = http.get(BOARD, casaKitchen);
        assertThat(board.<List<String>>json("$.orders[0].items[*].destination"))
                .as("the drink is on the ticket data, and the client is what keeps it off a board")
                .containsExactly("KITCHEN_BOARD", "NO_TICKET");
        assertThat(advance(casaKitchen, orderId, version(orderId), null, "PREPARING").status()).isEqualTo(200);
        assertThat(advance(casaKitchen, orderId, version(orderId), null, "COMPLETED").status()).isEqualTo(200);
        assertThat(orderStatus(orderId)).isEqualTo("COMPLETED");
    }

    // --------------------------------------------------------------------------- routing precedence

    @Test
    void aProductOverrideBeatsItsCategoryAndAnOverrideWithNoStationIsTheKitchenTicket() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        routeCategory(drinks, bar);
        // The milkshake sits in Drinks but is made in the kitchen: override on, station null.
        UUID milkshake = product(casaId, drinks, "Milkshake", 12_000);
        overrideProduct(milkshake, null);
        // And a dish of Mains that the bar actually assembles: override on, naming the bar.
        UUID ceviche = product(casaId, mains, "Kinilaw", 22_000);
        overrideProduct(ceviche, bar);

        UUID orderId = placeAndRelease(new Line(beer, 1, null, List.of()), new Line(milkshake, 1, null, List.of()),
                new Line(ceviche, 1, null, List.of()), new Line(sinigang, 1, null, List.of()));

        assertThat(jdbc.queryForList("select product_name || ':' || destination || ':' "
                + "|| coalesce(station_name, 'kitchen') from order_items where order_id = ? order by position",
                String.class, orderId))
                .containsExactly("San Miguel:SEPARATE_BOARD:Bar", "Milkshake:KITCHEN_BOARD:kitchen",
                        "Kinilaw:SEPARATE_BOARD:Bar", "Sinigang:KITCHEN_BOARD:kitchen");
        assertThat(ticketRows(orderId)).containsExactly(Map.entry("kitchen", "NEW"), Map.entry("Bar", "NEW"));
    }

    @Test
    void aLinePointingAtARemovedStationFallsBackToTheKitchenTicket() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        routeCategory(drinks, bar);
        // Soft-deleted behind the service's back, which is the state a delete leaves a category in only if the
        // reassignment failed; the resolution must still never name something the restaurant has taken away.
        jdbc.update("update kitchen_stations set deleted_at = now() where id = ?", bar);

        UUID orderId = placeAndRelease(new Line(beer, 1, null, List.of()));

        assertThat(jdbc.queryForList("select destination from order_items where order_id = ?", String.class,
                orderId)).containsExactly("KITCHEN_BOARD");
        assertThat(ticketRows(orderId)).containsExactly(Map.entry("kitchen", "NEW"));
    }

    // ------------------------------------------------------------------------ choosing which ticket

    @Test
    void aTransitionWithNoStationMovesTheOnlyTicketAndTheKitchenTicketWhenThereAreSeveral() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        routeCategory(drinks, bar);
        UUID single = placeAndRelease(new Line(sinigang, 1, null, List.of()));

        assertThat(advance(casaKitchen, single, version(single), null, "PREPARING").status())
                .as("every client written before tickets existed keeps working").isEqualTo(200);
        assertThat(ticketRows(single)).containsExactly(Map.entry("kitchen", "PREPARING"));

        UUID mixed = placeAndRelease(new Line(sinigang, 1, null, List.of()), new Line(beer, 1, null, List.of()));
        assertThat(advance(casaKitchen, mixed, version(mixed), null, "PREPARING").status()).isEqualTo(200);
        assertThat(ticketRows(mixed)).containsExactly(Map.entry("kitchen", "PREPARING"), Map.entry("Bar", "NEW"));
    }

    @Test
    void anOrderWorkedOnlyOnStationBoardsMustSayWhichBoardItMoved() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        UUID grill = station("Grill", "SEPARATE_BOARD");
        routeCategory(drinks, bar);
        routeCategory(mains, grill);
        UUID orderId = placeAndRelease(new Line(sinigang, 1, null, List.of()), new Line(beer, 1, null, List.of()));

        Response refused = advance(casaKitchen, orderId, version(orderId), null, "PREPARING");

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.<String>json("$.type")).isEqualTo("urn:quickdish:problem:ticket-required");
        assertThat(ticketRows(orderId)).containsExactly(Map.entry("Bar", "NEW"), Map.entry("Grill", "NEW"));
        assertThat(orderStatus(orderId)).isEqualTo("NEW");

        // Naming one of them works, and naming a station this order has no work at is a 404, as is another
        // restaurant's station id: neither discloses whether the station exists.
        assertThat(advance(casaKitchen, orderId, version(orderId), grill, "PREPARING").status()).isEqualTo(200);
        UUID unknown = station("Pastry", "SEPARATE_BOARD");
        Response missing = advance(casaKitchen, orderId, version(orderId), unknown, "PREPARING");
        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.<String>json("$.type")).isEqualTo("urn:quickdish:problem:ticket-not-found");
        assertThat(advance(casaKitchen, orderId, version(orderId), UUID.randomUUID(), "PREPARING").status())
                .isEqualTo(404);
        assertThat(ticketRows(orderId)).containsExactly(Map.entry("Bar", "NEW"), Map.entry("Grill", "PREPARING"));
    }

    @Test
    void aTicketCannotSkipAStepAndAStaleVersionMovesNothing() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        routeCategory(drinks, bar);
        UUID orderId = placeAndRelease(new Line(sinigang, 1, null, List.of()), new Line(beer, 1, null, List.of()));
        long seen = version(orderId);

        Response skipped = advance(casaKitchen, orderId, seen, bar, "COMPLETED");
        assertThat(skipped.status()).as("a NEW ticket is started before it is completed").isEqualTo(409);
        assertThat(ticketRows(orderId)).containsExactly(Map.entry("kitchen", "NEW"), Map.entry("Bar", "NEW"));

        assertThat(advance(casaKitchen, orderId, seen, bar, "PREPARING").status()).isEqualTo(200);
        Response stale = advance(casaKitchen, orderId, seen, null, "PREPARING");
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.<String>json("$.type")).isEqualTo("urn:quickdish:problem:order-changed");
        assertThat(ticketRows(orderId))
                .as("the refused tap left every ticket exactly as it was")
                .containsExactly(Map.entry("kitchen", "NEW"), Map.entry("Bar", "PREPARING"));
    }

    @Test
    void anotherRestaurantCanNeitherSeeNorMoveThisOrdersTickets() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        routeCategory(drinks, bar);
        UUID orderId = placeAndRelease(new Line(sinigang, 1, null, List.of()), new Line(beer, 1, null, List.of()));

        assertThat(http.get(BOARD, azulKitchen).<List<String>>json("$.orders[*].id")).isEmpty();
        Response foreign = advance(azulKitchen, orderId, version(orderId), bar, "PREPARING");
        assertThat(foreign.status()).isEqualTo(404);
        assertThat(ticketRows(orderId)).containsExactly(Map.entry("kitchen", "NEW"), Map.entry("Bar", "NEW"));
    }

    // ------------------------------------------------------------------- configuration never moves an order

    @Test
    void aStationEditedAfterCheckoutNeverMovesTheOrderThatIsAlreadyBeingCooked() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        routeCategory(drinks, bar);
        UUID orderId = placeAndRelease(new Line(beer, 1, null, List.of()));
        assertThat(ticketRows(orderId)).containsExactly(Map.entry("Bar", "NEW"));

        // Renamed and sent to the kitchen board instead, both of which apply to the next order only.
        assertThat(http.send("PUT", STATIONS + "/" + bar, casaAdmin,
                "{\"name\":\"Beverages\",\"displayPosition\":0,\"destination\":\"KITCHEN_BOARD\"}").status())
                .isEqualTo(200);

        Response board = http.get(BOARD, casaKitchen);
        assertThat(board.<List<String>>json("$.orders[0].items[*].stationName"))
                .as("a reprint shows the name the cook was given, not the one it has since been called")
                .containsExactly("Bar");
        assertThat(board.<List<String>>json("$.orders[0].items[*].destination")).containsExactly("SEPARATE_BOARD");
        assertThat(board.<List<String>>json("$.orders[0].tickets[*].stationName")).containsExactly("Bar");
        assertThat(advance(casaKitchen, orderId, version(orderId), bar, "PREPARING").status())
                .as("the open ticket is still worked on that board").isEqualTo(200);

        // And the next order follows the new configuration.
        UUID next = placeAndRelease(new Line(beer, 1, null, List.of()));
        assertThat(ticketRows(next)).containsExactly(Map.entry("kitchen", "NEW"));
    }

    // ------------------------------------------------------------------- cancelling the whole order

    @Test
    void cancellingAnOrderClosesEveryBoardsTicketAndLetsTheStationBeRemoved() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        routeCategory(drinks, bar);
        UUID orderId = placeAndRelease(new Line(sinigang, 1, null, List.of()), new Line(beer, 1, null, List.of()));
        assertThat(advance(casaKitchen, orderId, version(orderId), bar, "PREPARING").status()).isEqualTo(200);

        // While that board has work, the station stays: finishing a cook's order is not something a delete decides.
        Response refused = http.send("DELETE", STATIONS + "/" + bar, casaAdmin, null);
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.<String>json("$.type")).isEqualTo("urn:quickdish:problem:station-has-open-tickets");

        Response cancelled = http.post("/api/staff/v1/orders/" + orderId + "/cancel", casaAdmin,
                "{\"clientRequestId\":\"%s\",\"expectedVersion\":%d,\"reasonCode\":\"KITCHEN_ERROR\"}"
                        .formatted(UUID.randomUUID(), version(orderId)));

        assertThat(cancelled.status()).as(cancelled.body()).isEqualTo(200);
        assertThat(orderStatus(orderId)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForList("select status from order_destination_tickets where order_id = ?",
                String.class, orderId))
                .as("no board is left holding work on an order nobody is making").containsOnly("CANCELLED");
        assertThat(ticketRows(orderId)).as("and the board reads the same set the derivation does").isEmpty();
        assertThat(http.get(BOARD, casaKitchen).<List<String>>json("$.orders[*].id")).isEmpty();
        assertThat(http.send("DELETE", STATIONS + "/" + bar, casaAdmin, null).status()).isEqualTo(204);
    }

    // -------------------------------------------------------------------------------- the backfill

    @Test
    void theMigrationsBackfillOfInFlightOrdersChangesNothingWhenItRunsAgain() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        routeCategory(drinks, bar);
        UUID inFlight = placeAndRelease(new Line(sinigang, 1, null, List.of()), new Line(beer, 1, null, List.of()));
        assertThat(advance(casaKitchen, inFlight, version(inFlight), bar, "PREPARING").status()).isEqualTo(200);
        List<Map<String, Object>> ticketsBefore = ticketDump(inFlight);
        List<Map<String, Object>> linesBefore = lineDump(inFlight);

        // The same two statements V38 runs, inlined: a restored backup re-running the step must add no ticket and
        // relabel no line, because every in-flight order already has both.
        int opened = jdbc.update("""
                insert into order_destination_tickets (id, restaurant_id, order_id, station_id, station_name,
                        status, started_at)
                select gen_random_uuid(), o.restaurant_id, o.id, null, null,
                       case when o.status = 'NEW' then 'NEW' else 'PREPARING' end,
                       case when o.status = 'NEW' then null
                            else (select min(e.occurred_at) from order_status_events e
                                   where e.restaurant_id = o.restaurant_id and e.order_id = o.id
                                     and e.status = 'PREPARING')
                       end
                  from orders o
                 where o.status in ('NEW', 'ACCEPTED', 'PREPARING', 'READY')
                    on conflict (restaurant_id, order_id, station_id) do nothing
                """);
        jdbc.execute("alter table order_items disable trigger order_items_immutable");
        int relabelled = jdbc.update("""
                update order_items oi
                   set station_id = s.id, station_name = s.name
                  from orders o, products p, categories c, kitchen_stations s
                 where oi.restaurant_id = o.restaurant_id and oi.order_id = o.id
                   and o.status in ('NEW', 'ACCEPTED', 'PREPARING', 'READY')
                   and p.restaurant_id = oi.restaurant_id and p.id = oi.product_id
                   and c.restaurant_id = p.restaurant_id and c.id = p.category_id
                   and s.restaurant_id = c.restaurant_id and s.id = c.station_id and s.deleted_at is null
                   and oi.station_id is null
                """);
        jdbc.execute("alter table order_items enable trigger order_items_immutable");

        assertThat(opened).as("the unique index makes the insert a no-op").isZero();
        assertThat(relabelled).as("only a line with no station at all is labelled").isZero();
        assertThat(ticketDump(inFlight)).isEqualTo(ticketsBefore);
        assertThat(lineDump(inFlight)).isEqualTo(linesBefore);
    }

    @Test
    void theImmutabilityOfASoldLineSurvivesTheMigrationThatRelabelledIt() {
        UUID orderId = placeAndRelease(new Line(sinigang, 1, null, List.of()));

        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> jdbc.update(
                "update order_items set quantity = 9 where order_id = ?", orderId)))
                .as("the trigger the backfill switched off is on again")
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(jdbc.queryForObject("select quantity from order_items where order_id = ?", Integer.class,
                orderId)).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------- helpers

    /** Places one order through the real checkout and releases it the way a verified payment does. */
    private UUID placeAndRelease(Line... lines) {
        PendingCheckout pending = checkout.start(new StartCheckoutCommand(casaTable,
                UUID.nameUUIDFromBytes(("routing-" + ++requests).getBytes(StandardCharsets.UTF_8)),
                new CheckoutItems(List.of(lines))));
        OrderPaymentRelease.Released released = transaction.execute(status -> release.release(
                new TenantId(casaId), pending.orderId(), pending.orderNumber(), pending.amountDueCentavos()));
        assertThat(released).isNotNull();
        assertThat(released.result()).isEqualTo(OrderPaymentRelease.Result.RELEASED);
        return pending.orderId();
    }

    private Response advance(String token, UUID orderId, long expectedVersion, UUID stationId, String target) {
        String body = stationId == null
                ? "{\"expectedVersion\":%d,\"targetStatus\":\"%s\"}".formatted(expectedVersion, target)
                : "{\"expectedVersion\":%d,\"stationId\":\"%s\",\"targetStatus\":\"%s\"}"
                        .formatted(expectedVersion, stationId, target);
        return http.post(BOARD + "/" + orderId + "/transitions", token, body);
    }

    /** Every live ticket of the order as (board name, status), kitchen ticket first, as the board reads them. */
    private List<Map.Entry<String, String>> ticketRows(UUID orderId) {
        return jdbc.query("select coalesce(station_name, 'kitchen') as board, status "
                + "from order_destination_tickets where order_id = ? and status <> 'CANCELLED' "
                + "order by station_name nulls first, station_id",
                (rs, row) -> Map.entry(rs.getString("board"), rs.getString("status")), orderId);
    }

    private List<Map<String, Object>> ticketDump(UUID orderId) {
        return jdbc.queryForList("select station_id, station_name, status, started_at, completed_at "
                + "from order_destination_tickets where order_id = ? order by station_name nulls first", orderId);
    }

    private List<Map<String, Object>> lineDump(UUID orderId) {
        return jdbc.queryForList("select position, product_name, quantity, destination, station_id, station_name "
                + "from order_items where order_id = ? order by position", orderId);
    }

    private String orderStatus(UUID orderId) {
        return jdbc.queryForObject("select status from orders where id = ?", String.class, orderId);
    }

    private long version(UUID orderId) {
        return jdbc.queryForObject("select version from orders where id = ?", Long.class, orderId);
    }

    private List<String> timeline(UUID orderId) {
        return jdbc.queryForList("select status from order_status_events where order_id = ? order by sequence",
                String.class, orderId);
    }

    /** A station of Casa Verde, created through the API so its destination goes through the real validation. */
    private UUID station(String name, String destination) {
        Response created = http.post(STATIONS, casaAdmin,
                "{\"name\":\"%s\",\"displayPosition\":0,\"destination\":\"%s\"}".formatted(name, destination));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        return UUID.fromString(created.json("$.id"));
    }

    private void routeCategory(UUID categoryId, UUID stationId) {
        jdbc.update("update categories set station_id = ? where id = ?", stationId, categoryId);
    }

    private void overrideProduct(UUID productId, UUID stationId) {
        jdbc.update("update products set station_override = true, station_id = ? where id = ?", stationId,
                productId);
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    private TableResolution table(UUID restaurantId, String restaurantName, String slug, String label) {
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, ?, sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", tableId, restaurantId, label);
        UUID chairId = UUID.randomUUID();
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, "
                + "ordering_enabled, scene_token_hash, scene_token_key_version, scene_token_nonce, "
                + "scene_token_ciphertext, scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, "
                + "sha256(gen_random_uuid()::text::bytea), 1, decode('000000000000000000000000', 'hex'), "
                + "'\\x01'::bytea, now())", chairId, restaurantId, tableId);
        return new TableResolution(new TenantId(restaurantId), tableId, label, chairId, "Chair 01", true,
                restaurantName, slug);
    }

    private UUID category(UUID restaurantId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, true)", id, restaurantId, name);
        return id;
    }

    private UUID product(UUID restaurantId, UUID categoryId, String name, long price) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                + "display_position, available) values (?, ?, ?, ?, ?, 0, true)", id, restaurantId, categoryId,
                name, price);
        return id;
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }
}
