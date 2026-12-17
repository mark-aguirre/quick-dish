"use client";

import Link from "next/link";
import { Button, Money } from "@quickdish/ui";
import { shareDiscountNote, shareStatusLabel } from "./tab-view";
import type { TabShare } from "./tab-schema";

interface ShareCardProps {
  share: TabShare;
  scene: string;
  tabId: string;
  busy: boolean;
  onPay(share: TabShare): void;
}

/** One payer's part of the bill: what they owe, which discount they were given, and the way to pay it. */
export function ShareCard({ share, scene, tabId, busy, onPay }: Readonly<ShareCardProps>) {
  const discount = shareDiscountNote(share);
  const awaitingReview = share.statutoryClaim?.status === "PENDING";
  const payable = share.status === "PLANNED" || share.status === "PAYING";

  return (
    <li className="cm-share" data-status={share.status} data-testid="tab-share">
      <div className="cm-share__copy">
        <p className="cm-share__label">{share.label}</p>
        <p className="cm-share__status">{shareStatusLabel(share.status)}</p>
        {discount ? <p className="cm-share__detail">{discount}</p> : null}
        {share.statutoryClaim ? (
          <p className="cm-share__detail">
            {share.statutoryClaim.status === "REJECTED"
              ? "The restaurant could not verify this ID."
              : awaitingReview
                ? "Waiting for the restaurant to check the ID."
                : "The restaurant verified this ID."}
          </p>
        ) : null}
      </div>
      <Money centavos={share.amountDueCentavos} className="cm-share__amount" />
      {share.status === "PAID" && share.receiptAvailable ? (
        <Link className="qd-button qd-button--secondary qd-focusable cm-share__action" href={`/t/${scene}/tab/${tabId}/shares/${share.id}/receipt`} prefetch={false}>
          View receipt
        </Link>
      ) : payable ? (
        <Button className="cm-share__action" disabled={busy || awaitingReview} onClick={() => onPay(share)}>
          {awaitingReview ? "Waiting for review" : "Pay this share"}
        </Button>
      ) : null}
    </li>
  );
}
