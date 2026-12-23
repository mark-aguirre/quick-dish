"use client";

import { useRouter } from "next/navigation";
import { useCallback, useEffect, useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { staffMemberPageSchema, staffMemberSchema } from "../shared/admin-schemas";
import { useDemoControlProps } from "../shared/demo";
import { DeactivateStaffDialog } from "./DeactivateStaffDialog";
import { InviteStaffDialog } from "./InviteStaffDialog";
import { RoleEditorDialog } from "./RoleEditorDialog";
import { StaffList } from "./StaffList";
import { accessBlockedReason, refusalMessage } from "./staff-view";
import type { StaffAction, StaffMember } from "./staff-view";
import type { StaffRole } from "../../lib/staff-access";

type Notice = { tone: "status" | "alert"; text: string };
type Dialog = { kind: "invite" } | { kind: "roles"; member: StaffMember } | { kind: "deactivate"; member: StaffMember };

const PAGE = "/api/staff/members?page=0&size=50";

/**
 * The restaurant's own team: who is on it, what they can open, and whose access is removed.
 *
 * Every change is sent on its own and the member it answers with replaces that row, so the list always shows what
 * the server stored rather than what this screen hoped for. A `401` from any call means the signed-in person's own
 * access just changed, so the browser goes to the sign-in page: the deactivation story has to end somewhere
 * visible.
 */
export function StaffWorkspace({ signedInId }: Readonly<{ signedInId: string }>) {
  const demo = useDemoControlProps();
  const [members, setMembers] = useState<StaffMember[]>();
  const [loadState, setLoadState] = useState<"loading" | "ready" | "error">("loading");
  const [busyMemberId, setBusyMemberId] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [dialog, setDialog] = useState<Dialog>();
  const [notice, setNotice] = useState<Notice>();
  const router = useRouter();

  /**
   * The signed-in administrator's own access just changed, so this screen is over. The protected layout
   * verifies the session again on the way, which is what turns a deactivation into a sign-in page.
   */
  const endSession = useCallback(() => {
    router.replace("/login?session=ended");
    router.refresh();
  }, [router]);

  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      const page = await adminRequest(PAGE, staffMemberPageSchema, { signal });
      if (signal?.aborted) return;
      setMembers(page.items);
      setLoadState("ready");
    } catch (error) {
      if (signal?.aborted) return;
      if (error instanceof AdminApiError && error.status === 401) {
        endSession();
        return;
      }
      setLoadState("error");
    }
  }, [endSession]);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [load]);

  function replace(member: StaffMember) {
    setMembers((current) => current?.map((row) => (row.id === member.id ? member : row)));
  }

  /** Runs one change and reports it, or explains the refusal from its stable problem code. */
  async function change(memberId: string | undefined, path: string, init: RequestInit, success: string): Promise<void> {
    if (busy) return;
    setBusy(true);
    setBusyMemberId(memberId);
    setNotice(undefined);
    try {
      const member = await adminRequest(path, staffMemberSchema, init);
      replace(member);
      setNotice({ tone: "status", text: success });
    } catch (error) {
      if (error instanceof AdminApiError && error.status === 401) {
        endSession();
        return;
      }
      const status = error instanceof AdminApiError ? error.status : 500;
      const code = error instanceof AdminApiError ? error.code : undefined;
      setNotice({ tone: "alert", text: refusalMessage(code, status) });
    } finally {
      setBusy(false);
      setBusyMemberId(undefined);
    }
  }

  async function invite(input: { email: string; displayName: string; roles: StaffRole[] }) {
    if (busy) return;
    setBusy(true);
    setNotice(undefined);
    try {
      const member = await adminRequest("/api/staff/members", staffMemberSchema, {
        method: "POST",
        body: JSON.stringify(input),
      });
      setMembers((current) => (current ? [...current, member] : [member]));
      setDialog(undefined);
      setNotice({ tone: "status", text: `Invite sent to ${member.email}.` });
    } catch (error) {
      if (error instanceof AdminApiError && error.status === 401) {
        endSession();
        return;
      }
      const status = error instanceof AdminApiError ? error.status : 500;
      const code = error instanceof AdminApiError ? error.code : undefined;
      setNotice({ tone: "alert", text: refusalMessage(code, status) });
    } finally {
      setBusy(false);
    }
  }

  function act(action: StaffAction, member: StaffMember) {
    switch (action) {
      case "roles":
        setDialog({ kind: "roles", member });
        return;
      case "deactivate":
        setDialog({ kind: "deactivate", member });
        return;
      case "resend":
        void change(member.id, `/api/staff/members/${member.id}/invitation`, { method: "POST" }, "Invite resent.");
        return;
      case "reset":
        void change(member.id, `/api/staff/members/${member.id}/password-reset`, { method: "POST" },
          `Reset link sent to ${member.email}.`);
        return;
      case "reactivate":
        void change(member.id, `/api/staff/members/${member.id}/reactivate`, { method: "POST" },
          `${member.displayName} has access again.`);
        return;
    }
  }

  return (
    <section className="qsm-workspace" aria-labelledby="qsm-heading">
      <header className="qsm-header">
        <div>
          <h1 id="qsm-heading" className="qd-title-accent">Staff</h1>
          <p>Invite your team, set what they can open, and remove access when someone leaves.</p>
        </div>
        {loadState === "ready" && (
          <button className="qsm-button qsm-button--primary" type="button" disabled={busy} {...demo} onClick={() => setDialog({ kind: "invite" })}>
            Invite staff
          </button>
        )}
      </header>

      {loadState === "loading" && <p className="qsm-state" role="status">Loading your team…</p>}
      {loadState === "error" && (
        <div className="qsm-state" role="alert">
          <h2>Your team could not load</h2>
          <p>Check your connection and try again.</p>
          <button className="qsm-button qsm-button--primary" type="button" onClick={() => { setLoadState("loading"); void load(); }}>Try again</button>
        </div>
      )}

      <p className="qsm-notice-area" aria-live="polite">
        {notice && <span className={`qsm-notice qsm-notice--${notice.tone}`} role={notice.tone}>{notice.text}</span>}
      </p>

      {loadState === "ready" && members && (
        <StaffList members={members} signedInId={signedInId} busyMemberId={busyMemberId} onAction={act} />
      )}

      {dialog?.kind === "invite" && (
        <InviteStaffDialog busy={busy} onInvite={(input) => void invite(input)} onClose={() => setDialog(undefined)} />
      )}
      {dialog?.kind === "roles" && (
        <RoleEditorDialog
          member={dialog.member}
          blockedReason={accessBlockedReason(dialog.member, members ?? [], signedInId)}
          busy={busy}
          onSave={(roles) => {
            const member = dialog.member;
            setDialog(undefined);
            void change(member.id, `/api/staff/members/${member.id}/roles`, { method: "PUT", body: JSON.stringify({ roles }) }, "Roles updated.");
          }}
          onClose={() => setDialog(undefined)}
        />
      )}
      {dialog?.kind === "deactivate" && (
        <DeactivateStaffDialog
          member={dialog.member}
          busy={busy}
          onConfirm={() => {
            const member = dialog.member;
            setDialog(undefined);
            void change(member.id, `/api/staff/members/${member.id}/deactivate`, { method: "POST" },
              member.status === "INVITED" ? "Invite withdrawn." : `${member.displayName} can no longer sign in.`);
          }}
          onClose={() => setDialog(undefined)}
        />
      )}
    </section>
  );
}
