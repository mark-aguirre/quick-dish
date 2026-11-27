"use client";

import { ChevronRight, Download, Ellipsis, FileCode2, Link as LinkIcon, Pencil, Printer, RotateCcw } from "lucide-react";
import { useState } from "react";
import { formatManilaDate } from "../shared/format";
import { PrintSheet } from "./PrintSheet";
import { downloadBlob, svgUrlToPngBlob } from "./qr-export";
import { TableStatusBadge } from "./TableStatusBadge";
import { qrFileBase, seatsLabel, type TableView } from "./table-view";
import { useTableQr } from "./useTableQr";

interface TableQrPanelProps {
  table: TableView;
  /** Printed above the table name on paper, so a card found later still says where it belongs. */
  restaurant: string;
  busy: boolean;
  onEdit: () => void;
  onRegenerate: () => void;
  onToggleService: () => void;
}

type SaveState = { tone: "status" | "alert"; text: string } | undefined;

/**
 * Everything about the selected table's QR code: the real code the API generated, what guests do with it,
 * and the three ways staff get it onto a table. Destructive work lives in the overflow menu, never beside
 * the everyday actions.
 */
export function TableQrPanel({ table, restaurant, busy, onEdit, onRegenerate, onToggleService }: TableQrPanelProps) {
  const qr = useTableQr(table.id, table.tokenIssuedAt);
  const [saving, setSaving] = useState(false);
  const [notice, setNotice] = useState<SaveState>();
  const [printing, setPrinting] = useState(false);
  const seats = seatsLabel(table.seats);
  const ready = qr.state === "ready" && Boolean(qr.url);
  const fileBase = qrFileBase(table.label);

  async function savePng() {
    if (!qr.url) return;
    setSaving(true);
    setNotice(undefined);
    try {
      downloadBlob(await svgUrlToPngBlob(qr.url), `${fileBase}.png`);
      setNotice({ tone: "status", text: `Saved ${fileBase}.png` });
    } catch {
      setNotice({ tone: "alert", text: "We couldn't save the PNG. Print the QR or download the SVG instead." });
    } finally {
      setSaving(false);
    }
  }

  return (
    <aside className="qt-panel" aria-labelledby="qt-panel-title">
      <header className="qt-panel__header">
        <div className="qt-panel__heading">
          <h2 id="qt-panel-title">{table.label}</h2>
          <p>Table-specific ordering code</p>
        </div>
        <details className="qt-panel__menu">
          <summary className="qt-panel__more qd-focusable" aria-label={`More actions for ${table.label}`}>
            <Ellipsis aria-hidden="true" />
          </summary>
          <div className="qt-panel__menu-panel">
            <button
              type="button"
              disabled={busy}
              onClick={(event) => {
                event.currentTarget.closest("details")?.removeAttribute("open");
                onRegenerate();
              }}
            >
              Regenerate QR code
            </button>
            <button
              className="qt-panel__menu-danger"
              type="button"
              disabled={busy}
              onClick={(event) => {
                event.currentTarget.closest("details")?.removeAttribute("open");
                onToggleService();
              }}
            >
              {table.active ? "Take out of service" : "Return to service"}
            </button>
          </div>
        </details>
      </header>

      <div className="qt-panel__badges">
        {seats && <span className="qt-chip qt-chip--seats">{seats}</span>}
        <TableStatusBadge status={table.status} describedTable={table.label} />
      </div>

      {qr.state === "loading" && (
        <div className="qt-qr qt-qr--loading" role="status">
          <span className="qa-sr-only">Preparing the QR code for {table.label}…</span>
          <span className="qt-qr__placeholder" aria-hidden="true" />
        </div>
      )}

      {qr.state === "error" && (
        <div className="qt-qr qt-qr--error" role="alert">
          <p>We couldn&apos;t prepare this QR code.</p>
          <p className="qt-qr__detail">{table.label} is still selected. Nothing was changed.</p>
          <button className="qt-button qt-button--mint qd-focusable" type="button" onClick={qr.retry}>
            <RotateCcw aria-hidden="true" />
            Try again
          </button>
        </div>
      )}

      {ready && (
        <div className="qt-qr">
          {/* A blob URL cannot go through next/image. */}
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img className="qt-qr__image" src={qr.url} alt={`QR code for ${table.label}`} />
        </div>
      )}

      <div className="qt-panel__pitch">
        <p className="qt-panel__pitch-title">Scan. Order. Enjoy.</p>
        <p className="qt-panel__pitch-copy">Guests scan to browse your menu and order.</p>
        <p className="qt-panel__pitch-meta">Live QR · issued {formatManilaDate(table.tokenIssuedAt)}</p>
      </div>

      <div className="qt-panel__actions">
        <button
          className="qt-button qt-button--primary qd-focusable"
          type="button"
          disabled={!ready}
          onClick={() => setPrinting(true)}
        >
          <Printer aria-hidden="true" />
          Print QR
        </button>
        <button
          className="qt-button qt-button--mint qd-focusable"
          type="button"
          disabled={!ready || saving}
          onClick={() => void savePng()}
        >
          <Download aria-hidden="true" />
          {saving ? "Saving PNG…" : "Save PNG"}
        </button>
        {ready ? (
          <a className="qt-panel__quiet qd-focusable" href={qr.url} download={`${fileBase}.svg`}>
            <FileCode2 aria-hidden="true" />
            Download SVG for a print shop
          </a>
        ) : (
          <span className="qt-panel__quiet qt-panel__quiet--off">
            <FileCode2 aria-hidden="true" />
            Download SVG for a print shop
          </span>
        )}
      </div>

      {notice && <p className={`qt-notice qt-notice--${notice.tone}`} role={notice.tone}>{notice.text}</p>}

      <p className="qt-panel__link-note">
        <LinkIcon aria-hidden="true" />
        The ordering link lives inside the QR code only. The console never receives it, so it cannot leak
        through a copied link.
      </p>

      <section className="qt-settings" aria-labelledby="qt-settings-title">
        <h3 id="qt-settings-title">Table settings</h3>
        <button className="qt-settings__row qd-focusable" type="button" disabled={busy} onClick={onEdit}>
          <Pencil aria-hidden="true" />
          <span>Edit table</span>
          <ChevronRight className="qt-settings__chevron" aria-hidden="true" />
        </button>
      </section>

      {printing && qr.url && (
        <PrintSheet
          restaurant={restaurant}
          cards={[{ id: table.id, label: table.label, url: qr.url }]}
          onClose={() => setPrinting(false)}
        />
      )}
    </aside>
  );
}
