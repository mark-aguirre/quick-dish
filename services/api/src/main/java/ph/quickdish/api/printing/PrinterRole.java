package ph.quickdish.api.printing;

/**
 * What a paired printer produces. A register has at most one live {@code RECEIPT} printer, because a sale cannot
 * print its receipt on two devices at once, and any number of {@code KITCHEN} printers, one per station.
 */
public enum PrinterRole {
    RECEIPT,
    KITCHEN
}
