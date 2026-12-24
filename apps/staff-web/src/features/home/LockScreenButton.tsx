"use client";

import { Lock } from "lucide-react";
import { useSyncExternalStore } from "react";
import { TerminalUnlockScreen } from "./TerminalUnlockScreen";
import { LOCK_CHANGED_EVENT, LOCK_STORAGE_KEY } from "./terminal-unlock-view";

interface LockScreenButtonProps {
  /** The signed-in member, named on the locked screen so the next person sees whose shift is still running. */
  displayName: string;
}

/** The locked flag lives in this browser, so a reload at a locked terminal comes back locked. */
function subscribe(onChange: () => void): () => void {
  window.addEventListener("storage", onChange);
  window.addEventListener(LOCK_CHANGED_EVENT, onChange);
  return () => {
    window.removeEventListener("storage", onChange);
    window.removeEventListener(LOCK_CHANGED_EVENT, onChange);
  };
}

function lockedNow(): boolean {
  return window.localStorage.getItem(LOCK_STORAGE_KEY) === "true";
}

/** The server renders an unlocked screen; the browser corrects it on its first read, with no flash of content. */
function lockedOnServer(): boolean {
  return false;
}

function setLocked(locked: boolean): void {
  if (locked) window.localStorage.setItem(LOCK_STORAGE_KEY, "true");
  else window.localStorage.removeItem(LOCK_STORAGE_KEY);
  window.dispatchEvent(new Event(LOCK_CHANGED_EVENT));
}

/**
 * Locks the terminal between customers, keeping the session.
 *
 * It used to sign the member out, which meant a cashier typed their email and password every time they stepped
 * away and a shift's session ended several times a service. The lock now covers the screen and the member comes
 * back with their terminal PIN: the same session, the same roles, the same open drawer. Signing out is still
 * offered on the locked screen, for a cashier who is going home or has forgotten the PIN.
 */
export function LockScreenButton({ displayName }: Readonly<LockScreenButtonProps>) {
  const locked = useSyncExternalStore(subscribe, lockedNow, lockedOnServer);

  return (
    <div className="qh-lock">
      <button type="button" className="qh-lock__button qd-focusable" onClick={() => setLocked(true)}>
        <Lock className="qh-icon" size={20} strokeWidth={2} aria-hidden="true" focusable="false" />
        <span>Lock screen</span>
      </button>
      {locked ? <TerminalUnlockScreen displayName={displayName} onUnlocked={() => setLocked(false)} /> : null}
    </div>
  );
}
