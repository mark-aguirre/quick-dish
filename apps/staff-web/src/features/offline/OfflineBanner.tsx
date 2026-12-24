"use client";

import { CloudOff, RefreshCw } from "lucide-react";
import { useEffect, useState } from "react";
import { OFFLINE_AVAILABLE_ACTIONS, OFFLINE_REFUSED_ACTIONS, unsyncedSentence } from "./offline-view";
import { useOfflineState } from "./useOfflineState";

/**
 * The strip the console carries while a terminal cannot reach the API, and the unsynced count it carries even
 * after the network is back.
 *
 * <p>It states the mode and exactly which acts are still available, because a cashier with a customer in front of
 * them needs to know what they can do, not that something is wrong. Everything absent from that list is refused
 * until the terminal is back, an online payment above all: only the provider can say a card or e-wallet payment
 * arrived, and the provider cannot be reached without a network.
 *
 * <p>It is also where the service worker is registered, once per console session. The worker caches the shell and
 * the signed catalog and never a write, so nothing it holds can replay a sale.
 */
export function OfflineBanner() {
  // The one caller that loads: the shell is on every screen, so the catalog is fetched, the drawer is read and
  // the queue is replayed once per console session rather than once per dialog.
  const { online, ready, snapshotVersion, unsyncedCount, sync } = useOfflineState({ loadsCatalog: true });
  const [syncing, setSyncing] = useState(false);

  useEffect(() => {
    if (!("serviceWorker" in navigator)) return;
    // A failure to register is not a failure of the console: it simply means this browser has no cached shell.
    void navigator.serviceWorker.register("/sw.js", { scope: "/" }).catch(() => undefined);
  }, []);

  async function syncNow() {
    setSyncing(true);
    await sync();
    setSyncing(false);
  }

  if (!ready || (online && unsyncedCount === 0)) return null;

  return (
    <div className={online ? "qof-banner qof-banner--syncing" : "qof-banner"} role="status" data-testid="offline-banner">
      <p className="qof-banner__copy">
        <CloudOff className="qof-banner__icon" size={18} strokeWidth={2.2} aria-hidden="true" focusable="false" />
        <strong className="qof-banner__title">{online ? "Back online" : "Offline mode"}</strong>
        <span className="qof-banner__detail" data-testid="offline-unsynced">{unsyncedSentence(unsyncedCount)}</span>
      </p>
      {online ? null : (
        <div className="qof-banner__lists">
          <div>
            <p className="qof-banner__listtitle">You can still</p>
            <ul className="qof-banner__list">
              {OFFLINE_AVAILABLE_ACTIONS.map((action) => <li key={action}>{action}</li>)}
            </ul>
          </div>
          <div>
            <p className="qof-banner__listtitle">Not until you are back</p>
            <ul className="qof-banner__list">
              {OFFLINE_REFUSED_ACTIONS.map((action) => <li key={action}>{action}</li>)}
            </ul>
          </div>
        </div>
      )}
      <div className="qof-banner__actions">
        {snapshotVersion === undefined ? (
          <span className="qof-banner__detail">This terminal has no stored menu yet.</span>
        ) : (
          <span className="qof-banner__detail">Stored menu v{snapshotVersion}</span>
        )}
        <button
          type="button"
          className="qof-banner__sync qd-focusable"
          disabled={syncing || unsyncedCount === 0 || !online}
          aria-busy={syncing}
          onClick={() => void syncNow()}
        >
          <RefreshCw size={16} strokeWidth={2.2} aria-hidden="true" focusable="false" />
          {syncing ? "Syncing" : "Sync now"}
        </button>
      </div>
    </div>
  );
}
