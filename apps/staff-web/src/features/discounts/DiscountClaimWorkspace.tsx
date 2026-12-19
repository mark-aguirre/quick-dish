"use client";
import type { components } from "@quickdish/api-client";
import { useCallback, useEffect, useRef, useState } from "react";
import { adminRequest } from "../shared/admin-api";
import { discountClaimDetailSchema, discountClaimPageSchema } from "../shared/admin-schemas";
import { DiscountClaimList } from "./DiscountClaimList";
import { DiscountClaimReviewPanel } from "./DiscountClaimReviewPanel";
import { RejectClaimDialog } from "./RejectClaimDialog";
import { VerifyClaimDialog } from "./VerifyClaimDialog";
import { claimantLabel, newestFirst } from "./discount-view";

type Summary = components["schemas"]["DiscountClaimSummary"];
type Detail = components["schemas"]["DiscountClaimDetail"];
type ViewState = "loading" | "ready" | "error";

export function DiscountClaimWorkspace() {
  const [claims, setClaims] = useState<Summary[]>([]);
  const [state, setState] = useState<ViewState>("loading");
  const [selected, setSelected] = useState<Detail>();
  const [detailLoading, setDetailLoading] = useState(false);
  const [busy, setBusy] = useState(false);
  const [verifying, setVerifying] = useState(false);
  const [rejecting, setRejecting] = useState(false);
  const [notice, setNotice] = useState("");
  const busyRef = useRef(false);

  const load = useCallback(async () => {
    try {
      const page = await adminRequest("/api/discount-claims/list?status=PENDING&page=0&size=20", discountClaimPageSchema);
      setClaims(newestFirst(page.items));
      setState("ready");
    } catch { setState("error"); }
  }, []);

  useEffect(() => { const timer = window.setTimeout(() => void load(), 0); return () => window.clearTimeout(timer); }, [load]);

  async function select(claim: Summary) {
    setDetailLoading(true); setNotice("");
    try { setSelected(await adminRequest(`/api/discount-claims/${claim.id}`, discountClaimDetailSchema)); }
    catch { setNotice("Claim details could not load. Try again."); }
    finally { setDetailLoading(false); }
  }

  async function decide(kind: "verify" | "reject", reason?: string) {
    if (!selected || busyRef.current) return;
    busyRef.current = true; setBusy(true); setNotice("");
    try {
      await adminRequest(`/api/discount-claims/${selected.id}/${kind}`, discountClaimDetailSchema, { method: "POST", body: JSON.stringify(kind === "verify" ? { expectedVersion: selected.version } : { expectedVersion: selected.version, reason }) });
      setSelected(undefined); setVerifying(false); setRejecting(false); setNotice(kind === "verify" ? "Discount claim verified." : "Discount claim rejected.");
      await load();
    } catch {
      setNotice("The claim changed or could not be saved. The queue has been refreshed.");
      setVerifying(false); setRejecting(false);
      await load();
      try { setSelected(await adminRequest(`/api/discount-claims/${selected.id}`, discountClaimDetailSchema)); } catch { setSelected(undefined); }
    } finally { busyRef.current = false; setBusy(false); }
  }

  return <main className="qd-discounts">
    <header className="qd-discounts__header"><div><h1 className="qd-title-accent">Discount claims</h1><p>Verify Senior Citizen and PWD claims before payment starts.</p></div><button type="button" className="qd-discounts__refresh qd-focusable" onClick={() => { setState("loading"); void load(); }}>Refresh</button></header>
    {notice ? <p className="qd-discounts__notice" role="status">{notice}</p> : null}
    {state === "loading" ? <p className="qd-discounts__state" role="status">Loading discount claims…</p> : null}
    {state === "error" ? <section className="qd-discounts__state" role="alert"><h2>Discount claims could not load</h2><p>Check the connection and try again.</p><button type="button" onClick={() => { setState("loading"); void load(); }}>Try again</button></section> : null}
    {state === "ready" && claims.length === 0 ? <section className="qd-discounts__state"><h2>No pending discount claims</h2><p>New Senior Citizen and PWD claims will appear here.</p></section> : null}
    {state === "ready" && claims.length > 0 ? <div className={`qd-discounts__layout${selected ? " qd-discounts__layout--selected" : ""}`}>
      <section className="qd-discounts__queue" aria-label="Discount claim queue"><h2>Pending review</h2><DiscountClaimList claims={claims} selectedId={selected?.id} onSelect={(claim) => void select(claim)} />{detailLoading ? <p role="status">Loading claim review…</p> : null}</section>
      {selected ? <DiscountClaimReviewPanel claim={selected} busy={busy} onBack={() => setSelected(undefined)} onVerify={() => setVerifying(true)} onReject={() => setRejecting(true)} /> : <aside className="qd-discounts__placeholder"><p>Select a claim to review its evidence and calculation.</p></aside>}
    </div> : null}
    {verifying && selected ? <VerifyClaimDialog customerName={claimantLabel(selected)} payableCentavos={selected.calculation.payableCentavos} busy={busy} onClose={() => setVerifying(false)} onVerify={() => void decide("verify")} /> : null}
    {rejecting && selected ? <RejectClaimDialog customerName={claimantLabel(selected)} merchantPayableCentavos={selected.calculation.selection?.merchantPayableCentavos ?? null} busy={busy} onClose={() => setRejecting(false)} onReject={(reason) => void decide("reject", reason)} /> : null}
  </main>;
}
