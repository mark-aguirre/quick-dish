"use client";

import { Archive, Download, Ellipsis, Link as LinkIcon, Pencil, Printer, RefreshCw, RotateCcw } from "lucide-react";
import { useState } from "react";
import { adminRequest } from "../shared/admin-api";
import { demoControlProps, useIsDemo } from "../shared/demo";
import { z } from "zod";
import { PrintSheet } from "./PrintSheet";
import { downloadBlob, svgUrlToPngBlob } from "./qr-export";
import { qrFileBase, type Chair, type TableView } from "./table-view";
import { useChairQr } from "./useTableQr";

interface ChairQrPanelProps {
  table: TableView;
  chair: Chair;
  restaurant: string;
  busy: boolean;
  onEdit(): void;
  onToggle(): void;
  onRegenerate(): void;
  onArchive(): void;
}

type Notice = { tone: "status" | "alert"; text: string } | undefined;

export function ChairQrPanel({ table, chair, restaurant, busy, onEdit, onToggle, onRegenerate, onArchive }: ChairQrPanelProps) {
  // A chair's QR and its ordering link are an ordering credential, not a view, so the read-only demo is
  // refused both. Say that plainly instead of letting the fetch fail and showing a technical error.
  const isDemo = useIsDemo();
  const demo = demoControlProps(isDemo);
  const qr = useChairQr(table.id, chair.id, chair.tokenIssuedAt, !isDemo);
  const [saving, setSaving] = useState(false);
  const [printing, setPrinting] = useState(false);
  const [notice, setNotice] = useState<Notice>();
  const ready = qr.state === "ready" && Boolean(qr.url);
  const fileBase = qrFileBase(table.label, chair.label);

  async function savePng() {
    if (!qr.url) return;
    setSaving(true); setNotice(undefined);
    try { downloadBlob(await svgUrlToPngBlob(qr.url), `${fileBase}.png`); setNotice({ tone: "status", text: `Saved ${fileBase}.png` }); }
    catch { setNotice({ tone: "alert", text: "We couldn't save the PNG. Try printing the QR instead." }); }
    finally { setSaving(false); }
  }

  async function copyLink() {
    try {
      const value = await adminRequest(`/api/tables/${table.id}/chairs/${chair.id}/ordering-link`, z.object({ url: z.string().url() }));
      await navigator.clipboard.writeText(value.url);
      setNotice({ tone: "status", text: "Ordering link copied" });
    } catch { setNotice({ tone: "alert", text: "We couldn't copy the ordering link. Try again." }); }
  }

  return (
    <section className="qt-panel qt-chair-qr-panel" aria-labelledby="qt-chair-qr-title">
      <header className="qt-panel__header"><div className="qt-panel__heading"><h2 id="qt-chair-qr-title">{table.label} · {chair.label}</h2><p>Chair-specific ordering code</p></div><details className="qt-panel__menu"><summary className="qt-panel__more qd-focusable" aria-label={`More actions for ${chair.label}`}><Ellipsis aria-hidden="true" /></summary><div className="qt-panel__menu-panel"><button type="button" {...demo} onClick={(event) => { event.currentTarget.closest("details")?.removeAttribute("open"); onEdit(); }}><Pencil aria-hidden="true" /> Edit chair</button><button type="button" {...demo} onClick={(event) => { event.currentTarget.closest("details")?.removeAttribute("open"); onRegenerate(); }}><RefreshCw aria-hidden="true" /> Regenerate QR</button><button type="button" {...demo} onClick={(event) => { event.currentTarget.closest("details")?.removeAttribute("open"); onToggle(); }}>{chair.orderingEnabled ? "Disable ordering" : "Enable ordering"}</button><button className="qt-panel__menu-danger" type="button" {...demo} onClick={(event) => { event.currentTarget.closest("details")?.removeAttribute("open"); onArchive(); }}><Archive aria-hidden="true" /> Archive chair</button></div></details></header>
      <div className="qt-panel__badges"><span className="qt-chip qt-chip--seats">{chair.orderingEnabled ? "Ordering enabled" : "Ordering disabled"}</span><span className="qt-chip">QR active</span></div>
      {qr.state === "loading" && <div className="qt-qr qt-qr--loading" role="status"><span className="qa-sr-only">Preparing the QR code for {table.label} · {chair.label}…</span><span className="qt-qr__placeholder" aria-hidden="true" /></div>}
      {qr.state === "unavailable" && <div className="qt-qr qt-qr--error" role="status"><p>Ordering codes aren&apos;t shown in the demo. A printed QR lets anyone order from this seat, so the demo can&apos;t open one.</p></div>}
      {qr.state === "error" && <div className="qt-qr qt-qr--error" role="alert"><p>We couldn&apos;t prepare this QR code.</p><button className="qt-button qt-button--mint" type="button" onClick={qr.retry}><RotateCcw aria-hidden="true" /> Try again</button></div>}
      {ready && (
        <div className="qt-qr">
          {/* A blob URL cannot use the Next image optimizer. */}
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img className="qt-qr__image" src={qr.url} alt={`QR code for ${table.label} · ${chair.label}`} />
        </div>
      )}
      <div className="qt-panel__pitch"><p className="qt-panel__pitch-title">Scan to view the menu and order from this seat.</p><p className="qt-panel__pitch-copy">The printed card always includes both labels.</p></div>
      <div className="qt-panel__actions"><button className="qt-button qt-button--primary" type="button" disabled={!ready} onClick={() => setPrinting(true)}><Printer aria-hidden="true" /> Print QR</button><button className="qt-button qt-button--mint" type="button" disabled={!ready || saving} onClick={() => void savePng()}><Download aria-hidden="true" /> {saving ? "Saving PNG…" : "Save PNG"}</button><button className="qt-panel__quiet" type="button" {...demo} onClick={() => void copyLink()}><LinkIcon aria-hidden="true" /> Copy ordering link</button></div>
      {notice && <p className={`qt-notice qt-notice--${notice.tone}`} role={notice.tone}>{notice.text}</p>}
      {printing && qr.url && <PrintSheet restaurant={restaurant} cards={[{ id: chair.id, tableLabel: table.label, chairLabel: chair.label, url: qr.url }]} onClose={() => setPrinting(false)} />}
      <button className="qt-settings__row" type="button" disabled={busy} {...demo} onClick={onEdit}><Pencil aria-hidden="true" /><span>Edit chair</span></button>
    </section>
  );
}
