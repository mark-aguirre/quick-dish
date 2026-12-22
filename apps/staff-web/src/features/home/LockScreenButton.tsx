"use client";

import { Lock } from "lucide-react";
import { useRouter } from "next/navigation";
import { useState } from "react";

/**
 * Locks the terminal between customers. QuickDish has no separate lock state, so this ends the session through
 * the same same-origin sign-out the account menu uses: the next person at this terminal signs in again.
 */
export function LockScreenButton() {
  const router = useRouter();
  const [locking, setLocking] = useState(false);
  const [failed, setFailed] = useState(false);

  async function lock() {
    setLocking(true);
    setFailed(false);
    try {
      const response = await fetch("/api/auth/logout", { method: "POST", credentials: "same-origin" });
      if (!response.ok) throw new Error("sign-out refused");
      router.replace("/login");
      router.refresh();
    } catch {
      setFailed(true);
      setLocking(false);
    }
  }

  return (
    <div className="qh-lock">
      {failed ? (
        <p className="qh-lock__error" role="alert">
          Couldn&apos;t lock the screen. Check your connection and try again.
        </p>
      ) : null}
      <button type="button" className="qh-lock__button qd-focusable" disabled={locking} aria-busy={locking} onClick={() => void lock()}>
        <Lock className="qh-icon" size={20} strokeWidth={2} aria-hidden="true" focusable="false" />
        <span>{locking ? "Locking" : "Lock screen"}</span>
      </button>
    </div>
  );
}
