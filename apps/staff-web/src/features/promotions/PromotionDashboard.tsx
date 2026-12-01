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
  onLoadMore: () => void;
  onRetry: () => void;
};

function statusLabel(status: PromotionStatus): string {
  return status === "LIMIT_REACHED" ? "Limit reached" : status[0] + status.slice(1).toLowerCase();
}

function offerLabel(promotion: Promotion): string {
  return promotion.type === "PERCENTAGE"
    ? `${(promotion.reward.percentageBasisPoints ?? 0) / 100}% off`
    : `₱${((promotion.reward.fixedDiscountCentavos ?? 0) / 100).toLocaleString("en-PH", { minimumFractionDigits: 2 })} off`;
}

function scheduleLabel(promotion: Promotion): string {
  const format = new Intl.DateTimeFormat("en-PH", { timeZone: "Asia/Manila", month: "short", day: "numeric", year: "numeric" });
  return `${format.format(new Date(promotion.startsAt))} – ${format.format(new Date(promotion.endsAt))}`;
}

export function PromotionDashboard({ filter, items, state, busyId, hasMore, loadingMore, onFilter, onCreate, onEdit, onAction, onArchive, onLoadMore, onRetry }: Props) {
  return <section className="qp-dashboard" aria-labelledby="qp-title">
    <header className="qp-header"><div><h1 id="qp-title" className="qd-title-accent">Promotions</h1><p>Plan restaurant offers without changing statutory discount rules.</p></div><button type="button" className="qp-button qp-button--primary" onClick={onCreate}>Create promotion</button></header>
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
          const hasDraftChanges = promotion.currentRevision !== promotion.publishedRevision;
          return <li key={promotion.id}>
            <div className="qp-promotion__name"><strong>{promotion.name}</strong><small>{promotion.activation === "PROMO_CODE" ? `Code ${promotion.code}` : "Automatic"}</small></div>
            <span data-label="Offer">{offerLabel(promotion)}</span>
            <span data-label="Schedule">{scheduleLabel(promotion)}</span>
            <span data-label="Used">{promotion.usage.redemptions.toLocaleString("en-PH")}</span>
            <span data-label="Status"><strong className={`qp-status qp-status--${promotion.status.toLowerCase()}`}>{statusLabel(promotion.status)}</strong></span>
            <div className="qp-promotion__actions">
              {archived ? <span className="qp-read-only">Archived</span> : <>
                <button type="button" disabled={busy} aria-label={`Edit ${promotion.name}`} onClick={() => onEdit(promotion)}>Edit</button>
                {promotion.lifecycle === "DRAFT" ? <button type="button" disabled={busy} aria-label={`Publish ${promotion.name}`} onClick={() => onAction(promotion, "publish")}>Publish</button> : null}
                {promotion.lifecycle !== "DRAFT" && hasDraftChanges ? <button type="button" disabled={busy} aria-label={`Publish changes to ${promotion.name}`} onClick={() => onAction(promotion, "publish")}>Publish changes</button> : null}
                {promotion.lifecycle === "PUBLISHED" ? <button type="button" disabled={busy} aria-label={`Pause ${promotion.name}`} onClick={() => onAction(promotion, "pause")}>Pause</button> : null}
                {promotion.lifecycle === "PAUSED" ? <button type="button" disabled={busy} aria-label={`Resume ${promotion.name}`} onClick={() => onAction(promotion, "resume")}>Resume</button> : null}
                <button type="button" disabled={busy} className="qp-action--danger" aria-label={`Archive ${promotion.name}`} onClick={() => onArchive(promotion)}>Archive</button>
              </>}
            </div>
          </li>;
        })}</ul>
      </div>
      {hasMore ? <button type="button" className="qp-button qp-button--quiet qp-load-more" disabled={loadingMore} onClick={onLoadMore}>{loadingMore ? "Loading more…" : "Load more promotions"}</button> : null}
    </> : null}
  </section>;
}
