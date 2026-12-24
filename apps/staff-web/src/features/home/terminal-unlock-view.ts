import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";

/** The contract's own bounds for a terminal code, repeated so the browser can refuse before the server has to. */
export const CODE_MIN_LENGTH = 4;
export const CODE_MAX_LENGTH = 12;

/** Where the locked state is kept, so a reload at a locked terminal comes back locked rather than open. */
export const LOCK_STORAGE_KEY = "quickdish.terminal-locked";

/**
 * How the lock tells this tab that the flag moved. The browser's own `storage` event only fires in the *other*
 * tabs, so the tab that locked the screen would never hear about it.
 */
export const LOCK_CHANGED_EVENT = "quickdish:terminal-lock-changed";

/** The first problem with a typed code, or undefined when it can be sent. */
export function codeError(code: string): string | undefined {
  if (!/^[0-9]*$/.test(code)) return "A terminal PIN is digits only.";
  if (code.length < CODE_MIN_LENGTH) return "Enter at least 4 digits.";
  if (code.length > CODE_MAX_LENGTH) return "A terminal PIN is at most 12 digits.";
  return undefined;
}

/**
 * This console's own sentence for a refused unlock. A wrong code and a member with no code set answer the same
 * `401` on purpose, so neither this screen nor the person reading it can tell which applied.
 */
export function unlockRefusal(code: string | undefined, status: number | undefined): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  if (status === 429) return "Too many wrong codes. Wait a few minutes, or sign out and sign in.";
  if (status === 401) return "That PIN is wrong, or your account has none set. Try again, or sign out.";
  if (status === 403) return "Your account can't unlock this terminal. Sign out and sign in.";
  return "We couldn't unlock the terminal. Check the connection, or sign out and sign in.";
}
