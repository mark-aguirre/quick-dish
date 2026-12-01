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
  const [nextPage, setNextPage] = useState(0);
  const [hasMore, setHasMore] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [editing, setEditing] = useState<Promotion | null | undefined>();
  const [builderError, setBuilderError] = useState("");
  const [archiveTarget, setArchiveTarget] = useState<Promotion>();
  const [busyId, setBusyId] = useState<string>();
  const [notice, setNotice] = useState("");
  const [reloadKey, setReloadKey] = useState(0);

  const load = useCallback(async (pageNumber = 0, append = false) => {
    if (append) setLoadingMore(true);
    else setState("loading");
    try {
      const page = await promotionRequest(`/api/promotions/list?status=${filter}&page=${pageNumber}&size=50`, promotionPageSchema);
      setItems((current) => append ? [...current, ...page.items] : page.items);
      setNextPage(page.page + 1);
      setHasMore(page.page + 1 < page.totalPages);
      setState("ready");
    } catch {
      setState("error");
    } finally {
      if (append) setLoadingMore(false);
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
    const current = editing;
    const path = current ? `/api/promotions/${current.id}` : "/api/promotions/create";
    try {
      await promotionRequest(path, promotionSchema, { method: current ? "PUT" : "POST", body: JSON.stringify(payload) });
      setBuilderError("");
      setEditing(undefined);
      setNotice(current ? "Promotion changes saved." : "Promotion draft saved.");
      await load();
      return undefined;
    } catch (problem) {
      if (current && problem instanceof PromotionRequestError && problem.status === 409) {
        try {
          const latest = await promotionRequest(`/api/promotions/${current.id}`, promotionSchema);
          setBuilderError("This promotion changed since you opened it. The latest version has been loaded, and your unsaved changes were not saved.");
          setEditing(latest);
          return undefined;
        } catch {
          return "This promotion changed since you opened it, but the latest version could not load. Close the builder and try again.";
        }
      }
      return problem instanceof PromotionRequestError ? problem.message : "The promotion could not be saved. Try again.";
    }
  }

  if (editing !== undefined) {
    return <PromotionBuilder key={editing ? `${editing.id}:${editing.version}` : "new"} promotion={editing ?? undefined} initialError={builderError} onCancel={() => { setBuilderError(""); setEditing(undefined); }} onSave={save} />;
  }

  return <>
    {notice ? <p className="qp-notice" role="status">{notice}</p> : null}
    <PromotionDashboard
      filter={filter}
      items={items}
      state={state}
      busyId={busyId}
      hasMore={hasMore}
      loadingMore={loadingMore}
      onFilter={(next) => { setFilter(next); setNotice(""); }}
      onCreate={() => { setBuilderError(""); setEditing(null); }}
      onEdit={(promotion) => { setBuilderError(""); setEditing(promotion); }}
      onAction={(promotion, action) => { void lifecycle(promotion, action); }}
      onArchive={setArchiveTarget}
      onLoadMore={() => { void load(nextPage, true); }}
      onRetry={() => setReloadKey((value) => value + 1)}
    />
    {archiveTarget ? <AccessibleDialog labelledBy="qp-archive-title" onClose={() => setArchiveTarget(undefined)} className="qp-archive-dialog">
      <h2 id="qp-archive-title">Archive {archiveTarget.name}?</h2>
      <p>Guests will no longer receive this promotion. Its revision history remains available.</p>
      <div className="qp-dialog-actions"><button type="button" className="qp-button qp-button--quiet" onClick={() => setArchiveTarget(undefined)}>Keep promotion</button><button type="button" className="qp-button qp-button--danger" onClick={() => { const target = archiveTarget; setArchiveTarget(undefined); void lifecycle(target, "archive"); }}>Archive promotion</button></div>
    </AccessibleDialog> : null}
  </>;
}
