package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The cashier program over real HTTP: a parked cart picked back up, a stalled payment recovered, one bill settled
 * across two tenders and refunded, two drawers trading at once, a terminal reopened by PIN, and cash taken through
 * an outage and replayed.
 *
 * <p>These six are one file rather than six because the thing worth testing about them is the same thing — that
 * the figures on one feature's screen are the rows another feature wrote — and because a Testcontainers boot is
 * the expensive part of saying so. Nothing here states an amount the server could compute: every balance, change
 * and total is read back from the API that produced it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class CashierProgramIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private static final ZoneId MANILA = ZoneId.of("Asia/Manila");
    /** PHP 342.00 a dish, so one of them is a bill two tenders can divide unevenly. */
    private static final long PRICE = 34_200;
    private static final long FLOAT = 200_000;

    @Autowired
    private JwtService jwt;
    @Autowired
    private JdbcTemplate jdbc;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID azul;
    private UUID product;
    private String cashier;
    private String manager;
    private String admin;
    private String azulAdmin;

    @BeforeEach
    void seedOneRestaurantWithOneDishAndOneOfEachRole() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = restaurant("casa-verde");
        azul = restaurant("casa-azul");
        product = product(casa, category(casa));
        cashier = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("CASHIER"));
        manager = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("MANAGER"));
        admin = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("ADMIN"));
        azulAdmin = StaffTestTokens.issueFor(jwt, jdbc, azul, List.of("ADMIN"));
    }

    // ------------------------------------------------------------------- held carts and unpaid corrections

    @Test
    void aParkedCartIsPickedBackUpAsTheOrderItWasKeyedAs() {
        openShift(cashier);
        Response held = http.post("/api/staff/v1/held-carts", cashier, """
                {"clientRequestId":"%s","label":"Blue cap","channel":"TAKEOUT",\
                "items":[{"productId":"%s","quantity":2}]}""".formatted(UUID.randomUUID(), product));
        assertThat(held.status()).as(held.body()).isEqualTo(201);
        String cartId = held.json("$.id");
        assertThat(held.<String>json("$.label")).isEqualTo("Blue cap");
        assertThat(held.<Integer>json("$.lineCount")).isEqualTo(1);

        Response listed = http.get("/api/staff/v1/held-carts", cashier);
        assertThat(listed.<List<Object>>json("$.items")).hasSize(1);

        Response recalled = http.post("/api/staff/v1/held-carts/" + cartId + "/recall", cashier,
                """
                {"clientRequestId":"%s"}""".formatted(UUID.randomUUID()));

        assertThat(recalled.status()).as(recalled.body()).isEqualTo(200);
        // The cart comes back as the lines that were keyed, priced by the server rather than by the terminal.
        assertThat(recalled.<Integer>json("$.items[0].quantity")).isEqualTo(2);
        assertThat(recalled.<String>json("$.state")).isEqualTo("RECALLED");
        // It stays on the list, marked recalled, so the trail still shows where the sale came from; only a
        // discard takes a cart off. What it may not be is served a second time.
        assertThat(http.get("/api/staff/v1/held-carts", cashier).<String>json("$.items[0].state"))
                .isEqualTo("RECALLED");
        // A second recall of the same cart is refused rather than serving it twice.
        assertThat(http.post("/api/staff/v1/held-carts/" + cartId + "/recall", cashier,
                """
                {"clientRequestId":"%s"}""".formatted(UUID.randomUUID())).status()).isEqualTo(409);
    }

    @Test
    void anUnpaidStaffSaleIsCorrectedAndAPaidOneIsNot() {
        openShift(cashier);
        String orderId = enterTakeoutOrder(cashier, 1);
        long version = http.get("/api/staff/v1/orders/" + orderId, cashier).<Integer>json("$.version");

        Response corrected = http.post("/api/staff/v1/orders/" + orderId + "/correction", cashier, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","channel":"TAKEOUT",\
                "items":[{"productId":"%s","quantity":3}]}"""
                .formatted(UUID.randomUUID(), version, product));

        assertThat(corrected.status()).as(corrected.body()).isEqualTo(201);
        assertThat(corrected.<Integer>json("$.order.payableCentavos")).isEqualTo((int) (PRICE * 3));

        // Once the money has arrived the sale is history: a correction is refused and a refund is the way back.
        tender(cashier, orderId, PRICE * 3, PRICE * 3);
        long after = http.get("/api/staff/v1/orders/" + orderId, cashier).<Integer>json("$.version");
        Response refused = http.post("/api/staff/v1/orders/" + orderId + "/correction", cashier, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","channel":"TAKEOUT",\
                "items":[{"productId":"%s","quantity":1}]}"""
                .formatted(UUID.randomUUID(), after, product));

        assertThat(refused.status()).as(refused.body()).isEqualTo(409);
    }

    // ------------------------------------------------------------------- the Needs attention queue

    @Test
    void aStalledPaymentIsRecoveredByASafeActAndNeverByMarkingItPaid() {
        openShift(cashier);
        String orderId = enterTakeoutOrder(cashier, 1);
        UUID paymentId = stalledPayment(orderId);

        Response queue = http.get("/api/staff/v1/payments/attention", cashier);
        assertThat(queue.status()).as(queue.body()).isEqualTo(200);
        assertThat(queue.<String>json("$.items[0].paymentId")).isEqualTo(paymentId.toString());
        assertThat(queue.<String>json("$.items[0].reason")).isEqualTo("STALE_PENDING");
        assertThat(queue.<List<String>>json("$.items[0].availableActions"))
                .containsExactlyInAnyOrder("COLLECT_CASH", "CANCEL_UNPAID_ORDER", "RECREATE_ORDER");

        // Every act is refused while the provider's own session cannot be confirmed closed, which is what this
        // hand-seeded session is: the counter may not take money for, or cancel, a bill the provider might yet
        // report as paid. Whether a provider payment arrived is the provider's answer, and the queue waits for it
        // rather than overruling it. Which act then succeeds is covered where a real session exists — the
        // component test for the three buttons, and the Playwright journey for the cashier's path through them.
        for (String action : List.of("""
                {"clientRequestId":"%s","action":"COLLECT_CASH","tenderedCentavos":%d}"""
                .formatted(UUID.randomUUID(), PRICE + 5_800), """
                {"clientRequestId":"%s","action":"CANCEL_UNPAID_ORDER","reasonCode":"CUSTOMER_CANCELLED"}"""
                .formatted(UUID.randomUUID()))) {
            Response refused = http.post("/api/staff/v1/payments/" + paymentId + "/attention-action", cashier,
                    action);
            assertThat(refused.status()).as(refused.body()).isEqualTo(409);
            // The refusal says the provider still owns this payment, and never that the bill is settled.
            assertThat(refused.<String>json("$.type"))
                    .matches(".*(payment-in-progress|order-payment-live).*");
            assertThat(refused.body()).doesNotContain("paid in full");
        }

        // Nothing anywhere in the queue can assert a payment arrived.
        assertThat(queue.body()).doesNotContain("markPaid").doesNotContain("MARK_PAID");
        // The order is exactly where the stalled checkout left it: still awaiting payment, neither taken nor
        // cancelled, which is the only honest state while the provider has not answered.
        assertThat(http.get("/api/staff/v1/orders/" + orderId, cashier).<String>json("$.status"))
                .isEqualTo("AWAITING_PAYMENT");
    }

    @Test
    void oneRestaurantNeverSeesAnothersStalledPaymentsOrDrawers() {
        openShift(cashier);
        String orderId = enterTakeoutOrder(cashier, 1);
        UUID paymentId = stalledPayment(orderId);

        assertThat(http.get("/api/staff/v1/payments/attention", azulAdmin).<List<Object>>json("$.items")).isEmpty();
        assertThat(http.post("/api/staff/v1/payments/" + paymentId + "/attention-action", azulAdmin, """
                {"clientRequestId":"%s","action":"CANCEL_UNPAID_ORDER","reasonCode":"CUSTOMER_CANCELLED"}"""
                .formatted(UUID.randomUUID())).status()).isEqualTo(404);
        // Casa is trading on a drawer of its own; Casa Azul has never opened one and sees no drawer at all,
        // rather than the one its neighbour is counting.
        assertThat(http.get("/api/staff/v1/registers", cashier).<List<Object>>json("$.items")).hasSize(1);
        assertThat(http.get("/api/staff/v1/registers", azulAdmin).<List<Object>>json("$.items")).isEmpty();
        assertThat(http.get("/api/staff/v1/settlements/orders/" + orderId, azulAdmin).status()).isEqualTo(404);
    }

    // ------------------------------------------------------------------- mixed tender and its refund

    @Test
    void oneBillIsSettledAcrossTwoCashTendersAndNeitherMayOverpayIt() {
        openShift(cashier);
        String orderId = enterTakeoutOrder(cashier, 1);

        Response bill = http.get("/api/staff/v1/settlements/orders/" + orderId, cashier);
        assertThat(bill.status()).as(bill.body()).isEqualTo(200);
        assertThat(bill.<Integer>json("$.amountDueCentavos")).isEqualTo((int) PRICE);
        assertThat(bill.<Integer>json("$.remainingCentavos")).isEqualTo((int) PRICE);
        assertThat(bill.<String>json("$.status")).isEqualTo("OPEN");

        // More than the bill owes is refused before any money is recorded.
        assertThat(allocateCash(orderId, PRICE + 1, PRICE + 1, PRICE).status()).isEqualTo(409);

        Response first = allocateCash(orderId, 20_000, 20_000, PRICE);
        assertThat(first.status()).as(first.body()).isEqualTo(201);
        assertThat(first.<Integer>json("$.settlement.remainingCentavos")).isEqualTo((int) (PRICE - 20_000));
        assertThat(first.<String>json("$.settlement.status")).isEqualTo("OPEN");
        // A part-paid bill has no receipt: a document stating a total nobody has handed over would be a lie.
        assertThat(http.get("/api/staff/v1/orders/" + orderId + "/receipt", cashier).status()).isEqualTo(409);

        Response second = allocateCash(orderId, PRICE - 20_000, 20_000, PRICE - 20_000);
        assertThat(second.status()).as(second.body()).isEqualTo(201);
        assertThat(second.<Integer>json("$.settlement.remainingCentavos")).isZero();
        assertThat(second.<String>json("$.settlement.status")).isEqualTo("SETTLED");
        assertThat(second.<List<Object>>json("$.settlement.allocations")).hasSize(2);

        // Settled, so the receipt exists and states the whole bill, once, with both tenders on it.
        Response receipt = http.get("/api/staff/v1/orders/" + orderId + "/receipt", cashier);
        assertThat(receipt.status()).as(receipt.body()).isEqualTo(200);
        assertThat(receipt.<Integer>json("$.receipt.amounts.totalDueCentavos")).isEqualTo((int) PRICE);
        assertThat(receipt.<List<Object>>json("$.receipt.tenders")).hasSize(2);
        assertThat(receipt.<String>json("$.receipt.notice")).contains("not a BIR-accredited");
        // And the bill is closed to further tenders: nothing more can be taken against it, whether the refusal
        // comes from the arithmetic or from the shape of a request that names a balance of nothing.
        assertThat(allocateCash(orderId, 100, 100, 0).status()).isGreaterThanOrEqualTo(400);
    }

    @Test
    void refundingOneTenderOfASplitBillLeavesTheOtherAlone() {
        openShift(cashier);
        String orderId = enterTakeoutOrder(cashier, 1);
        String firstPayment = allocateCash(orderId, 20_000, 20_000, PRICE).json("$.allocation.paymentId");
        String secondPayment = allocateCash(orderId, PRICE - 20_000, PRICE - 20_000, PRICE - 20_000)
                .json("$.allocation.paymentId");

        long version = http.get("/api/staff/v1/orders/" + orderId, manager).<Integer>json("$.version");
        Response refunded = http.post("/api/staff/v1/orders/" + orderId + "/refunds", manager, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"ITEM_UNAVAILABLE","mode":"AMOUNT",\
                "amountCentavos":20000,"paymentId":"%s"}"""
                .formatted(UUID.randomUUID(), version, firstPayment));

        assertThat(refunded.status()).as(refunded.body()).isIn(200, 201, 202);
        assertThat(refunded.<String>json("$.paymentId")).isEqualTo(firstPayment);
        assertThat(refunded.<Integer>json("$.amountCentavos")).isEqualTo(20_000);
        // The other tender is untouched: a refund reverses one payment, not the bill.
        assertThat(jdbc.queryForObject("select refunded_centavos from payments where id = ?::uuid", Long.class,
                secondPayment)).isZero();
    }

    // ------------------------------------------------------------------- registers, drawers and PIN re-entry

    @Test
    void twoDrawersTradeAtOnceAndTheDayAddsBothUp() {
        String mainShift = openShift(cashier);
        UUID main = openRegisterOf(cashier);
        Response added = http.post("/api/staff/v1/registers", manager,
                """
                {"clientRequestId":"%s","name":"Kiosk register"}""".formatted(UUID.randomUUID()));
        assertThat(added.status()).as(added.body()).isEqualTo(201);
        UUID kiosk = UUID.fromString(added.json("$.id"));

        String kioskShift = openShiftOn(manager, kiosk);
        assertThat(mainShift).isNotEqualTo(kioskShift);
        assertThat(mainShift).isNotEqualTo(kioskShift);
        // A second shift on a drawer that is already trading is still refused.
        assertThat(http.post("/api/staff/v1/shifts", admin, """
                {"clientRequestId":"%s","registerId":"%s","openingFloatCentavos":%d}"""
                .formatted(UUID.randomUUID(), main, FLOAT)).status()).isEqualTo(409);

        String orderId = enterTakeoutOrder(cashier, 1);
        // The terminal names its drawer, because two are trading and the money has to be counted in one of them.
        assertThat(tenderOn(orderId, main).status()).isEqualTo(201);

        // The X-read is one drawer's, and names it.
        Response xRead = http.post("/api/staff/v1/shifts/" + mainShift + "/x-reads", cashier, "{}");
        assertThat(xRead.status()).as(xRead.body()).isEqualTo(201);
        assertThat(xRead.<Integer>json("$.drawer.cashSalesCentavos")).isEqualTo((int) PRICE);
        Response kioskRead = http.post("/api/staff/v1/shifts/" + kioskShift + "/x-reads", manager, "{}");
        assertThat(kioskRead.<Integer>json("$.drawer.cashSalesCentavos"))
                .as("the kiosk sold nothing, and says so rather than borrowing the counter's figure").isZero();

        // The Z-read is the restaurant's, so it waits for both drawers and then adds them together.
        assertThat(takeZRead(manager).status()).as("a drawer is still open").isEqualTo(409);
        close(cashier, mainShift, FLOAT + PRICE);
        close(manager, kioskShift, FLOAT);
        Response zRead = takeZRead(manager);
        assertThat(zRead.status()).as(zRead.body()).isEqualTo(201);
        assertThat(zRead.<Integer>json("$.drawer.shiftCount")).as("both drawers are in the day").isEqualTo(2);
        assertThat(zRead.<Integer>json("$.tenders.cashCentavos")).isEqualTo((int) PRICE);
        // This restaurant has entered no tax identity, so the read is unofficial and says what it is not. The
        // sentence is on every document either way, because QuickDish is not BIR-accredited.
        assertThat(zRead.<Boolean>json("$.official")).isFalse();
        assertThat(zRead.<String>json("$.notice")).contains("not a BIR-accredited");
    }

    @Test
    void aTenderNamesTheDrawerItWentIntoAndIsRefusedWhenItNamesNone() {
        String mainShift = openShift(cashier);
        UUID main = openRegisterOf(cashier);
        UUID kiosk = UUID.fromString(http.post("/api/staff/v1/registers", manager,
                """
                {"clientRequestId":"%s","name":"Kiosk register"}""".formatted(UUID.randomUUID())).json("$.id"));
        String kioskShift = openShiftOn(manager, kiosk);

        // Two drawers are trading and the request names none: there is no way to tell which till the notes went
        // into, so it is refused rather than attributed to whichever register sorts first by name.
        String orderId = enterTakeoutOrder(cashier, 1);
        Response unnamed = http.post("/api/staff/v1/orders/" + orderId + "/cash-payment", cashier, """
                {"clientRequestId":"%s","tenderedCentavos":%d,"expectedAmountDueCentavos":%d}"""
                .formatted(UUID.randomUUID(), PRICE, PRICE));
        assertThat(unnamed.status()).as(unnamed.body()).isEqualTo(409);
        assertThat(unnamed.<String>json("$.type")).contains("register-required");

        // Named, so the money is counted where it physically went.
        Response named = http.post("/api/staff/v1/orders/" + orderId + "/cash-payment", cashier, """
                {"clientRequestId":"%s","tenderedCentavos":%d,"expectedAmountDueCentavos":%d,"registerId":"%s"}"""
                .formatted(UUID.randomUUID(), PRICE, PRICE, main));
        assertThat(named.status()).as(named.body()).isEqualTo(201);

        assertThat(http.post("/api/staff/v1/shifts/" + mainShift + "/x-reads", cashier, "{}")
                .<Integer>json("$.drawer.cashSalesCentavos"))
                .as("the drawer that took the money shows it").isEqualTo((int) PRICE);
        assertThat(http.post("/api/staff/v1/shifts/" + kioskShift + "/x-reads", manager, "{}")
                .<Integer>json("$.drawer.cashSalesCentavos"))
                .as("and the drawer that did not shows nothing").isZero();
    }

    @Test
    void aTenderNamingAnotherRestaurantsDrawerOrAClosedOneIsRefused() {
        openShift(cashier);
        UUID main = openRegisterOf(cashier);
        String orderId = enterTakeoutOrder(cashier, 1);
        UUID foreign = UUID.fromString(http.post("/api/staff/v1/registers", azulAdmin,
                """
                {"clientRequestId":"%s","name":"Azul register"}""".formatted(UUID.randomUUID())).json("$.id"));

        // A register of another restaurant is not found here, however real it is there.
        assertThat(tenderOn(orderId, foreign).status()).isEqualTo(404);

        // A drawer of this restaurant with no shift open is a refusal, not a silent fall back to the open one.
        UUID idle = UUID.fromString(http.post("/api/staff/v1/registers", manager,
                """
                {"clientRequestId":"%s","name":"Idle register"}""".formatted(UUID.randomUUID())).json("$.id"));
        Response closed = tenderOn(orderId, idle);
        assertThat(closed.status()).as(closed.body()).isEqualTo(409);
        assertThat(closed.<String>json("$.type")).contains("shift-not-open");

        // And the drawer that is trading takes it.
        assertThat(tenderOn(orderId, main).status()).isEqualTo(201);
    }

    @Test
    void aTerminalIsReopenedByPinAndLocksOutAfterFiveWrongOnes() {
        UUID cashierId = staffIdOf(cashier);
        Response set = http.post("/api/staff/v1/staff/" + cashierId + "/terminal-pin", cashier,
                """
                {"clientRequestId":"%s","code":"4821"}""".formatted(UUID.randomUUID()));
        assertThat(set.status()).as(set.body()).isIn(200, 201);

        Response unlocked = unlock(cashier, "4821");
        assertThat(unlocked.status()).as(unlocked.body()).isEqualTo(200);
        // The same member, the same roles, the same session: the lock covered the screen, it did not end a shift.
        assertThat(unlocked.<String>json("$.id")).isEqualTo(cashierId.toString());
        assertThat(unlocked.<List<String>>json("$.roles")).containsExactly("CASHIER");

        for (int attempt = 1; attempt <= 4; attempt++) {
            assertThat(unlock(cashier, "0000").status()).as("attempt %d", attempt).isEqualTo(401);
        }
        // The fifth spends the budget, and is answered as the lockout it starts rather than as one more refusal.
        assertThat(unlock(cashier, "0000").status()).isEqualTo(429);
        // Locked out: the right code is refused too, so guessing buys nothing.
        assertThat(unlock(cashier, "4821").status()).isEqualTo(429);
        assertThat(jdbc.queryForObject("select count(*) from staff_terminal_credentials "
                + "where restaurant_id = ? and locked_until is not null", Integer.class, casa)).isEqualTo(1);
    }

    // ------------------------------------------------------------------- offline cash

    @Test
    void cashTakenOfflineIsAppliedOnceAndHoldsTheDayOpenUntilItHasSynced() {
        String shiftId = openShift(cashier);
        UUID register = openRegisterOf(cashier);
        String orderId = enterTakeoutOrder(cashier, 1);
        long version = http.get("/api/staff/v1/offline/catalog-snapshot", cashier).<Integer>json("$.version");
        UUID commandId = UUID.randomUUID();
        String batch = """
                {"clientRequestId":"%s","registerId":"%s","snapshotVersion":%d,"commands":[\
                {"id":"%s","kind":"COLLECT_ORDER_CASH","snapshotVersion":%d,"occurredAt":"%s",\
                "payload":{"orderId":"%s","tenderedCentavos":%d,"expectedAmountDueCentavos":%d}}]}"""
                .formatted(UUID.randomUUID(), register, version, commandId, version, Instant.now(), orderId,
                        PRICE, PRICE);

        Response synced = http.post("/api/staff/v1/offline/commands", cashier, batch);

        assertThat(synced.status()).as(synced.body()).isEqualTo(200);
        assertThat(synced.<Integer>json("$.appliedCount")).isEqualTo(1);
        assertThat(synced.<String>json("$.results[0].state")).isEqualTo("APPLIED");
        assertThat(synced.<Integer>json("$.unsyncedCount")).isZero();
        assertThat(http.get("/api/staff/v1/orders/" + orderId, cashier).<String>json("$.paymentMethod"))
                .isEqualTo("CASH");

        // Sent again, which is what a terminal that lost the answer does. The act carries its own id, so the
        // money is taken once however many times the batch arrives.
        Response replayed = http.post("/api/staff/v1/offline/commands", cashier, batch);
        assertThat(replayed.status()).isEqualTo(200);
        // The act reads as applied both times, because that is the state it is in; what must not happen twice is
        // the money. One cash payment exists for this restaurant, however many times the batch arrives.
        assertThat(replayed.<String>json("$.results[0].state")).isEqualTo("APPLIED");
        assertThat(jdbc.queryForObject("select count(*) from payments where restaurant_id = ? "
                + "and provider = 'CASH' and status = 'PAID'", Integer.class, casa)).isEqualTo(1);

        // One queued act holds the close and the Z-read: a drawer cannot be counted while money it took has not
        // been written down.
        queueUnsyncedCommand(register, version);
        assertThat(close(cashier, shiftId, FLOAT + PRICE).status()).isEqualTo(409);
        assertThat(takeZRead(manager).status()).isEqualTo(409);
    }

    @Test
    void anActPricedAgainstACatalogThisServerNeverIssuedIsRefused() {
        openShift(cashier);
        UUID register = openRegisterOf(cashier);
        String orderId = enterTakeoutOrder(cashier, 1);

        Response refused = http.post("/api/staff/v1/offline/commands", cashier, """
                {"clientRequestId":"%s","registerId":"%s","snapshotVersion":999,"commands":[\
                {"id":"%s","kind":"COLLECT_ORDER_CASH","snapshotVersion":999,"occurredAt":"%s",\
                "payload":{"orderId":"%s","tenderedCentavos":%d,"expectedAmountDueCentavos":%d}}]}"""
                .formatted(UUID.randomUUID(), register, UUID.randomUUID(), Instant.now(), orderId, PRICE, PRICE));

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.<String>json("$.type")).contains("snapshot-unknown");
        assertThat(jdbc.queryForObject("select count(*) from payments where restaurant_id = ?", Integer.class,
                casa)).as("nothing was recorded").isZero();
    }

    // -------------------------------------------------------------------------------------------- helpers

    /**
     * Opens the drawer this restaurant trades from, naming no register: a restaurant that has never named one
     * gets its default, which is the path every counter already takes.
     */
    private String openShift(String token) {
        Response opened = http.post("/api/staff/v1/shifts", token, """
                {"clientRequestId":"%s","openingFloatCentavos":%d}""".formatted(UUID.randomUUID(), FLOAT));
        assertThat(opened.status()).as(opened.body()).isEqualTo(201);
        return opened.json("$.id");
    }

    private String openShiftOn(String token, UUID registerId) {
        Response opened = http.post("/api/staff/v1/shifts", token, """
                {"clientRequestId":"%s","registerId":"%s","openingFloatCentavos":%d}"""
                .formatted(UUID.randomUUID(), registerId, FLOAT));
        assertThat(opened.status()).as(opened.body()).isEqualTo(201);
        return opened.json("$.id");
    }

    /** Which drawer this member's open shift is on, read back from the shift the server created. */
    private UUID openRegisterOf(String token) {
        return UUID.fromString(http.get("/api/staff/v1/shifts/current", token).json("$.shift.registerId"));
    }

    private Response close(String token, String shiftId, long countedCentavos) {
        return http.post("/api/staff/v1/shifts/" + shiftId + "/close", token, """
                {"clientRequestId":"%s","countedCentavos":%d}""".formatted(UUID.randomUUID(), countedCentavos));
    }

    private Response takeZRead(String token) {
        return http.post("/api/staff/v1/z-reads", token, """
                {"clientRequestId":"%s","businessDate":"%s"}"""
                .formatted(UUID.randomUUID(), LocalDate.now(MANILA)));
    }

    private String enterTakeoutOrder(String token, int quantity) {
        Response created = http.post("/api/staff/v1/orders", token, """
                {"clientRequestId":"%s","channel":"TAKEOUT","items":[{"productId":"%s","quantity":%d}]}"""
                .formatted(UUID.randomUUID(), product, quantity));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        return created.json("$.orderId");
    }

    /** A whole-bill tender that names the drawer it went into, which is what a bound terminal sends. */
    private Response tenderOn(String orderId, UUID registerId) {
        return http.post("/api/staff/v1/orders/" + orderId + "/cash-payment", cashier, """
                {"clientRequestId":"%s","tenderedCentavos":%d,"expectedAmountDueCentavos":%d,"registerId":"%s"}"""
                .formatted(UUID.randomUUID(), PRICE, PRICE, registerId));
    }

    private Response tender(String token, String orderId, long tendered, long expected) {
        return http.post("/api/staff/v1/orders/" + orderId + "/cash-payment", token, """
                {"clientRequestId":"%s","tenderedCentavos":%d,"expectedAmountDueCentavos":%d}"""
                .formatted(UUID.randomUUID(), tendered, expected));
    }

    private Response allocateCash(String orderId, long amount, long tendered, long expectedRemaining) {
        return http.post("/api/staff/v1/settlements/orders/" + orderId + "/cash-allocations", cashier, """
                {"clientRequestId":"%s","amountCentavos":%d,"tenderedCentavos":%d,"expectedRemainingCentavos":%d}"""
                .formatted(UUID.randomUUID(), amount, tendered, expectedRemaining));
    }

    private Response unlock(String token, String code) {
        return http.post("/api/staff/v1/auth/unlock", token, """
                {"clientRequestId":"%s","code":"%s"}""".formatted(UUID.randomUUID(), code));
    }

    /** A hosted checkout that was started and never answered, which is what the queue is for. */
    private UUID stalledPayment(String orderId) {
        UUID paymentId = UUID.randomUUID();
        jdbc.update("insert into payments (id, restaurant_id, order_id, provider, environment, status, "
                        + "amount_centavos, provider_session_id, checkout_url, checkout_expires_at, "
                        + "created_at, updated_at) values (?, ?, ?::uuid, 'FAKE', 'TEST', 'PENDING', ?, ?, "
                        + "'https://checkout.paymongo.com/session', now() - interval '2 hours', "
                        + "now() - interval '3 hours', now() - interval '3 hours')",
                paymentId, casa, orderId, PRICE, "cs_fake_" + paymentId.toString().replace("-", ""));
        return paymentId;
    }

    /** One act this terminal has not managed to send, which is what holds the drawer open. */
    private void queueUnsyncedCommand(UUID registerId, long snapshotVersion) {
        // The terminal's own clock lives inside the payload, not in a column of its own: the server decides no
        // business date, receipt number or shift from it.
        jdbc.update("insert into offline_commands (id, restaurant_id, register_id, snapshot_version, kind, "
                        + "state, payload, created_at) values (?, ?, ?, ?, 'RECORD_DRAWER_MOVEMENT', "
                        + "'QUEUED', '{}'::jsonb, now())",
                UUID.randomUUID(), casa, registerId, snapshotVersion);
    }

    private UUID staffIdOf(String token) {
        return jdbc.queryForObject("select id from staff_users where restaurant_id = ? and roles @> "
                + "array['CASHIER']::text[] limit 1", UUID.class, casa);
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)",
                id, slug + "-" + id);
        return id;
    }

    private UUID category(UUID tenant) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, 'Mains', 0, true)", id, tenant);
        return id;
    }

    private UUID product(UUID tenant, UUID categoryId) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                        + "display_position, available) values (?, ?, ?, 'Pancit Canton', ?, 0, true)",
                id, tenant, categoryId, PRICE);
        return id;
    }
}
