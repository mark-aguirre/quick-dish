"use client";

import type { components } from "@quickdish/api-client";
import { useEffect, useState } from "react";
import { tablePageSchema, categoryPageSchema, productPageSchema } from "../shared/admin-schemas";
import { adminRequest } from "../shared/admin-api";
import { useDemoControlProps } from "../shared/demo";
import { CombinationSection } from "./CombinationSection";
import { ComplianceSection } from "./ComplianceSection";
import { ConditionsSection } from "./ConditionsSection";
import { LimitsSection } from "./LimitsSection";
import { OfferSection } from "./OfferSection";
import { ReviewSection } from "./ReviewSection";
import { ScheduleSection } from "./ScheduleSection";
import { TargetingSection } from "./TargetingSection";
import { buildPromotionPayload, DraftValidationError, initialPromotionDraft } from "./promotion-form";
import type { PromotionDraft, PromotionUpsertPayload } from "./promotion-form";
import type { Promotion } from "./promotion-schemas";

type Category = components["schemas"]["Category"];
type Product = components["schemas"]["Product"];
type Table = components["schemas"]["Table"];
type Props = {
  promotion?: Promotion;
  initialError?: string;
  onCancel: () => void;
  onSave: (payload: PromotionUpsertPayload) => Promise<string | undefined>;
};

type Page<T> = { items: T[]; totalPages: number };

async function loadAllPages<T>(loadPage: (page: number) => Promise<Page<T>>): Promise<T[]> {
  const first = await loadPage(0);
  if (first.totalPages <= 1) return first.items;
  const remaining = await Promise.all(Array.from({ length: first.totalPages - 1 }, (_, index) => loadPage(index + 1)));
  return [first, ...remaining].flatMap((page) => page.items);
}

export function PromotionBuilder({ promotion, initialError, onCancel, onSave }: Props) {
  const demo = useDemoControlProps();
  const [draft, setDraft] = useState<PromotionDraft>(() => initialPromotionDraft(promotion));
  const recoveredNotice = promotion?.lifecycle === "DRAFT";
  const [categories, setCategories] = useState<Category[]>([]);
  const [products, setProducts] = useState<Product[]>([]);
  const [tables, setTables] = useState<Table[]>([]);
  const [targetState, setTargetState] = useState<"loading" | "ready" | "error">("loading");
  const [error, setError] = useState(initialError ?? "");
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    let active = true;
    void Promise.all([
      loadAllPages((page) => adminRequest(`/api/catalog/categories?page=${page}&size=100`, categoryPageSchema)),
      loadAllPages((page) => adminRequest(`/api/catalog/products?page=${page}&size=100`, productPageSchema)),
      loadAllPages((page) => adminRequest(`/api/tables/list?page=${page}&size=100`, tablePageSchema)),
    ]).then(([loadedCategories, loadedProducts, loadedTables]) => {
      if (!active) return;
      setCategories(loadedCategories);
      setProducts(loadedProducts);
      setTables(loadedTables);
      setTargetState("ready");
    }).catch(() => { if (active) setTargetState("error"); });
    return () => { active = false; };
  }, []);

  function update(patch: Partial<PromotionDraft>) {
    setDraft((current) => ({ ...current, ...patch }));
    setError("");
  }

  async function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError("");
    let payload: PromotionUpsertPayload;
    try {
      payload = buildPromotionPayload(draft, promotion);
    } catch (problem) {
      setError(problem instanceof DraftValidationError ? problem.message : "Review the promotion details and try again.");
      return;
    }
    setSaving(true);
    const serverError = await onSave(payload);
    setSaving(false);
    if (serverError) {
      setError(serverError);
      return;
    }
  }

  return <section className="qp-builder" aria-labelledby="qp-builder-title">
    <header className="qp-builder__header"><div><p>Promotion builder</p><h2 id="qp-builder-title">{promotion ? `Edit ${promotion.name}` : "Create promotion"}</h2></div><button type="button" className="qp-button qp-button--quiet" onClick={onCancel}>Close builder</button></header>
    {recoveredNotice ? <p className="qp-notice" role="status">Recovered your saved promotion draft.</p> : null}
    {error ? <p className="qp-alert" role="alert">{error}</p> : null}
    <form className="qp-builder__form" onSubmit={(event) => void submit(event)} noValidate>
      <OfferSection draft={draft} update={update} products={products} categories={categories} state={targetState} />
      <ConditionsSection draft={draft} update={update} />
      <TargetingSection draft={draft} update={update} categories={categories} products={products} tables={tables} state={targetState} />
      <ScheduleSection draft={draft} update={update} />
      <LimitsSection draft={draft} update={update} />
      <CombinationSection draft={draft} update={update} />
      <ComplianceSection draft={draft} update={update} />
      <ReviewSection draft={draft} />
      <div className="qp-builder__actions"><button type="button" className="qp-button qp-button--quiet" onClick={onCancel}>Cancel</button><button type="submit" className="qp-button qp-button--primary" disabled={saving} {...demo}>{saving ? "Saving…" : promotion ? "Save changes" : "Save draft"}</button></div>
    </form>
  </section>;
}
