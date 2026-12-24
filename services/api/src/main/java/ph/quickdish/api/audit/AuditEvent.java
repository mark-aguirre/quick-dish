package ph.quickdish.api.audit;

import java.util.Optional;
import java.util.Set;

/**
 * The catalog of sensitive acts, as stable names. The list is the whole catalog, including the names the cash,
 * shift and privacy phases will emit, so those phases add cases to a switch rather than altering a check
 * constraint; {@code AuditEventCatalogTest} asserts this enum and the constraint in
 * {@code V34__staff_roles_and_audit.sql} name the same set. A name is never reused for a different act and never
 * renamed, because a trail whose names drift cannot be read a year later.
 *
 * <p>Each event fixes its category, the kind of thing it is performed on, and the keys its {@code details}
 * document may carry. The key list is what stops a free-form JSON column from becoming a place to copy an order,
 * a menu or a person into: a key outside it is refused by {@link AuditDetails} as the programming error it is.
 * An event whose endpoint arrives in a later phase declares no keys yet; that phase adds them.
 */
public enum AuditEvent {

    // ------------------------------------------------------------------------------------------------- MENU
    MENU_CATEGORY_CREATED(AuditCategory.MENU, AuditSubject.CATEGORY),
    MENU_CATEGORY_UPDATED(AuditCategory.MENU, AuditSubject.CATEGORY, "changedFields"),
    MENU_CATEGORY_DELETED(AuditCategory.MENU, AuditSubject.CATEGORY),
    MENU_CATEGORY_REORDERED(AuditCategory.MENU, AuditSubject.RESTAURANT, "categoryCount"),
    MENU_ITEM_CREATED(AuditCategory.MENU, AuditSubject.PRODUCT, "priceCentavos"),
    MENU_ITEM_UPDATED(AuditCategory.MENU, AuditSubject.PRODUCT, "changedFields"),
    MENU_ITEM_DELETED(AuditCategory.MENU, AuditSubject.PRODUCT),
    /**
     * Emitted beside {@link #MENU_ITEM_UPDATED}, and only when the price actually differs: a price edited to the
     * value it already had is not a price change, and an auditor reading the trail should not have to compare two
     * numbers to find that out.
     */
    MENU_PRICE_CHANGED(AuditCategory.MENU, AuditSubject.PRODUCT, "previousCentavos", "newCentavos"),
    MENU_AVAILABILITY_CHANGED(AuditCategory.MENU, AuditSubject.PRODUCT, "previousAvailability",
            "newAvailability"),
    MENU_STOCK_RESTOCKED(AuditCategory.MENU, AuditSubject.PRODUCT, "stockQuantity"),
    MENU_IMAGE_UPLOADED(AuditCategory.MENU, AuditSubject.PRODUCT_IMAGE, "contentType", "byteSize"),

    // ------------------------------------------------------------------------------------------------ MONEY
    ORDER_CANCELLED(AuditCategory.MONEY, AuditSubject.ORDER, "reasonCode", "amountCentavos",
            "orderStaffActionId"),
    ORDER_REFUNDED(AuditCategory.MONEY, AuditSubject.ORDER, "reasonCode", "amountCentavos",
            "orderStaffActionId"),
    TAB_CLOSED(AuditCategory.MONEY, AuditSubject.TAB, "reasonCode", "unsettledCentavos"),
    TAB_MOVED(AuditCategory.MONEY, AuditSubject.TAB, "fromTableLabel", "toTableLabel"),
    /** A cashier opened, or joined, a table's tab from the console rather than a diner opening it from a chair. */
    TAB_OPENED_BY_STAFF(AuditCategory.MONEY, AuditSubject.TAB, "tableLabel"),
    /** A round a cashier keyed on a table's tab, which the kitchen then cooks with no payment taken. */
    TAB_ROUND_ADDED_BY_STAFF(AuditCategory.MONEY, AuditSubject.TAB, "roundSequence", "lineCount",
            "netCentavos"),
    /** The split plan a cashier prepared at the counter, which freezes what each share owes. */
    TAB_SPLIT_PREPARED_BY_STAFF(AuditCategory.MONEY, AuditSubject.TAB, "mode", "shareCount",
            "amountDueCentavos"),
    TAB_SHARE_VOIDED(AuditCategory.MONEY, AuditSubject.TAB_SHARE, "reasonCode", "amountCentavos"),
    TAB_SHARE_REFUNDED(AuditCategory.MONEY, AuditSubject.TAB_SHARE, "reasonCode", "amountCentavos"),
    RECEIPT_REPRINTED(AuditCategory.MONEY, AuditSubject.RECEIPT, "receiptNumber", "reprint"),
    DISCOUNT_CLAIM_VERIFIED(AuditCategory.MONEY, AuditSubject.STATUTORY_CLAIM, "claimType", "discountCentavos"),
    DISCOUNT_CLAIM_REJECTED(AuditCategory.MONEY, AuditSubject.STATUTORY_CLAIM, "claimType", "reasonCode"),
    /** The one read this product records, because it unseals a person's name. */
    CLAIM_EVIDENCE_VIEWED(AuditCategory.MONEY, AuditSubject.STATUTORY_CLAIM, "claimType"),
    PROMOTION_CREATED(AuditCategory.MONEY, AuditSubject.PROMOTION, "promotionType"),
    PROMOTION_UPDATED(AuditCategory.MONEY, AuditSubject.PROMOTION, "changedFields"),
    PROMOTION_PUBLISHED(AuditCategory.MONEY, AuditSubject.PROMOTION),
    PROMOTION_PAUSED(AuditCategory.MONEY, AuditSubject.PROMOTION),
    PROMOTION_RESUMED(AuditCategory.MONEY, AuditSubject.PROMOTION),
    PROMOTION_ARCHIVED(AuditCategory.MONEY, AuditSubject.PROMOTION),
    REPORT_EXPORTED(AuditCategory.MONEY, AuditSubject.REPORT, "report", "from", "to"),
    ORDER_CREATED_BY_STAFF(AuditCategory.MONEY, AuditSubject.ORDER, "channel", "lineCount", "payableCentavos",
            "serviceChargeCentavos"),
    /**
     * Cash taken at the counter. The channel is deliberately not among the keys: the row names the payment, whose
     * order carries the channel as a column, and {@code subjectKind} is the fact the trail cannot derive.
     */
    CASH_PAYMENT_COLLECTED(AuditCategory.MONEY, AuditSubject.PAYMENT, "amountCentavos", "tenderedCentavos",
            "changeCentavos", "subjectKind"),
    /** Cash given back out of the drawer, which is the sensitive half of a cash sale. */
    CASH_PAYMENT_VOIDED(AuditCategory.MONEY, AuditSubject.PAYMENT, "reasonCode", "amountCentavos",
            "subjectKind"),
    /**
     * Reserved and never emitted: a tender recorded at the counter that QuickDish did not verify, such as an
     * e-wallet transfer shown on a customer's phone. Recording unverified money would put a figure in the reports
     * and on a receipt that nothing can reconcile. Cash is verified, because the cashier is holding it.
     */
    COUNTER_PAYMENT_RECORDED(AuditCategory.MONEY, AuditSubject.PAYMENT),
    /**
     * An unpaid staff sale was corrected, which this product performs as one atomic cancel-and-recreate rather
     * than an edit: {@code order_items} is immutable by trigger, so the successor order is a new order that names
     * the one it corrects. The row is written against the successor, because that is the order that now exists.
     */
    ORDER_CORRECTED(AuditCategory.MONEY, AuditSubject.ORDER, "correctsOrderNumber", "lineCount",
            "payableCentavos"),
    /** A cart a cashier held and then threw away. Holding and recalling one charges nobody and records nothing. */
    HELD_CART_DISCARDED(AuditCategory.MONEY, AuditSubject.HELD_CART, "lineCount"),
    /**
     * One of the three safe acts taken on a payment that needed attention: take the cash, cancel the unpaid order,
     * or recreate it. There is no "mark paid" act, because provider payment truth is the provider's.
     */
    PAYMENT_RECOVERY_ACTED(AuditCategory.MONEY, AuditSubject.PAYMENT, "action", "paymentStatus", "subjectKind"),
    /**
     * One tender of a split bill. {@code remainingCentavos} is what the subject still owes after it, so a trail
     * reader can follow a mixed tender to zero without summing the rows themselves.
     */
    PAYMENT_ALLOCATION_ADDED(AuditCategory.MONEY, AuditSubject.PAYMENT, "amountCentavos", "remainingCentavos",
            "method", "subjectKind"),
    /** A document was queued to a paired printer. The print itself is recorded first, as it always was. */
    RECEIPT_PRINT_QUEUED(AuditCategory.MONEY, AuditSubject.PRINT_JOB, "kind", "receiptNumber", "attempts"),
    /**
     * A queued document the printer refused. This is the fact the product could not state before: a receipt that
     * never left the printer used to look exactly like one nobody asked for.
     */
    RECEIPT_PRINT_FAILED(AuditCategory.MONEY, AuditSubject.PRINT_JOB, "kind", "receiptNumber", "errorCode",
            "attempts"),

    // --------------------------------------------------------------------------------------------- SETTINGS
    SETTINGS_UPDATED(AuditCategory.SETTINGS, AuditSubject.RESTAURANT, "changedSections"),
    TAX_IDENTITY_UPDATED(AuditCategory.SETTINGS, AuditSubject.RESTAURANT, "changedFields"),
    /** Never the credential itself: only which environment it is for and which methods it enables. */
    PAYMENT_CREDENTIALS_UPDATED(AuditCategory.SETTINGS, AuditSubject.RESTAURANT, "environment", "methods"),
    ORDERING_PAUSED(AuditCategory.SETTINGS, AuditSubject.RESTAURANT),
    ORDERING_RESUMED(AuditCategory.SETTINGS, AuditSubject.RESTAURANT),
    TABLE_CREATED(AuditCategory.SETTINGS, AuditSubject.TABLE, "chairCount"),
    TABLE_UPDATED(AuditCategory.SETTINGS, AuditSubject.TABLE, "changedFields"),
    TABLE_TOKEN_REGENERATED(AuditCategory.SETTINGS, AuditSubject.TABLE),
    CHAIR_TOKEN_REGENERATED(AuditCategory.SETTINGS, AuditSubject.CHAIR),
    CHAIR_ARCHIVED(AuditCategory.SETTINGS, AuditSubject.CHAIR),
    KITCHEN_STATION_CREATED(AuditCategory.SETTINGS, AuditSubject.KITCHEN_STATION),
    KITCHEN_STATION_UPDATED(AuditCategory.SETTINGS, AuditSubject.KITCHEN_STATION, "changedFields"),
    KITCHEN_STATION_DELETED(AuditCategory.SETTINGS, AuditSubject.KITCHEN_STATION),
    /** Field names only: a permit number is the restaurant's registration data, not a fact for a trail row. */
    BIR_PERMIT_UPDATED(AuditCategory.SETTINGS, AuditSubject.RESTAURANT, "changedFields"),
    RECEIPT_SERIES_CHANGED(AuditCategory.SETTINGS, AuditSubject.RESTAURANT, "changedFields"),
    /** A named drawer was added. The name it was given is the subject label, not a detail key. */
    REGISTER_CREATED(AuditCategory.SETTINGS, AuditSubject.REGISTER),
    /** A drawer was renamed or retired. Field names only, as every other settings edit records. */
    REGISTER_UPDATED(AuditCategory.SETTINGS, AuditSubject.REGISTER, "changedFields"),
    /**
     * A printer was paired to a register, repaired or retired. Never a serial number or a device path: the role,
     * the paper width and the transport are what a person reviewing the configuration needs.
     */
    PRINTER_CONFIGURED(AuditCategory.SETTINGS, AuditSubject.PRINTER, "changedFields", "role", "paper",
            "transport"),

    // ------------------------------------------------------------------------------------------------ STAFF
    STAFF_INVITED(AuditCategory.STAFF, AuditSubject.STAFF_MEMBER, "roles"),
    STAFF_INVITE_RESENT(AuditCategory.STAFF, AuditSubject.STAFF_MEMBER),
    STAFF_ROLES_CHANGED(AuditCategory.STAFF, AuditSubject.STAFF_MEMBER, "previousRoles", "newRoles"),
    STAFF_DEACTIVATED(AuditCategory.STAFF, AuditSubject.STAFF_MEMBER),
    STAFF_REACTIVATED(AuditCategory.STAFF, AuditSubject.STAFF_MEMBER, "restoredStatus"),
    STAFF_PASSWORD_RESET_SENT(AuditCategory.STAFF, AuditSubject.STAFF_MEMBER),
    /**
     * The three override rows carry {@code client_request_id = null} and name the request key in their details
     * instead: a refusal commits while the act it refused rolls back, and the member then retries the same key
     * with a fresh grant, which a unique key binding the refusal would turn into a constraint violation.
     */
    MANAGER_OVERRIDE_GRANTED(AuditCategory.STAFF, AuditSubject.OVERRIDE_GRANT, "permission", "clientRequestId",
            "requestedBy"),
    MANAGER_OVERRIDE_USED(AuditCategory.STAFF, AuditSubject.OVERRIDE_GRANT, "permission", "clientRequestId"),
    MANAGER_OVERRIDE_DENIED(AuditCategory.STAFF, AuditSubject.OVERRIDE_GRANT, "permission", "clientRequestId",
            "reason"),
    /**
     * A terminal re-entry code was set for a member. {@code setBySelf} tells apart a member choosing their own PIN
     * from a manager issuing one, which is the fact a reviewer wants; the code itself is never stored in the
     * clear, let alone in a trail row.
     */
    TERMINAL_PIN_SET(AuditCategory.STAFF, AuditSubject.STAFF_MEMBER, "setBySelf"),
    /**
     * A locked terminal was reopened by the member already identified in the session. It widens no permission and
     * grants no role, which is why it carries neither.
     */
    TERMINAL_UNLOCKED(AuditCategory.STAFF, AuditSubject.STAFF_MEMBER),
    /** Too many wrong codes in a row. The terminal refuses that member until the lockout expires. */
    TERMINAL_LOCKED_OUT(AuditCategory.STAFF, AuditSubject.STAFF_MEMBER, "failedAttempts", "lockedUntil"),

    // ------------------------------------------------------------------------------------------------ SHIFT
    SHIFT_OPENED(AuditCategory.SHIFT, AuditSubject.SHIFT, "openingFloatCentavos", "businessDate"),
    /**
     * The close and the count are two rows of one request, which the trail's own key allows and which an auditor's
     * reading wants: closing the drawer and counting it are separate acts even when one request performs both.
     */
    SHIFT_CLOSED(AuditCategory.SHIFT, AuditSubject.SHIFT, "expectedCentavos", "countedCentavos",
            "varianceCentavos"),
    X_READ_TAKEN(AuditCategory.SHIFT, AuditSubject.SHIFT, "netSalesCentavos", "expectedDrawerCentavos"),
    Z_READ_TAKEN(AuditCategory.SHIFT, AuditSubject.SHIFT, "zNumber", "businessDate", "netSalesCentavos",
            "receiptCount"),
    CASH_COUNT_RECORDED(AuditCategory.SHIFT, AuditSubject.SHIFT, "countedCentavos", "varianceCentavos",
            "withinTolerance"),
    CASH_VARIANCE_APPROVED(AuditCategory.SHIFT, AuditSubject.SHIFT, "varianceCentavos"),
    CASH_DRAWER_ADJUSTED(AuditCategory.SHIFT, AuditSubject.SHIFT, "kind", "amountCentavos", "reasonCode"),
    BUSINESS_DAY_LOCKED(AuditCategory.SHIFT, AuditSubject.RESTAURANT, "businessDate", "zNumber"),
    /** A register began trading on a stored catalog because it could not reach the API. */
    OFFLINE_MODE_ENTERED(AuditCategory.SHIFT, AuditSubject.REGISTER, "snapshotVersion"),
    /** A register came back. The count is what it still had to replay at that moment. */
    OFFLINE_MODE_EXITED(AuditCategory.SHIFT, AuditSubject.REGISTER, "queuedCommandCount"),
    /** One offline cash act replayed and written. Applying it twice is impossible: its id is the client's key. */
    OFFLINE_COMMAND_APPLIED(AuditCategory.SHIFT, AuditSubject.OFFLINE_COMMAND, "kind", "snapshotVersion"),
    /** One offline cash act the server refused, with the stable conflict code the review screen branches on. */
    OFFLINE_COMMAND_REJECTED(AuditCategory.SHIFT, AuditSubject.OFFLINE_COMMAND, "kind", "conflictCode",
            "snapshotVersion"),
    /** A signed catalog was issued to the terminals of one restaurant. The signing key never leaves the server. */
    CATALOG_SNAPSHOT_ISSUED(AuditCategory.SHIFT, AuditSubject.RESTAURANT, "snapshotVersion"),

    // ---------------------------------------------------------------------------------------------- PRIVACY
    RETENTION_POLICY_CHANGED(AuditCategory.PRIVACY, AuditSubject.RESTAURANT, "changedFields",
            "claimEvidenceDays", "staffChangeDays", "dsrRecordDays"),
    PRIVACY_NOTICE_PUBLISHED(AuditCategory.PRIVACY, AuditSubject.RESTAURANT, "noticeVersion",
            "dpoContactPresent"),
    /**
     * The one event in this catalog a scheduler emits. A purge written by the retention job is a {@code SYSTEM}
     * row with no actor and no roles; one written by a fulfilled request is an ordinary console row, and
     * {@code trigger} is what tells the two apart.
     */
    CLAIM_EVIDENCE_PURGED(AuditCategory.PRIVACY, AuditSubject.STATUTORY_CLAIM, "claimStatus", "submittedAt",
            "trigger", "requestId"),
    DSR_RECEIVED(AuditCategory.PRIVACY, AuditSubject.DATA_SUBJECT_REQUEST, "subjectKind", "requestKind",
            "channel", "dueAt"),
    DSR_FULFILLED(AuditCategory.PRIVACY, AuditSubject.DATA_SUBJECT_REQUEST, "requestKind", "verificationMethod",
            "linkedRecordCount", "daysToClose"),
    DSR_REFUSED(AuditCategory.PRIVACY, AuditSubject.DATA_SUBJECT_REQUEST, "requestKind", "reasonCode",
            "eligibleAt"),
    STAFF_DATA_EXPORTED(AuditCategory.PRIVACY, AuditSubject.STAFF_MEMBER, "requestId", "changeEventCount"),
    STAFF_DATA_ERASED(AuditCategory.PRIVACY, AuditSubject.STAFF_MEMBER, "requestId");

    /** What an act is performed on. An act with no subject of its own names the restaurant. */
    public enum AuditSubject {
        RESTAURANT,
        CATEGORY,
        PRODUCT,
        PRODUCT_IMAGE,
        TABLE,
        CHAIR,
        KITCHEN_STATION,
        ORDER,
        PAYMENT,
        RECEIPT,
        TAB,
        TAB_SHARE,
        STATUTORY_CLAIM,
        PROMOTION,
        REPORT,
        STAFF_MEMBER,
        OVERRIDE_GRANT,
        SHIFT,
        DATA_SUBJECT_REQUEST,
        /** A cart a cashier parked, which is not an order and charges nobody until it is recalled and placed. */
        HELD_CART,
        /** One attempt to produce one document on a paired printer. */
        PRINT_JOB,
        /** A printer paired to a register, which is a configuration row rather than a device. */
        PRINTER,
        /** A named drawer. A shift, a printer and an offline queue all belong to one. */
        REGISTER,
        /** One cash-only act a terminal queued while it could not reach the API. */
        OFFLINE_COMMAND
    }

    private final AuditCategory category;
    private final AuditSubject subjectType;
    private final Set<String> detailKeys;

    AuditEvent(AuditCategory category, AuditSubject subjectType, String... detailKeys) {
        this.category = category;
        this.subjectType = subjectType;
        this.detailKeys = Set.of(detailKeys);
    }

    public AuditCategory category() {
        return category;
    }

    public AuditSubject subjectType() {
        return subjectType;
    }

    /** The only keys this event's {@code details} document may carry. */
    public Set<String> detailKeys() {
        return detailKeys;
    }

    /** Parses an event name from a query parameter; an unknown name is not an event. */
    public static Optional<AuditEvent> parse(String name) {
        for (AuditEvent event : values()) {
            if (event.name().equals(name)) {
                return Optional.of(event);
            }
        }
        return Optional.empty();
    }
}
