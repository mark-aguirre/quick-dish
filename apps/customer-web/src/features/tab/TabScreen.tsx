"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import Link from "next/link";
import { Button, Money } from "@quickdish/ui";
import type { PublicPrivacyNotice } from "../menu/menu-model";
import { POLL_FAST_MS } from "../order/order-model";
import { ShareCard } from "./ShareCard";
import { SplitSheet } from "./SplitSheet";
import { TabSummary } from "./TabSummary";
import { readTab, requestCancelSplit, requestSplit, startShare, tabFailureMessage } from "./tab-client";
import type { CreateSplitRequest } from "./tab-request";
import type { Tab, TabShare } from "./tab-schema";
import { canCancelSplit, isSettled, outstandingCentavos } from "./tab-view";

interface TabScreenProps {
  scene: string;
  tabId: string;
  /** The restaurant's privacy notice, or null when the menu it travels in could not be read. */
  privacy?: PublicPrivacyNotice | null;
  /** Opens the hosted checkout for a share; tests replace it. */
  navigate?: (url: string) => void;
}

type LoadState = { kind: "loading" } | { kind: "ready"; tab: Tab } | { kind: "not-found" } | { kind: "error" };

/**
 * The diners' own view of the table's bill. One read returns the whole tab, so this page polls it at the
 * order-status cadence rather than opening a stream of its own. Every amount on it is the server's; nothing
 * here recomputes a share.
 */
export function TabScreen({ scene, tabId, privacy = null, navigate }: Readonly<TabScreenProps>) {
  const [state, setState] = useState<LoadState>({ kind: "loading" });
  const [splitting, setSplitting] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<string>();
  const acting = useRef(false);

  const load = useCallback(async (signal?: AbortSignal) => {
    const outcome = await readTab(tabId, signal);
    if (signal?.aborted) return;
    if (outcome.ok) setState({ kind: "ready", tab: outcome.tab });
    else if (outcome.failure === "not-found") setState({ kind: "not-found" });
    else setState((current) => (current.kind === "ready" ? current : { kind: "error" }));
  }, [tabId]);

  useEffect(() => {
    const controller = new AbortController();
    const first = window.setTimeout(() => void load(controller.signal), 0);
    const interval = window.setInterval(() => void load(controller.signal), POLL_FAST_MS);
    return () => {
      window.clearTimeout(first);
      window.clearInterval(interval);
      controller.abort();
    };
  }, [load]);

  async function act(run: () => Promise<{ ok: boolean; message?: string }>) {
    if (acting.current) return;
    acting.current = true;
    setBusy(true);
    setNotice(undefined);
    try {
      const outcome = await run();
      if (!outcome.ok && outcome.message) setNotice(outcome.message);
      await load();
    } finally {
      acting.current = false;
      setBusy(false);
    }
  }

  function createSplit(body: CreateSplitRequest) {
    void act(async () => {
      const outcome = await requestSplit(tabId, body);
      if (!outcome.ok) return { ok: false, message: tabFailureMessage(outcome) };
      setSplitting(false);
      return { ok: true };
    });
  }

  function cancelPlan(splitId: string) {
    void act(async () => {
      const outcome = await requestCancelSplit(tabId, splitId);
      return outcome.ok ? { ok: true } : { ok: false, message: tabFailureMessage(outcome) };
    });
  }

  function payShare(share: TabShare) {
    void act(async () => {
      const outcome = await startShare(tabId, share.id);
      if (!outcome.ok) return { ok: false, message: tabFailureMessage(outcome) };
      const { checkoutUrl, state: checkoutState } = outcome.checkout;
      if (checkoutState === "AWAITING_VERIFICATION") return { ok: false, message: "The restaurant is still checking the ID on this share." };
      if (checkoutState === "ORDER_CONFIRMED") return { ok: true };
      if (!checkoutUrl) return { ok: false, message: "Payment is unavailable right now. Try again shortly." };
      (navigate ?? ((url: string) => { window.location.assign(url); }))(checkoutUrl);
      return { ok: true };
    });
  }

  if (state.kind === "loading") {
    return (
      <main className="cm-tab" aria-busy="true">
        <p className="cm-tab__state" role="status">Opening your tab…</p>
      </main>
    );
  }
  if (state.kind === "not-found") {
    return (
      <main className="cm-tab">
        <section className="cm-status">
          <h1>We can&apos;t open this tab</h1>
          <p>A tab opens only in the browser that started it. Scan the QR code on your table again.</p>
          <Link className="qd-button qd-button--primary qd-focusable" href={`/t/${scene}`} prefetch={false}>Back to the menu</Link>
        </section>
      </main>
    );
  }
  if (state.kind === "error") {
    return (
      <main className="cm-tab">
        <section className="cm-status">
          <h1>Your tab is unavailable</h1>
          <p role="alert">Check your connection and try again.</p>
          <Button onClick={() => { setState({ kind: "loading" }); void load(); }}>Try again</Button>
        </section>
      </main>
    );
  }

  const { tab } = state;
  const split = tab.split;
  return (
    <main className="cm-tab">
      {notice ? <p className="cm-notice-card cm-notice-card--danger" role="alert">{notice}</p> : null}
      <TabSummary scene={scene} tab={tab} {...(split === null ? { onAskForBill: () => setSplitting(true) } : {})} />

      {split ? (
        <section className="cm-tab__split" aria-labelledby="cm-tab-split-title">
          <header className="cm-tab__split-head">
            <h2 id="cm-tab-split-title">Shares</h2>
            <p className="cm-tab__hint">Each person pays their own share.</p>
          </header>
          <ul className="cm-tab__shares">
            {split.shares.map((share) => (
              <ShareCard key={share.id} share={share} scene={scene} tabId={tabId} busy={busy} onPay={payShare} />
            ))}
          </ul>
          <p className="cm-tab__split-total">
            <span>Still to pay</span>
            <Money centavos={outstandingCentavos(tab)} />
          </p>
          {canCancelSplit(split) ? (
            <Button variant="secondary" disabled={busy} onClick={() => cancelPlan(split.id)}>Cancel the split</Button>
          ) : null}
        </section>
      ) : null}

      {tab.status === "CLOSED" || isSettled(tab) ? (
        <p className="cm-notice-card cm-notice-card--success" role="status">This tab is paid in full. Thank you.</p>
      ) : null}

      {splitting ? (
        <SplitSheet tab={tab} scene={scene} privacy={privacy} busy={busy} error={notice} onClose={() => setSplitting(false)} onCreate={createSplit} />
      ) : null}
    </main>
  );
}
