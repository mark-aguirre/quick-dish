"use client";

import { Lock } from "lucide-react";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { staffProfileSchema } from "./terminal-unlock-schema";
import { CODE_MAX_LENGTH, CODE_MIN_LENGTH, codeError, unlockRefusal } from "./terminal-unlock-view";

interface TerminalUnlockScreenProps {
  /** The member whose screen this is, so the person at the terminal sees whose shift they are resuming. */
  displayName: string;
  /** Called once the code is accepted, which is when the screen comes back. */
  onUnlocked(): void;
}

type Phase = { kind: "asking" } | { kind: "sending" } | { kind: "refused"; message: string };

/**
 * The locked screen. The session behind it is untouched — the same member, the same roles, the same shift — and
 * the code only proves that the person standing at the terminal is still that member. Nothing here can identify
 * anybody new: a different person signs out and signs in.
 *
 * Sign out is always offered, in plain sight, because a terminal nobody can get past is worse than one that asks
 * for a password again: a forgotten PIN, a locked-out member and a cashier who has gone home all end the same
 * way, by signing in.
 */
export function TerminalUnlockScreen({ displayName, onUnlocked }: Readonly<TerminalUnlockScreenProps>) {
  const router = useRouter();
  const [code, setCode] = useState("");
  const [phase, setPhase] = useState<Phase>({ kind: "asking" });

  const error = code === "" ? undefined : codeError(code);
  const inFlight = phase.kind === "sending";
  const ready = code !== "" && error === undefined;

  async function unlock() {
    if (inFlight || !ready) return;
    setPhase({ kind: "sending" });
    try {
      await adminRequest("/api/auth/unlock", staffProfileSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId: crypto.randomUUID(), code }),
      });
      setCode("");
      onUnlocked();
    } catch (failure) {
      const refusal = failure instanceof AdminApiError ? failure : undefined;
      setCode("");
      setPhase({ kind: "refused", message: unlockRefusal(refusal?.code, refusal?.status) });
    }
  }

  async function signOut() {
    try {
      await fetch("/api/auth/logout", { method: "POST", credentials: "same-origin" });
    } finally {
      router.replace("/login");
      router.refresh();
    }
  }

  return (
    <div className="qh-locked" role="dialog" aria-modal="true" aria-labelledby="qh-locked-title" data-testid="terminal-locked">
      <div className="qh-locked__card">
        <Lock className="qh-icon" size={28} strokeWidth={2} aria-hidden="true" focusable="false" />
        <h2 id="qh-locked-title">Screen locked</h2>
        <p className="qh-locked__who">{displayName}</p>
        <p className="qh-locked__hint">Enter your terminal PIN to carry on. Your shift and your drawer are still open.</p>

        {phase.kind === "refused" ? <p className="qh-locked__error" role="alert">{phase.message}</p> : null}

        <label className="qh-locked__field">
          <span>Terminal PIN</span>
          <input
            type="password"
            inputMode="numeric"
            autoComplete="off"
            autoFocus
            minLength={CODE_MIN_LENGTH}
            maxLength={CODE_MAX_LENGTH}
            value={code}
            disabled={inFlight}
            aria-describedby="qh-locked-code-hint"
            onChange={(event) => setCode(event.target.value)}
            onKeyDown={(event) => { if (event.key === "Enter") void unlock(); }}
          />
          <small id="qh-locked-code-hint">{error ?? "4 to 12 digits. Ask a manager to set one if you have none."}</small>
        </label>

        <div className="qh-locked__actions">
          <button type="button" className="qh-lock__button qd-focusable" disabled={!ready || inFlight} aria-busy={inFlight} onClick={() => void unlock()}>
            {inFlight ? "Unlocking…" : "Unlock"}
          </button>
          <button type="button" className="qh-locked__signout qd-focusable" disabled={inFlight} onClick={() => void signOut()}>
            Sign out instead
          </button>
        </div>
      </div>
    </div>
  );
}
