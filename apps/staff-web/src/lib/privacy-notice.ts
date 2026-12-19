/**
 * The version of the privacy notice this build of the console shows a customer at the counter. The notice is
 * one product-wide versioned document shipped in code, so this constant tracks `PrivacyNotice.VERSION` in the
 * API and changes with it when the words change.
 *
 * The console sends it back with a counter claim because a consent record names the version the person was
 * actually shown rather than whatever the server renders by the time the claim arrives. A version the server
 * no longer renders is logged and kept; a version that was never a QuickDish notice version is refused.
 */
export const PRIVACY_NOTICE_VERSION = "QUICKDISH_PRIVACY_NOTICE_1.0";
