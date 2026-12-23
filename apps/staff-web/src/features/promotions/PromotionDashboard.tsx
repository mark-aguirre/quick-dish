"use client";

import { useDemoControlProps } from "../shared/demo";
import type { Promotion, PromotionStatus } from "./promotion-schemas";

const FILTERS: readonly { value: PromotionStatus; label: string }[] = [
  { value: "ACTIVE", label: "Active" },
  { value: "SCHEDULED", label: "Scheduled" },
  { value: "DRAFT", label: "Draft" },
  { value: "PAUSED", label: "Paused" },
  { value: "ENDED", label: "Ended" },
];

type Props = {
  filter: PromotionStatus;
  items: Promotion[];
  state: "loading" | "ready" | "error";
  busyId?: string;
  hasMore: boolean;
  loadingMore: boolean;
  onFilter: (filter: PromotionStatus) => void;
  onCreate: () => void;
  onEdit: (promotion: Promotion) => void;
  onAction: (promotion: Promotion, action: "publish" | "pause" | "resume") => void;
  onArchive: (promotion: Promotion) => void;
  onViewResults: (promotion: Promotion) => void;
  onLoadMore: () => void;
  onRetry: () => void;
};

function statusLabel(status: PromotionStatus): string {
  return status === "LIMIT_REACHED" ? "Limit reached" : status[0] + status.slice(1).toLowerCase();
}

function pesoLabel(centavos: number): string {
  return `₱${(centavos / 100).toLocaleString("en-PH", { minimumFractionDigits: 2 })}`;
}

function usedLabel(promotion: Promotion): string {
  const paid = promotion.usage.redemptions.toLocaleString("en-PH");
  const limit = promotion.usageLimits.maximumRedemptions;
  return limit == null ? paid : `${paid} of ${limit.toLocaleString("en-PH")}`;
}

function costLabel(promotion: Promotion): string {
  const spent = pesoLabel(promotion.usage.discountCentavos);
  const budget = promotion.usageLimits.maximumBudgetCentavos;
  return budget == null ? `${spent} given` : `${spent} of ${pesoLabel(budget)}`;
}

function offerLabel(promotion: Promotion): string {
  const reward = promotion.reward;
  if (promotion.type === "PERCENTAGE") return `${(reward.percentageBasisPoints ?? 0) / 100}% off`;
  if (promotion.type === "FIXED_AMOUNT") return `${pesoLabel(reward.fixedDiscountCentavos ?? 0)} off`;
  if (promotion.type === "BUNDLE") return `Bundle for ${pesoLabel(reward.bundlePriceCentavos ?? 0)}`;
  if (promotion.type === "BUY_X_GET_Y") {
    const buy = reward.buyQuantity ?? 1;
    const get = reward.rewardQuantity ?? 1;
    const rate = (reward.rewardDiscountBasisPoints ?? 10000) / 100;
    return rate === 100 ? `Buy ${buy} get ${get} free` : `Buy ${buy} get ${get} at ${rate}% off`;
  }
  const quantity = reward.rewardQuantity ?? 1;
  return quantity === 1 ? "Free item" : `${quantity} free items`;
}

const DAY_ORDER = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"] as const;
const DAY_LABELS: Record<(typeof DAY_ORDER)[number], string> = {
  MONDAY: "Mon",
  TUESDAY: "Tue",
  WEDNESDAY: "Wed",
  THURSDAY: "Thu",
  FRIDAY: "Fri",
  SATURDAY: "Sat",
  SUNDAY: "Sun",
};

function overallScheduleLabel(promotion: Promotion): string {
  const format = new Intl.DateTimeFormat("en-PH", {
    timeZone: "Asia/Manila",
    month: "short",
    day: "numeric",
    year: "numeric",
    hour: "numeric",
    minute: "2-digit",
  });
  return `${format.format(new Date(promotion.startsAt))} – ${format.format(new Date(promotion.endsAt))}`;
}

function localTimeLabel(value: string): string {
  const [hour = 0, minute = 0, second = 0] = value.split(":").map(Number);
  return new Intl.DateTimeFormat("en-PH", {
    timeZone: "UTC",
    hour: "numeric",
    minute: "2-digit",
    ...(second === 0 ? {} : { second: "2-digit" as const }),
  }).format(new Date(Date.UTC(2026, 0, 1, hour, minute, second)));
}

function dayGroupLabel(days: string[]): string {
  const ordered = DAY_ORDER.filter((day) => days.includes(day));
  if (ordered.length === 7) return "Daily";
  if (ordered.join(",") === DAY_ORDER.slice(0, 5).join(",")) return "Mon–Fri";
  if (ordered.join(",") === DAY_ORDER.slice(5).join(",")) return "Weekend";
  return ordered.map((day) => DAY_LABELS[day]).join(", ");
}

function recurringScheduleLabel(promotion: Promotion): string {
  const groups = new Map<string, { startsAt: string; endsAt: string; days: string[] }>();
  for (const schedule of promotion.schedules) {
    const key = `${schedule.startsAt}|${schedule.endsAt}`;
    const group = groups.get(key) ?? { startsAt: schedule.startsAt, endsAt: schedule.endsAt, days: [] };
    group.days.push(schedule.dayOfWeek);
    groups.set(key, group);
  }
  return [...groups.values()].map(({ startsAt, endsAt, days }) =>
    `${dayGroupLabel(days)}, ${localTimeLabel(startsAt)}–${localTimeLabel(endsAt)}`
  ).join("; ");
}

function scheduleLabel(promotion: Promotion): string {
  const overall = overallScheduleLabel(promotion);
  return promotion.schedules.length === 0 ? overall : `${overall} · ${recurringScheduleLabel(promotion)}`;
}

function draftNote(promotion: Promotion): string {
  return promotion.lifecycle === "PAUSED"
    ? `Unpublished edits. Revision ${promotion.publishedRevision} is the published version, paused for diners.`
    : `Unpublished edits. Diners keep published revision ${promotion.publishedRevision} until you publish changes.`;
}

export function PromotionDashboard({ filter, items, state, busyId, hasMore, loadingMore, onFilter, onCreate, onEdit, onAction, onArchive, onViewResults, onLoadMore, onRetry }: Props) {
  const demo = useDemoControlProps();
  return <section className="qp-dashboard" aria-labelledby="qp-title">
    <header className="qp-header"><div><h1 id="qp-title" className="qd-title-accent">Promotions</h1><p>Plan restaurant offers without changing statutory discount rules.</p></div><button type="button" className="qp-button qp-button--primary" {...demo} onClick={onCreate}>Create promotion</button></header>
    <div className="qp-filters" role="group" aria-label="Filter promotions">{FILTERS.map(({ value, label }) => <button type="button" key={value} aria-pressed={filter === value} onClick={() => onFilter(value)}>{label}</button>)}</div>
    {state === "loading" ? <p className="qp-state" role="status">Loading promotions…</p> : null}
    {state === "error" ? <section className="qp-state" role="alert"><h2>Promotions could not load</h2><p>Check the connection and try again.</p><button type="button" className="qp-button qp-button--quiet" onClick={onRetry}>Try again</button></section> : null}
    {state === "ready" && items.length === 0 ? <section className="qp-state qp-empty"><div aria-hidden="true">%</div><h2>No promotions yet</h2><p>Create an offer or choose another status to find an existing campaign.</p></section> : null}
    {state === "ready" && items.length > 0 ? <>
      <div className="qp-promotion-list" aria-label={`${statusLabel(filter)} promotions`}>
        <div className="qp-promotion-list__head" aria-hidden="true"><span>Promotion</span><span>Offer</span><span>Schedule</span><span>Used</span><span>Status</span><span>Actions</span></div>
        <ul>{items.map((promotion) => {
          const busy = busyId === promotion.id;
          const archived = promotion.lifecycle === "ARCHIVED";
          // Name, code, offer, and schedule come from the current revision, while the status
          // reflects the published one, so unpublished edits must not read as the live campaign.
          const hasDraftChanges = (promotion.lifecycle === "PUBLISHED" || promotion.lifecycle === "PAUSED")
            && promotion.currentRevision !== promotion.publishedRevision;
          const draftMark = hasDraftChanges ? <span className="qp-unpublished">Unpublished</span> : null;
          // A campaign whose limit is used up cannot reach a diner, so it is not offered for publishing or resuming.
          const limitReached = promotion.status === "LIMIT_REACHED";
          return <li key={promotion.id}>
            <div className="qp-promotion__name"><strong>{promotion.name}</strong>{draftMark}<small>{promotion.activation === "PROMO_CODE" ? `Code ${promotion.code}` : "Automatic"}</small>{hasDraftChanges ? <small className="qp-unpublished-note">{draftNote(promotion)}</small> : null}</div>
            <span data-label="Offer">{offerLabel(promotion)}{draftMark}</span>
            <span data-label="Schedule">{scheduleLabel(promotion)}{draftMark}</span>
            <span className="qp-usage" data-label="Used">{usedLabel(promotion)}<small>{costLabel(promotion)}</small>{promotion.usage.reservedRedemptions > 0 ? <small>{promotion.usage.reservedRedemptions.toLocaleString("en-PH")} on hold while guests pay</small> : null}</span>
            <span data-label="Status"><strong className={`qp-status qp-status--${promotion.status.toLowerCase()}`}>{statusLabel(promotion.status)}</strong></span>
            <div className="qp-promotion__actions">
              {/* Results exist only once diners could order under a published revision, so a draft has nothing to show. */}
              {promotion.publishedRevision != null ? <button type="button" disabled={busy} aria-label={`Results for ${promotion.name}`} onClick={() => onViewResults(promotion)}>Results</button> : null}
              {archived ? <span className="qp-read-only">Archived</span> : <>
                <button type="button" disabled={busy} {...demo} aria-label={`Edit ${promotion.name}`} onClick={() => onEdit(promotion)}>Edit</button>
                {promotion.lifecycle === "DRAFT" ? <button type="button" disabled={busy || limitReached} {...demo} aria-label={`Publish ${promotion.name}`} onClick={() => onAction(promotion, "publish")}>Publish</button> : null}
                {hasDraftChanges ? <button type="button" disabled={busy || limitReached} {...demo} aria-label={`Publish changes to ${promotion.name}`} onClick={() => onAction(promotion, "publish")}>Publish changes</button> : null}
                {promotion.lifecycle === "PUBLISHED" ? <button type="button" disabled={busy} {...demo} aria-label={`Pause ${promotion.name}`} onClick={() => onAction(promotion, "pause")}>Pause</button> : null}
                {promotion.lifecycle === "PAUSED" ? <button type="button" disabled={busy || limitReached} {...demo} aria-label={`Resume ${promotion.name}`} onClick={() => onAction(promotion, "resume")}>Resume</button> : null}
                <button type="button" disabled={busy} className="qp-action--danger" {...demo} aria-label={`Archive ${promotion.name}`} onClick={() => onArchive(promotion)}>Archive</button>
                {limitReached ? <small className="qp-limit-note">Raise the limit to run this promotion again.</small> : null}
              </>}
            </div>
          </li>;
        })}</ul>
      </div>
      {hasMore ? <button type="button" className="qp-button qp-button--quiet qp-load-more" disabled={loadingMore} onClick={onLoadMore}>{loadingMore ? "Loading more…" : "Load more promotions"}</button> : null}
    </> : null}
  </section>;
}
