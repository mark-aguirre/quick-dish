"use client";

import { useCallback, useEffect, useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { PromotionBuilder } from "./PromotionBuilder";
import { PromotionDashboard } from "./PromotionDashboard";
import type { PromotionUpsertPayload } from "./promotion-form";
import { promotionPageSchema, promotionProblemSchema, promotionSchema } from "./promotion-schemas";
import type { Promotion, PromotionStatus } from "./promotion-schemas";
import type { z } from "zod";

class PromotionRequestError extends Error {
  constructor(readonly status: number, message: string) { super(message); }
}

async function promotionRequest<T>(path: string, schema: z.ZodType<T>, init: RequestInit = {}): Promise<T> {
  const response = await fetch(path, {
    ...init,
    cache: "no-store",
    headers: init.body ? { "Content-Type": "application/json", ...init.headers } : init.headers,
  });
  if (!response.ok) {
    let message = "The promotion could not be saved. Review the details and try again.";
    try {
      const parsed = promotionProblemSchema.safeParse(await response.json());
      if (parsed.success) {
        const first = parsed.data.errors ? Object.values(parsed.data.errors)[0] : undefined;
        message = Array.isArray(first) ? first[0] ?? message : first ?? parsed.data.title ?? message;
      }
    } catch { /* A generic message is safer than relaying an invalid upstream body. */ }
    throw new PromotionRequestError(response.status, message);
  }
  const parsed = schema.safeParse(await response.json());
  if (!parsed.success) throw new PromotionRequestError(502, "The restaurant service returned an invalid promotion response.");
  return parsed.data;
}

export function PromotionWorkspace() {
  const [filter, setFilter] = useState<PromotionStatus>("ACTIVE");
  const [items, setItems] = useState<Promotion[]>([]);
  const [state, setState] = useState<"loading" | "ready" | "error">("loading");
  const [editing, setEditing] = useState<Promotion | null | undefined>();
  const [archiveTarget, setArchiveTarget] = useState<Promotion>();
  const [busyId, setBusyId] = useState<string>();
  const [notice, setNotice] = useState("");
  const [reloadKey, setReloadKey] = useState(0);

  const load = useCallback(async () => {
    setState("loading");
    try {
      const page = await promotionRequest(`/api/promotions/list?status=${filter}&page=0&size=50`, promotionPageSchema);
      setItems(page.items);
      setState("ready");
    } catch {
      setState("error");
    }
  }, [filter]);

  useEffect(() => {
    const timer = window.setTimeout(() => { void load(); }, 0);
    return () => window.clearTimeout(timer);
  }, [load, reloadKey]);

  async function lifecycle(promotion: Promotion, action: "publish" | "pause" | "resume" | "archive") {
    setBusyId(promotion.id);
    setNotice("");
    try {
      await promotionRequest(`/api/promotions/${promotion.id}/${action}`, promotionSchema, {
        method: "POST",
        body: JSON.stringify({ expectedVersion: promotion.version }),
      });
      setNotice(action === "publish" ? "Promotion published." : action === "pause" ? "Promotion paused." : action === "resume" ? "Promotion resumed." : "Promotion archived.");
      await load();
    } catch (problem) {
      if (problem instanceof PromotionRequestError && problem.status === 409) {
        setNotice("This promotion changed since you opened it. The latest version has been refreshed.");
        await load();
      } else {
        setNotice("The promotion could not be updated. Try again.");
      }
    } finally {
      setBusyId(undefined);
    }
  }

  async function save(payload: PromotionUpsertPayload): Promise<string | undefined> {
    const path = editing ? `/api/promotions/${editing.id}` : "/api/promotions/create";
    try {
      await promotionRequest(path, promotionSchema, { method: editing ? "PUT" : "POST", body: JSON.stringify(payload) });
      setEditing(undefined);
      setNotice(editing ? "Promotion changes saved." : "Promotion draft saved.");
      await load();
      return undefined;
    } catch (problem) {
      return problem instanceof PromotionRequestError ? problem.message : "The promotion could not be saved. Try again.";
    }
  }

  if (editing !== undefined) {
    return <PromotionBuilder promotion={editing ?? undefined} onCancel={() => setEditing(undefined)} onSave={save} />;
  }

  return <>
    {notice ? <p className="qp-notice" role="status">{notice}</p> : null}
    <PromotionDashboard
      filter={filter}
      items={items}
      state={state}
      busyId={busyId}
      onFilter={(next) => { setFilter(next); setNotice(""); }}
      onCreate={() => setEditing(null)}
      onEdit={(promotion) => setEditing(promotion)}
      onAction={(promotion, action) => { void lifecycle(promotion, action); }}
      onArchive={setArchiveTarget}
      onRetry={() => setReloadKey((value) => value + 1)}
    />
    {archiveTarget ? <AccessibleDialog labelledBy="qp-archive-title" onClose={() => setArchiveTarget(undefined)} className="qp-archive-dialog">
      <h2 id="qp-archive-title">Archive {archiveTarget.name}?</h2>
      <p>Guests will no longer receive this promotion. Its revision history remains available.</p>
      <div className="qp-dialog-actions"><button type="button" className="qp-button qp-button--quiet" onClick={() => setArchiveTarget(undefined)}>Keep promotion</button><button type="button" className="qp-button qp-button--danger" onClick={() => { const target = archiveTarget; setArchiveTarget(undefined); void lifecycle(target, "archive"); }}>Archive promotion</button></div>
    </AccessibleDialog> : null}
  </>;
}
