"use client";

import { useCallback, useEffect, useState } from "react";

export type TableQrState = "loading" | "ready" | "error";

export interface TableQr {
  state: TableQrState;
  /** Object URL of the SVG the backend generated, while it is loaded. */
  url?: string;
  retry: () => void;
}

/**
 * The QR code always comes from the API, which builds it from the table's own scene URL with ZXing at
 * error-correction level H and a four-module quiet zone. Nothing here draws or guesses a code, so the
 * preview on screen is the same artwork that gets printed.
 */
async function fetchQrObjectUrl(tableId: string, signal: AbortSignal): Promise<string> {
  const response = await fetch(`/api/tables/${tableId}/qr.svg`, { cache: "no-store", signal });
  const contentType = response.headers.get("content-type")?.split(";")[0];
  if (!response.ok || contentType !== "image/svg+xml") throw new Error("The QR code could not be prepared.");
  return URL.createObjectURL(await response.blob());
}

/**
 * Loads the QR code of one table and keeps exactly one object URL alive for it. Pass the table's
 * `tokenIssuedAt` as `version` so regenerating the token reloads the preview instead of showing the
 * code that has just stopped working.
 */
export function useTableQr(tableId: string | undefined, version?: string): TableQr {
  const [attempt, setAttempt] = useState(0);
  // One request at a time, identified by what it is for. A result for an older key is ignored rather than
  // cleared from an effect, so switching tables shows the loading state without an extra render pass.
  const requestKey = `${tableId ?? ""}|${version ?? ""}|${attempt}`;
  const [result, setResult] = useState<{ key: string; state: TableQrState; url?: string }>({ key: requestKey, state: "loading" });
  const current = result.key === requestKey ? result : { key: requestKey, state: "loading" as const, url: undefined };

  useEffect(() => {
    if (!tableId) return;
    let active = true;
    let created: string | undefined;
    const controller = new AbortController();
    void fetchQrObjectUrl(tableId, controller.signal)
      .then((next) => {
        created = next;
        if (!active) return;
        setResult({ key: requestKey, state: "ready", url: next });
      })
      .catch((error: unknown) => {
        if (!active || (error instanceof Error && error.name === "AbortError")) return;
        setResult({ key: requestKey, state: "error" });
      });
    return () => {
      active = false;
      controller.abort();
      if (created) URL.revokeObjectURL(created);
    };
  }, [tableId, requestKey]);

  const retry = useCallback(() => setAttempt((value) => value + 1), []);

  return { state: current.state, url: current.url, retry };
}

/** Loads the QR codes of several tables at once, for the print-everything sheet. */
export async function loadTableQrs(
  tables: readonly { id: string; label: string }[],
  signal: AbortSignal,
): Promise<{ id: string; label: string; url: string }[]> {
  const loaded: { id: string; label: string; url: string }[] = [];
  for (const table of tables) {
    loaded.push({ ...table, url: await fetchQrObjectUrl(table.id, signal) });
  }
  return loaded;
}
