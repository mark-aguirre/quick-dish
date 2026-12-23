"use client";

import { useCallback, useEffect, useState } from "react";

/**
 * `unavailable` is not a failure: the caller knows this session may not read ordering codes at all, so no
 * request is made. A chair's QR carries a live scene token and the public ordering API accepts one with no
 * staff token, which is why the read-only demo is refused it (`TABLE_SCENE_READ`).
 */
export type QrState = "loading" | "ready" | "error" | "unavailable";
export interface ChairQr { state: QrState; url?: string; retry: () => void }

async function fetchChairQrObjectUrl(tableId: string, chairId: string, signal: AbortSignal): Promise<string> {
  const response = await fetch(`/api/tables/${tableId}/chairs/${chairId}/qr.svg`, { cache: "no-store", signal });
  const contentType = response.headers.get("content-type")?.split(";")[0];
  if (!response.ok || contentType !== "image/svg+xml") throw new Error("The QR code could not be prepared.");
  return URL.createObjectURL(await response.blob());
}

export function useChairQr(tableId: string | undefined, chairId: string | undefined, version?: string, enabled = true): ChairQr {
  const [attempt, setAttempt] = useState(0);
  const requestKey = `${tableId ?? ""}|${chairId ?? ""}|${version ?? ""}|${attempt}`;
  const [result, setResult] = useState<{ key: string; state: QrState; url?: string }>({ key: requestKey, state: "loading" });
  const current = result.key === requestKey ? result : { key: requestKey, state: "loading" as const, url: undefined };

  useEffect(() => {
    if (!enabled || !tableId || !chairId) return;
    let active = true;
    let created: string | undefined;
    const controller = new AbortController();
    void fetchChairQrObjectUrl(tableId, chairId, controller.signal)
      .then((next) => { created = next; if (active) setResult({ key: requestKey, state: "ready", url: next }); })
      .catch((error: unknown) => { if (active && !(error instanceof Error && error.name === "AbortError")) setResult({ key: requestKey, state: "error" }); });
    return () => { active = false; controller.abort(); if (created) URL.revokeObjectURL(created); };
  }, [chairId, enabled, requestKey, tableId]);

  return { state: enabled ? current.state : "unavailable", url: enabled ? current.url : undefined, retry: useCallback(() => setAttempt((value) => value + 1), []) };
}

export interface ChairQrRequest { id: string; tableId: string; tableLabel: string; chairLabel: string }
export interface LoadedChairQr extends ChairQrRequest { url: string }

export async function loadChairQrs(chairs: readonly ChairQrRequest[], signal: AbortSignal): Promise<LoadedChairQr[]> {
  const loaded: LoadedChairQr[] = [];
  for (const chair of chairs) loaded.push({ ...chair, url: await fetchChairQrObjectUrl(chair.tableId, chair.id, signal) });
  return loaded;
}
