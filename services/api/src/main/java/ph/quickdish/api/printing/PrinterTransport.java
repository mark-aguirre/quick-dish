package ph.quickdish.api.printing;

/**
 * How the browser reaches the device. {@code WEBSERIAL} is tried first and {@code WEBUSB} second;
 * {@code BROWSER} is the declared fallback that prints through the browser's own dialog, which is what the kitchen
 * board has always done and what a register with no paired device keeps doing.
 */
public enum PrinterTransport {
    WEBSERIAL,
    WEBUSB,
    BROWSER
}
