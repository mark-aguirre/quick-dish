"use client";

import { ShieldCheck } from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { staffMemberPageSchema } from "../shared/admin-schemas";
import { formatManilaDate, formatManilaDateTime } from "../shared/format";
import { demoControlProps, useIsDemo } from "../shared/demo";
import { AccessPackDocument } from "./AccessPackDocument";
import { ClaimLinkSearch } from "./ClaimLinkSearch";
import { FulfilmentPanel } from "./FulfilmentPanel";
import { IdentityVerificationCard } from "./IdentityVerificationCard";
import { RequestIntakeForm } from "./RequestIntakeForm";
import type { IntakeValues } from "./RequestIntakeForm";
import { dataSubjectRequestDetailSchema, dataSubjectRequestPageSchema, dataSubjectRequestSchema, subjectAccessPackSchema } from "./privacy-schema";
import {
  CHANNEL_LABELS,
  REASON_LABELS,
  REQUEST_KIND_LABELS,
  STATE_LABELS,
  SUBJECT_KIND_LABELS,
  privacyRefusalSentence,
  queueOrder,
} from "./privacy-view";
import type {
  DataSubjectFulfilmentAction,
  DataSubjectKind,
  DataSubjectRequest,
  DataSubjectRequestDetail,
  DataSubjectRequestReasonCode,
  DataSubjectRequestState,
  SubjectAccessPack,
} from "./privacy-view";

type LoadState = "loading" | "ready" | "error";
type Notice = { tone: "status" | "alert"; text: string };

const PAGE_SIZE = 25;
const STATES: readonly DataSubjectRequestState[] = ["RECEIVED", "IDENTITY_VERIFIED", "FULFILLED", "REFUSED", "WITHDRAWN"];
const SUBJECT_KINDS: readonly DataSubjectKind[] = ["DINER", "STAFF"];
const OPEN_STATES: readonly DataSubjectRequestState[] = ["RECEIVED", "IDENTITY_VERIFIED"];

/**
 * The restaurant's register of data-subject requests: what each person asked for, how they were identified,
 * what was done and when. Staff record a request on the person's behalf, because a diner has no account here
 * by design, and no row can be changed once it is closed.
 */
export function PrivacyWorkspace() {
  // The register itself reads fine for a demo session; only the panels that answer a request are locked.
  const isDemo = useIsDemo();
  const demo = demoControlProps(isDemo);
  const [state, setState] = useState<DataSubjectRequestState | "">("");
  const [subjectKind, setSubjectKind] = useState<DataSubjectKind | "">("");
  const [page, setPage] = useState(0);
  const [requests, setRequests] = useState<{ items: readonly DataSubjectRequest[]; totalPages: number }>();
  const [loadState, setLoadState] = useState<LoadState>("loading");
  const [selected, setSelected] = useState<DataSubjectRequestDetail>();
  const [pack, setPack] = useState<SubjectAccessPack>();
  const [intake, setIntake] = useState(false);
  const [team, setTeam] = useState<readonly { id: string; displayName: string }[]>([]);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<Notice>();
  const [reloads, setReloads] = useState(0);

  const query = (() => {
    const search = new URLSearchParams({ page: String(page), size: String(PAGE_SIZE) });
    if (state) search.set("state", state);
    if (subjectKind) search.set("subjectKind", subjectKind);
    return search.toString();
  })();

  // The team names the member a staff request is about. A failure to read it only costs that one field.
  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      try {
        const members = await adminRequest("/api/staff/members?page=0&size=100", staffMemberPageSchema, { signal: controller.signal });
        if (!controller.signal.aborted) setTeam(members.items.map((member) => ({ id: member.id, displayName: member.displayName })));
      } catch {
        if (!controller.signal.aborted) setTeam([]);
      }
    })();
    return () => controller.abort();
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      setLoadState("loading");
      void adminRequest(`/api/privacy/requests?${query}`, dataSubjectRequestPageSchema, { signal: controller.signal })
        .then((loaded) => { setRequests({ items: loaded.items, totalPages: loaded.totalPages }); setLoadState("ready"); })
        .catch(() => { if (!controller.signal.aborted) setLoadState("error"); });
    }, 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [query, reloads]);

  const reload = useCallback(() => setReloads((value) => value + 1), []);

  const refuseWith = useCallback((error: unknown) => {
    const status = error instanceof AdminApiError ? error.status : 500;
    setNotice({ tone: "alert", text: privacyRefusalSentence(error instanceof AdminApiError ? error.code : undefined, status, isDemo) });
  }, [isDemo]);

  async function act<T>(run: () => Promise<T>, onDone?: (value: T) => void) {
    if (busy) return;
    setBusy(true);
    setNotice(undefined);
    try {
      const value = await run();
      onDone?.(value);
      reload();
    } catch (error) {
      refuseWith(error);
    } finally {
      setBusy(false);
    }
  }

  function open(request: DataSubjectRequest) {
    setPack(undefined);
    void act(
      () => adminRequest(`/api/privacy/requests/${request.id}`, dataSubjectRequestDetailSchema),
      (detail) => setSelected(detail),
    );
  }

  function record(values: IntakeValues) {
    void act(
      () => adminRequest("/api/privacy/requests", dataSubjectRequestSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId: crypto.randomUUID(), ...values }),
      }),
      () => { setIntake(false); setNotice({ tone: "status", text: "The request is in the register." }); },
    );
  }

  function step(path: string, body: unknown, message: string) {
    if (!selected) return;
    void act(
      async () => {
        // Verifying answers with the request alone, while linking answers with the request and its claims, so
        // the verified request is read back whole rather than parsed as a shape the API does not send.
        if (path === "identity") {
          await adminRequest(`/api/privacy/requests/${selected.id}/identity`, dataSubjectRequestSchema, { method: "POST", body: JSON.stringify(body) });
          return adminRequest(`/api/privacy/requests/${selected.id}`, dataSubjectRequestDetailSchema);
        }
        return adminRequest(`/api/privacy/requests/${selected.id}/${path}`, dataSubjectRequestDetailSchema, { method: "POST", body: JSON.stringify(body) });
      },
      (detail) => { setSelected(detail); setNotice({ tone: "status", text: message }); },
    );
  }

  function fulfil(action: DataSubjectFulfilmentAction, claimId: string | null, correctedValue: string | null, note: string | null) {
    if (!selected) return;
    const body = { clientRequestId: crypto.randomUUID(), action, claimId, correctedValue, note };
    const wantsPack = action === "DINER_ACCESS_PACK" || action === "STAFF_ACCESS_PACK";
    void act(
      async () => {
        const detail = await adminRequest(`/api/privacy/requests/${selected.id}/fulfilment`, dataSubjectRequestDetailSchema, { method: "POST", body: JSON.stringify(body) });
        const document = wantsPack ? await adminRequest(`/api/privacy/requests/${selected.id}/access-pack`, subjectAccessPackSchema) : undefined;
        return { detail, document };
      },
      ({ detail, document }) => {
        setSelected(detail);
        if (document) setPack(document);
        setNotice({ tone: "status", text: wantsPack ? "The pack is ready to print and hand over." : "The request is answered and closed." });
      },
    );
  }

  function close(outcome: "REFUSED" | "WITHDRAWN", reasonCode: DataSubjectRequestReasonCode | null, note: string | null) {
    if (!selected) return;
    void act(
      () => adminRequest(`/api/privacy/requests/${selected.id}/closure`, dataSubjectRequestSchema, {
        method: "POST",
        body: JSON.stringify({ outcome, reasonCode, note }),
      }),
      () => { setSelected(undefined); setNotice({ tone: "status", text: outcome === "REFUSED" ? "The request is refused and the reason is recorded." : "The withdrawal is recorded." }); },
    );
  }

  if (pack) return <div className="qpv-workspace"><AccessPackDocument pack={pack} onClose={() => setPack(undefined)} /></div>;

  return (
    <div className="qpv-workspace">
      <header className="qpv-header">
        <div>
          <h1 className="qd-title-accent">Privacy</h1>
          <p>Requests from diners and your own team about the personal data this restaurant holds.</p>
        </div>
        {!intake && <button type="button" className="qpv-button qpv-button--primary" disabled={busy} {...demo} onClick={() => { setIntake(true); setSelected(undefined); }}>Record a request</button>}
      </header>

      {notice && <p className={`qpv-notice qpv-notice--${notice.tone}`} role={notice.tone}>{notice.text}</p>}

      {intake && <RequestIntakeForm team={team} busy={busy || isDemo} onCancel={() => setIntake(false)} onSubmit={record} />}

      <section className="qpv-filters" aria-label="Register filters">
        <label className="qpv-field">
          State
          <select value={state} disabled={busy} onChange={(event) => { setState(event.target.value as DataSubjectRequestState | ""); setPage(0); }}>
            <option value="">Every state</option>
            {STATES.map((option) => <option key={option} value={option}>{STATE_LABELS[option]}</option>)}
          </select>
        </label>
        <label className="qpv-field">
          About
          <select value={subjectKind} disabled={busy} onChange={(event) => { setSubjectKind(event.target.value as DataSubjectKind | ""); setPage(0); }}>
            <option value="">Anyone</option>
            {SUBJECT_KINDS.map((option) => <option key={option} value={option}>{SUBJECT_KIND_LABELS[option]}</option>)}
          </select>
        </label>
      </section>

      {loadState === "loading" && <p className="qpv-state" role="status" aria-busy="true">Loading the register…</p>}
      {loadState === "error" && (
        <div className="qpv-state" role="alert">
          <p>The register could not be loaded. Check the connection and try again.</p>
          <button type="button" className="qpv-button" onClick={reload}>Try again</button>
        </div>
      )}

      {loadState === "ready" && requests && (
        requests.items.length === 0 ? (
          <p className="qpv-state">No request matches this filter. Record one when somebody asks what you hold about them.</p>
        ) : (
          <>
            <div className="qpv-table-wrap">
              <table className="qpv-table">
                <caption className="qa-sr-only">Data-subject requests, the ones still to answer first</caption>
                <thead>
                  <tr>
                    <th scope="col">Who asked</th>
                    <th scope="col">What they asked</th>
                    <th scope="col">Received</th>
                    <th scope="col">Answer by</th>
                    <th scope="col">State</th>
                  </tr>
                </thead>
                <tbody>
                  {queueOrder(requests.items).map((request) => (
                    <tr key={request.id} data-overdue={request.overdue && OPEN_STATES.includes(request.state) ? "true" : undefined}>
                      <th scope="row">
                        <button type="button" className="qpv-row qd-focusable" aria-pressed={selected?.id === request.id} disabled={busy} onClick={() => open(request)}>
                          <strong>{request.requesterName}</strong>
                          <small>{SUBJECT_KIND_LABELS[request.subjectKind]} · {request.requesterContactMasked ?? "Contact deleted"}</small>
                        </button>
                      </th>
                      <td>{REQUEST_KIND_LABELS[request.requestKind]}<small>{CHANNEL_LABELS[request.channel]}</small></td>
                      <td className="qpv-table__when">{formatManilaDate(request.receivedAt)}</td>
                      <td className="qpv-table__when">
                        {formatManilaDate(request.dueAt)}
                        {request.overdue && OPEN_STATES.includes(request.state) ? <small>Overdue</small> : null}
                      </td>
                      <td>
                        {STATE_LABELS[request.state]}
                        {request.reasonCode ? <small>{REASON_LABELS[request.reasonCode]}</small> : null}
                        {request.eligibleAt ? <small>Evidence goes {formatManilaDate(request.eligibleAt)}</small> : null}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {requests.totalPages > 1 && (
              <nav className="qpv-pagination" aria-label="Register pages">
                <button type="button" className="qpv-button" disabled={page === 0} onClick={() => setPage((value) => value - 1)}>Previous</button>
                <span>Page {page + 1} of {requests.totalPages}</span>
                <button type="button" className="qpv-button" disabled={page + 1 >= requests.totalPages} onClick={() => setPage((value) => value + 1)}>Next</button>
              </nav>
            )}
          </>
        )
      )}

      {selected && (
        <section className="qpv-detail" aria-labelledby="qpv-detail-title">
          <header className="qpv-detail__head">
            <div>
              <h2 id="qpv-detail-title">{selected.requesterName}</h2>
              <p>
                {REQUEST_KIND_LABELS[selected.requestKind]} · {SUBJECT_KIND_LABELS[selected.subjectKind]} ·
                {" "}received {formatManilaDateTime(selected.receivedAt)} · answer by {formatManilaDate(selected.dueAt)}
              </p>
            </div>
            <button type="button" className="qpv-button" disabled={busy} onClick={() => setSelected(undefined)}>Close</button>
          </header>

          {selected.note && <p className="qpv-detail__note">{selected.note}</p>}

          <IdentityVerificationCard
            request={selected}
            busy={busy || isDemo}
            onVerify={(method, verificationNote) => step("identity", { verificationMethod: method, note: verificationNote }, "The identity check is recorded.")}
          />

          {selected.subjectKind === "DINER" && OPEN_STATES.includes(selected.state) && (
            <ClaimLinkSearch
              linkedClaimIds={selected.linkedClaims.map((claim) => claim.claimId)}
              busy={busy}
              onLink={(claimIds) => step("claims", { claimIds }, claimIds.length === 1 ? "The claim is linked to this request." : "The claims are linked to this request.")}
            />
          )}

          {selected.state === "IDENTITY_VERIFIED" && <FulfilmentPanel request={selected} busy={busy || isDemo} onFulfil={fulfil} onClose={close} />}

          {!OPEN_STATES.includes(selected.state) && (
            <p className="qpv-detail__closed">
              {STATE_LABELS[selected.state]}
              {selected.closedAt ? ` on ${formatManilaDateTime(selected.closedAt)}` : ""}
              {selected.reasonCode ? ` · ${REASON_LABELS[selected.reasonCode]}` : ""}
              {selected.eligibleAt ? ` · the evidence is destroyed on ${formatManilaDate(selected.eligibleAt)}` : ""}
            </p>
          )}
        </section>
      )}

      <aside className="qpv-help">
        <ShieldCheck aria-hidden="true" />
        <span>Keeping records the tax law still requires is a lawful reason to refuse a deletion. Say so, and name the date they go.</span>
      </aside>
    </div>
  );
}
