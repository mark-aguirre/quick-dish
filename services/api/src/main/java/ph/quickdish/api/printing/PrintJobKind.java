package ph.quickdish.api.printing;

/** Which document a job prints. A receipt job names a receipt; a kitchen ticket job names an order. */
public enum PrintJobKind {

    RECEIPT,
    KITCHEN_TICKET
}
