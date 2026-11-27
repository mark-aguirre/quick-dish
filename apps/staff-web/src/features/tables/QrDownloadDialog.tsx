"use client";

import { useEffect, useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";

function safeFilename(label: string): string {
  const value = label.toLowerCase().normalize("NFKD").replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "").slice(0, 80);
  return `${value || "table"}-qr.svg`;
}

async function fetchQrUrl(tableId: string): Promise<string> {
  const response = await fetch(`/api/tables/${tableId}/qr.svg`, { cache: "no-store" });
  if (!response.ok || response.headers.get("content-type")?.split(";")[0] !== "image/svg+xml") {
    throw new Error("invalid QR");
  }
  return URL.createObjectURL(await response.blob());
}

export function QrDownloadDialog({ tableId, label, onClose }: { tableId: string; label: string; onClose: () => void }) {
  const [state, setState] = useState<"loading" | "error" | "ready">("loading");
  const [url, setUrl] = useState<string>();

  useEffect(() => {
    let active = true;
    void fetchQrUrl(tableId)
      .then((nextUrl) => {
        if (!active) {
          URL.revokeObjectURL(nextUrl);
          return;
        }
        setUrl(nextUrl);
        setState("ready");
      })
      .catch(() => {
        if (active) setState("error");
      });
    return () => { active = false; };
  }, [tableId]);

  useEffect(() => () => {
    if (url) URL.revokeObjectURL(url);
  }, [url]);

  async function retry() {
    setState("loading");
    try {
      const nextUrl = await fetchQrUrl(tableId);
      setUrl(nextUrl);
      setState("ready");
    } catch {
      setState("error");
    }
  }

  return (
    <AccessibleDialog className="qa-qr-dialog qa-qr-print" labelledBy="qr-title" onClose={onClose}>
      <h2 id="qr-title">QR for {label}</h2>

      {state === "loading" && <p role="status">Preparing QR…</p>}
      {state === "error" && <p role="alert">We couldn&apos;t prepare the QR preview.</p>}
      {state === "ready" && url && (
        <div className="qa-qr-preview">
          {/* A blob URL cannot be rendered by next/image. */}
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img className="qa-qr-preview__image" src={url} alt={`QR code for ${label}`} />
        </div>
      )}

      <div className="qa-actions qa-qr-preview__actions">
        {state === "ready" && url && (
          <>
            <button className="qa-primary" type="button" onClick={() => window.print()}>Print QR</button>
            <a href={url} download={safeFilename(label)}>Download SVG</a>
          </>
        )}
        {state === "error" && <button className="qa-primary" type="button" onClick={() => void retry()}>Try again</button>}
        <button type="button" data-dialog-initial-focus onClick={onClose}>Close</button>
      </div>
    </AccessibleDialog>
  );
}
