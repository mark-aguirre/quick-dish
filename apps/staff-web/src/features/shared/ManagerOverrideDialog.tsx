"use client";

import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";

import type { components } from "@quickdish/api-client";
import { X } from "lucide-react";
import { useState } from "react";
import { AdminApiError, adminRequest } from "./admin-api";
import { managerOverrideGrantSchema } from "./admin-schemas";
import { AccessibleDialog } from "./AccessibleDialog";

export type OverridablePermission = components["schemas"]["OverridablePermission"];

interface ManagerOverrideDialogProps {
  /** The act a manager is being asked to approve. One grant approves this act once. */
  permission: OverridablePermission;
  /** What the person at the terminal is trying to do, in their own words, for example "Refund ₱250.00". */
  action: string;
  /** Hands the single-use token to the caller, which spends it on the one request it authorises. */
  onGranted(token: string): void;
  onClose(): void;
}

type Phase = { kind: "editing" } | { kind: "sending" } | { kind: "refused"; message: string };

/** What each grant approves, said plainly, so nobody believes they are approving a shift's worth of refunds. */
const APPROVES: Readonly<Record<OverridablePermission, string>> = {
  ORDER_CANCEL_PAID: "Approves cancelling one paid order.",
  ORDER_REFUND: "Approves one refund.",
  TAB_SHARE_VOID: "Approves voiding one share.",
  TAB_SHARE_REFUND: "Approves refunding one share.",
  PAYMENT_CASH_VOID: "Approves voiding one cash payment.",
  CASH_DRAWER_ADJUST: "Approves one drawer adjustment.",
};

/** The console's own sentence for a refused approval. The API never says which manager failed which check. */
function refusalSentence(code: string | undefined, status: number): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  if (code === "override-not-overridable") return "A manager can't approve this one. Ask an administrator.";
  if (status === 401) return "That email and password don't match a manager here. Check them and try again.";
  if (status === 403) return "That person can't approve this. Ask a manager or an administrator.";
  if (status === 429) return "Too many tries just now. Wait a few minutes and ask again.";
  if (status === 400) return "Check the email and password and try again.";
  return "We couldn't get that approval. Try again.";
}

/**
 * The manager-approval prompt, shown only once the API has answered `override-required` — a member who holds the
 * permission never sees it. The manager types their own credentials on the asking member's terminal; the grant
 * the server mints lasts five minutes, is spendable once, and names the manager in the audit trail, which a
 * shared terminal PIN never could.
 *
 * The password lives in this component for the one call and is cleared the moment the call ends. The token is
 * never held here at all: it is handed straight to the caller, which puts it in the body of the one request it
 * authorises and never in a URL, a log or storage.
 */
export function ManagerOverrideDialog({ permission, action, onGranted, onClose }: Readonly<ManagerOverrideDialogProps>) {
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [phase, setPhase] = useState<Phase>({ kind: "editing" });

  const inFlight = phase.kind === "sending";
  const incomplete = email.trim() === "" || password === "";

  async function approve() {
    if (inFlight || incomplete) return;
    setPhase({ kind: "sending" });
    try {
      const grant = await adminRequest("/api/overrides", managerOverrideGrantSchema, {
        method: "POST",
        body: JSON.stringify({ permission, managerEmail: email.trim(), managerPassword: password, clientRequestId: crypto.randomUUID() }),
      });
      if (!grant.token) {
        setPhase({ kind: "refused", message: "That approval has already been used. Ask the manager to approve again." });
        return;
      }
      onGranted(grant.token);
    } catch (error) {
      const status = error instanceof AdminApiError ? error.status : 500;
      setPhase({ kind: "refused", message: refusalSentence(error instanceof AdminApiError ? error.code : undefined, status) });
    } finally {
      setPassword("");
    }
  }

  return (
    <AccessibleDialog className="qov-dialog" labelledBy="manager-override-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="manager-override-title">Ask a manager to approve</h2>
          <p className="qo-detail__eyebrow">{action}</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {phase.kind === "refused" ? <p className="qov-error" role="alert">{phase.message}</p> : null}
        <p className="qov-hint">{APPROVES[permission]} The manager signs in here; you stay signed in.</p>

        <label className="qov-field">
          <span>Manager email</span>
          <input
            type="email"
            autoComplete="off"
            value={email}
            disabled={inFlight}
            data-dialog-initial-focus
            onChange={(event) => setEmail(event.target.value)}
          />
        </label>

        <label className="qov-field">
          <span>Manager password</span>
          <input
            type="password"
            autoComplete="off"
            value={password}
            disabled={inFlight}
            onChange={(event) => setPassword(event.target.value)}
          />
        </label>

        <div className="qov-actions">
          <button className="qov-button qd-focusable" type="button" disabled={inFlight} onClick={onClose}>Cancel</button>
          <button className="qov-button qov-button--primary qd-focusable" type="button" disabled={incomplete || inFlight} aria-busy={inFlight} onClick={() => void approve()}>
            {inFlight ? "Checking…" : "Approve"}
          </button>
        </div>
      </div>
    </AccessibleDialog>
  );
}
