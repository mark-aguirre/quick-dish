/**
 * The one refusal a paused restaurant answers checkout, the cart quote and a payment start with. The menu
 * is never refused: a diner reads it while the kitchen catches up, and only the money path is stopped.
 */

/** The RFC 9457 problem code the API sends and this app re-sends under its own origin. */
export const ORDERING_PAUSED_CODE = "ordering-paused";

export const ORDERING_PAUSED_TYPE = `urn:quickdish:problem:${ORDERING_PAUSED_CODE}`;

/** What a diner reads when the restaurant paused ordering without leaving a message of its own. */
export const DEFAULT_ORDERING_PAUSED_MESSAGE = "The restaurant has paused new orders. Please ask a staff member for help.";

/** The contract's limit on the restaurant's note. */
const MAX_MESSAGE_LENGTH = 140;

/**
 * The restaurant's own note, fit to be shown as text: bounded, with control characters removed. Anything
 * blank or absent becomes null, so the caller falls back to the default sentence.
 */
export function safePauseMessage(text: string | null | undefined): string | null {
  if (typeof text !== "string") return null;
  const clean = text.replace(/[\u0000-\u001f\u007f]/g, " ").trim();
  return clean === "" ? null : clean.slice(0, MAX_MESSAGE_LENGTH);
}
