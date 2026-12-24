"use client";

import { ShoppingBag, Trash2, X } from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { AdminApiError, adminRequest, adminVoid } from "../shared/admin-api";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { useDemoControlProps } from "../shared/demo";
import { heldCartPageSchema, heldCartSchema } from "./order-entry-schema";
import type { HeldCart, HeldCartSummary } from "./order-entry-schema";
import { CHANNEL_LABELS, heldCartRefusal } from "./order-entry-view";

type LoadState = "loading" | "ready" | "error";

interface HeldCartsDialogProps {
  /** Hands the recalled cart to the counter screen, which reloads its lines and closes this dialog. */
  onRecall: (cart: HeldCart) => void;
  onClose: () => void;
}

function heldAtLabel(value: string): string {
  return new Intl.DateTimeFormat("en-PH", { timeZone: "Asia/Manila", hour: "numeric", minute: "2-digit" }).format(new Date(value));
}

/**
 * The carts parked at this restaurant's counters. A cashier serving somebody else comes back here, picks the
 * right one up and carries on keying it; a cart nobody is coming back for is thrown away, which is the one
 * held-cart act worth looking up later and is recorded as such.
 *
 * Recalling marks the cart so a second terminal cannot work it, which is why the list says who parked each one
 * and when: on a shared counter the question is not only "which cart" but "whose".
 */
export function HeldCartsDialog({ onRecall, onClose }: Readonly<HeldCartsDialogProps>) {
  const [carts, setCarts] = useState<readonly HeldCartSummary[]>([]);
  const [state, setState] = useState<LoadState>("loading");
  const [busyId, setBusyId] = useState<string>();
  const [notice, setNotice] = useState("");
  const demo = useDemoControlProps();

  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      const page = await adminRequest("/api/carts?page=0&size=20", heldCartPageSchema, { signal });
      if (signal?.aborted) return;
      setCarts(page.items);
      setState("ready");
    } catch (error) {
      if (error instanceof Error && error.name === "AbortError") return;
      setState("error");
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [load]);

  async function recall(cart: HeldCartSummary) {
    setBusyId(cart.id);
    setNotice("");
    try {
      const recalled = await adminRequest(`/api/carts/${cart.id}/recall`, heldCartSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId: crypto.randomUUID() }),
      });
      onRecall(recalled);
    } catch (error) {
      setNotice(heldCartRefusal(error instanceof AdminApiError ? error.code : undefined));
      void load();
    } finally {
      setBusyId(undefined);
    }
  }

  async function discard(cart: HeldCartSummary) {
    setBusyId(cart.id);
    setNotice("");
    try {
      await adminVoid(`/api/carts/${cart.id}/discard`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ clientRequestId: crypto.randomUUID() }),
      });
      setCarts((current) => current.filter((held) => held.id !== cart.id));
      setNotice("The cart was thrown away.");
    } catch (error) {
      setNotice(heldCartRefusal(error instanceof AdminApiError ? error.code : undefined));
      void load();
    } finally {
      setBusyId(undefined);
    }
  }

  return (
    <AccessibleDialog className="qoe-held-dialog" labelledBy="order-entry-held-title" onClose={onClose}>
      <header className="qoe-dialog__header">
        <h2 id="order-entry-held-title">Held orders</h2>
        <button className="qoe-dialog__close qd-focusable" type="button" aria-label="Close" onClick={onClose}>
          <X aria-hidden="true" focusable="false" />
        </button>
      </header>

      {state === "loading" ? <p className="qst-state" role="status">Loading held orders…</p> : null}
      {state === "error" ? (
        <div className="qst-state" role="alert">
          <h3>Held orders could not be loaded</h3>
          <p>Check the connection and try again.</p>
          <button className="qst-button qst-button--primary" type="button" onClick={() => { setState("loading"); void load(); }}>Try again</button>
        </div>
      ) : null}

      {state === "ready" ? (
        <ul className="qoe-held-list" aria-label="Held orders">
          {carts.map((cart) => (
            <li key={cart.id} className="qoe-held-row">
              <span className="qoe-held-row__what">
                <ShoppingBag aria-hidden="true" focusable="false" />
                <span>
                  <strong>{cart.label ?? `${cart.lineCount} ${cart.lineCount === 1 ? "line" : "lines"}`}</strong>
                  <small>
                    {CHANNEL_LABELS[cart.channel]}
                    {cart.tableLabel ? ` · ${cart.tableLabel}` : ""} · {cart.heldBy.displayName} · {heldAtLabel(cart.heldAt)}
                    {cart.state === "RECALLED" ? " · picked up" : ""}
                  </small>
                </span>
              </span>
              <span className="qoe-held-row__actions">
                <button
                  type="button"
                  className="qoe-rail__button"
                  aria-label={`Discard the cart held by ${cart.heldBy.displayName}`}
                  disabled={busyId !== undefined}
                  {...demo}
                  onClick={() => void discard(cart)}
                >
                  <Trash2 aria-hidden="true" focusable="false" />Discard
                </button>
                <button
                  type="button"
                  className="qoe-rail__button qoe-rail__button--pay"
                  disabled={busyId !== undefined || cart.state === "RECALLED"}
                  {...demo}
                  onClick={() => void recall(cart)}
                >
                  {busyId === cart.id ? "Working…" : "Recall"}
                </button>
              </span>
            </li>
          ))}
          {carts.length === 0 ? <li className="qoe-grid__empty">No carts are on hold.</li> : null}
        </ul>
      ) : null}

      <p className="qoe-held-notice" role="status">{notice}</p>
    </AccessibleDialog>
  );
}
