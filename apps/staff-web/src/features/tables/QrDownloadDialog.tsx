"use client";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { useEffect, useState } from "react";
function safeFilename(label: string): string { const value = label.toLowerCase().normalize("NFKD").replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "").slice(0, 80); return `${value || "table"}-qr.svg`; }
export function QrDownloadDialog({ tableId, label, onClose }: { tableId: string; label: string; onClose: () => void }) {
  const [state, setState] = useState<"idle" | "loading" | "error" | "ready">("idle"); const [url, setUrl] = useState<string>();
  useEffect(() => () => { if (url) URL.revokeObjectURL(url); }, [url]);
  async function prepare() { setState("loading"); if (url) URL.revokeObjectURL(url); setUrl(undefined); try { const response = await fetch(`/api/tables/${tableId}/qr.svg`, { cache: "no-store" }); if (!response.ok || response.headers.get("content-type")?.split(";")[0] !== "image/svg+xml") throw new Error("invalid QR"); const objectUrl = URL.createObjectURL(await response.blob()); setUrl(objectUrl); setState("ready"); } catch { setState("error"); } }
  return <AccessibleDialog labelledBy="qr-title" onClose={onClose}><h2 id="qr-title">Download QR for {label}</h2><p>Print this SVG and place it at the matching table.</p>{state === "error" && <p role="alert">We couldn&apos;t prepare the QR download.</p>}{state === "ready" && url && <a className="qa-primary" href={url} download={safeFilename(label)}>Download {label} QR</a>}{state !== "ready" && <button className="qa-primary" type="button" disabled={state === "loading"} onClick={() => void prepare()}>{state === "error" ? "Try again" : state === "loading" ? "Preparing…" : "Prepare SVG"}</button>}<button type="button" data-dialog-initial-focus onClick={onClose}>Close</button></AccessibleDialog>;
}
