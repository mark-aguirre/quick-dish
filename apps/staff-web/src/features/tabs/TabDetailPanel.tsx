"use client";

import { X } from "lucide-react";
import { StaffStatusBadge } from "../../components/StaffStatusBadge";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { useDemoControlProps } from "../shared/demo";
import { formatManilaDateTime, formatPhp } from "../shared/format";
import {
  balanceCentavos,
  canAddRound,
  canPrepareBill,
  canRefundShare,
  canTakeCashForShare,
  canVoidShare,
  closeReasonLabel,
  shareStatusLabel,
  splitModeLabel,
  statutoryDiscountCentavos,
  tabStatusLabel,
} from "./tabs-view";
import type { StaffTabDetail, StaffTabShare } from "./tabs-view";

interface TabDetailPanelProps {
  detail: StaffTabDetail;
  busy: boolean;
  onClose(): void;
  onCloseTab(): void;
  onMoveTab(): void;
  onPrepareBill(): void;
  onVoidShare(share: StaffTabShare): void;
  onTakeCash(share: StaffTabShare): void;
  onRefundShare(share: StaffTabShare): void;
  onViewReceipt(share: StaffTabShare): void;
  /**
   * What each share still owes, by share id, for the shares the caller has read a settlement for. A share
   * settled by one tender owes either all of its amount or none of it, so it is absent and the amount beside it
   * is the whole story; a share part-paid across several tenders is the only one that needs a balance of its own.
   */
  shareBalances?: Readonly<Record<string, number>>;
}

/**
 * What one share still owes, when that is not simply its whole amount. A share nobody has part-paid says nothing
 * here: the amount beside it already is its balance, and repeating it would read as a second figure.
 */
function shareRemaining(balances: Readonly<Record<string, number>> | undefined, share: StaffTabShare): number | undefined {
  const remaining = balances?.[share.id];
  if (remaining === undefined || remaining === share.amountDueCentavos || remaining === 0) return undefined;
  return remaining;
}

/** One tab in full: what it owes, the rounds the kitchen has, and the shares the money hangs off. */
export function TabDetailPanel({ detail, busy, onClose, onCloseTab, onMoveTab, onPrepareBill, onVoidShare, onTakeCash, onRefundShare, onViewReceipt, shareBalances }: Readonly<TabDetailPanelProps>) {
  const demo = useDemoControlProps();
  const balance = balanceCentavos(detail);
  const statutory = statutoryDiscountCentavos(detail);
  const closed = detail.status === "CLOSED";

  return (
    <AccessibleDialog className="qtb-detail" labelledBy="tab-detail-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="tab-detail-title">Tab {detail.tabNumber}</h2>
          <p className="qo-detail__eyebrow">
            {detail.tableLabel} · {tabStatusLabel(detail.status)}
            {detail.closedReason ? ` · ${closeReasonLabel(detail.closedReason)}` : ""}
          </p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {detail.flaggedAt ? (
          <p className="qtb-flag" role="status">No activity since {formatManilaDateTime(detail.flaggedAt)}. The food was served, so the money is owed; close the tab when you know what happened.</p>
        ) : null}

        <dl className="qtb-figures">
          <div><dt>Opened</dt><dd>{formatManilaDateTime(detail.openedAt)}</dd></div>
          <div><dt>Rounds</dt><dd>{detail.roundCount}</dd></div>
          <div><dt>Food and drink</dt><dd className="qo-money" data-testid="tab-gross">{formatPhp(detail.grossCentavos)}</dd></div>
          {detail.merchantDiscountCentavos > 0 ? (
            <div><dt>Restaurant discount</dt><dd className="qo-money" data-testid="tab-merchant-discount">-{formatPhp(detail.merchantDiscountCentavos)}</dd></div>
          ) : null}
          {statutory > 0 ? (
            <div><dt>Senior or PWD discount</dt><dd className="qo-money" data-testid="tab-statutory-discount">-{formatPhp(statutory)}</dd></div>
          ) : null}
          {detail.serviceChargeCentavos > 0 ? (
            <div><dt>Service charge</dt><dd className="qo-money">{formatPhp(detail.serviceChargeCentavos)}</dd></div>
          ) : null}
          <div><dt>Amount due</dt><dd className="qo-money" data-testid="tab-amount-due">{formatPhp(detail.amountDueCentavos)}</dd></div>
          <div><dt>Paid</dt><dd className="qo-money">{formatPhp(detail.paidCentavos)}</dd></div>
          <div><dt>{closed ? "Unpaid" : "Balance"}</dt><dd className="qo-money" data-testid="tab-balance">{formatPhp(balance)}</dd></div>
        </dl>

        <section aria-labelledby="tab-rounds-title">
          <h3 id="tab-rounds-title">Rounds</h3>
          <ul className="qtb-rounds">
            {detail.rounds.map((round) => (
              <li key={round.orderId} data-status={round.status} data-testid="tab-round">
                <span className="qtb-rounds__name">Round {round.roundSequence}</span>
                <span>{round.orderNumber}</span>
                <span>{round.chairLabel ?? "—"}</span>
                <span>{formatManilaDateTime(round.placedAt)}</span>
                <StaffStatusBadge status={round.status} label="Round status" />
                <span className="qo-money">{round.status === "CANCELLED" ? "Not on the bill" : formatPhp(round.netCentavos)}</span>
              </li>
            ))}
          </ul>
        </section>

        <section aria-labelledby="tab-shares-title">
          <h3 id="tab-shares-title">Shares</h3>
          {detail.split === null ? (
            <p className="qtb-hint">This table has not asked for the bill yet.</p>
          ) : (
            <>
              <p className="qtb-hint">{splitModeLabel(detail.split.mode)} · {detail.split.shareCount} {detail.split.shareCount === 1 ? "share" : "shares"}</p>
              <ul className="qtb-shares">
                {detail.shares.map((share) => (
                  <li key={share.id} data-status={share.status}>
                    <div>
                      <p className="qtb-shares__label">{share.label}</p>
                      <p className="qtb-hint">{shareStatusLabel(share.status)}{share.receiptNumber ? ` · Receipt ${share.receiptNumber}` : ""}</p>
                      {share.statutoryClaim ? <p className="qtb-hint">{share.statutoryClaim.type === "SENIOR_CITIZEN" ? "Senior Citizen" : "PWD"} claim · {share.statutoryClaim.status.toLowerCase()}</p> : null}
                      {shareRemaining(shareBalances, share) === undefined ? null : (
                        <p className="qtb-hint" data-testid="share-balance">{formatPhp(shareRemaining(shareBalances, share)!)} still to pay</p>
                      )}
                    </div>
                    <span className="qo-money">{formatPhp(share.amountDueCentavos)}</span>
                    <span className="qtb-shares__actions">
                      {canTakeCashForShare(share) ? (
                        <button className="qst-button qst-button--primary" type="button" disabled={busy} {...demo} data-testid="share-take-cash" onClick={() => onTakeCash(share)}>Take cash</button>
                      ) : null}
                      {canVoidShare(share) ? (
                        <button className="qst-button" type="button" disabled={busy} {...demo} onClick={() => onVoidShare(share)}>Void share</button>
                      ) : null}
                      {canRefundShare(share) ? (
                        <>
                          <button className="qst-button" type="button" disabled={busy} {...demo} onClick={() => onRefundShare(share)}>Refund share</button>
                          {share.receiptAvailable ? (
                            <button className="qst-button" type="button" disabled={busy} onClick={() => onViewReceipt(share)}>View receipt</button>
                          ) : null}
                        </>
                      ) : null}
                    </span>
                  </li>
                ))}
              </ul>
            </>
          )}
        </section>

        {closed ? null : (
          <div className="qtb-detail__actions">
            {canAddRound(detail) ? (
              <a className="qst-button" href={`/order-entry?tab=${detail.id}`} data-testid="tab-add-items">Add items</a>
            ) : null}
            {canPrepareBill(detail) ? (
              <button className="qst-button" type="button" disabled={busy} {...demo} data-testid="tab-prepare-bill" onClick={onPrepareBill}>Prepare bill</button>
            ) : null}
            <button className="qst-button" type="button" disabled={busy} {...demo} onClick={onMoveTab}>Move tab</button>
            <button className="qst-button qst-button--primary" type="button" disabled={busy} {...demo} onClick={onCloseTab}>Close tab</button>
          </div>
        )}
      </div>
    </AccessibleDialog>
  );
}
