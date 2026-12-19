"use client";

import { useState } from "react";
import { Button, Money } from "@quickdish/ui";
import Link from "next/link";
import { MinusIcon, PlusIcon } from "../../components/icons";
import { Sheet } from "../../components/Sheet";
import { consentLabel, consentSummary, privacyNoticePath } from "../../lib/privacy-notice";
import { newClientRequestId } from "../checkout/checkout-request";
import type { PublicPrivacyNotice } from "../menu/menu-model";
import type { CreateSplitRequest } from "./tab-request";
import { MAX_EVEN_SHARES, MIN_EVEN_SHARES } from "./tab-request";
import type { Tab } from "./tab-schema";
import { SPLIT_MODES, assignmentComplete, assignmentsFrom, liveUnits, roundLabel, seatLabels, splitModeHint, splitModeLabel } from "./tab-view";
import type { SplitMode } from "./tab-view";

interface SplitSheetProps {
  tab: Tab;
  /** The table this tab belongs to, so the notice opens on this scene's own page. */
  scene: string;
  /**
   * The restaurant's privacy notice. Null only when the menu it travels in could not be read, in which case
   * no claim is collected here: evidence taken without the notice the diner agreed to is evidence nobody
   * consented to give, and a staff member can still add the discount at the counter.
   */
  privacy: PublicPrivacyNotice | null;
  busy: boolean;
  /** The refusal the diners are reading, written by this app. */
  error?: string | undefined;
  onClose(): void;
  onCreate(body: CreateSplitRequest): void;
}

/**
 * How the table divides the bill: the whole bill, evenly by the number of people, by item, or by seat. Only the
 * server prices a split, so this sheet sends what was chosen and shows nothing but the tab's own running total
 * until the priced shares come back.
 *
 * A split by item names whole units, one share per unit, which is exactly what the server's assignment check
 * counts. A split by seat names nothing: the seats answer the assignment themselves, from the chair each round
 * was ordered from.
 */
export function SplitSheet({ tab, scene, privacy, busy, error, onClose, onCreate }: Readonly<SplitSheetProps>) {
  const [mode, setMode] = useState<SplitMode>("EVEN");
  const [shareCount, setShareCount] = useState(2);
  const [shareOf, setShareOf] = useState<Readonly<Record<string, number>>>({});
  const [claiming, setClaiming] = useState(false);
  const [claimType, setClaimType] = useState<"SENIOR_CITIZEN" | "PWD">("SENIOR_CITIZEN");
  const [claimShareIndex, setClaimShareIndex] = useState(0);
  const [customerName, setCustomerName] = useState("");
  const [idReference, setIdReference] = useState("");
  const [acknowledged, setAcknowledged] = useState(false);

  const units = liveUnits(tab);
  const seats = seatLabels(tab);
  // How many shares the diners are choosing between, and what each one is called while it has no price yet.
  const shareLabels = mode === "FULL"
    ? ["The whole bill"]
    : mode === "SEATS"
      ? seats
      : Array.from({ length: shareCount }, (_, index) => `Share ${index + 1} of ${shareCount}`);
  const shares = shareLabels.length;

  const itemsReady = mode !== "ITEMS" || assignmentComplete(units, shareOf, shareCount);
  const claimComplete = !claiming || (customerName.trim() !== "" && idReference.trim() !== "" && acknowledged && privacy !== null);
  const ready = itemsReady && claimComplete && claimShareIndex < shares && tab.amountDueCentavos > 0;
  const unassigned = units.filter((unit) => shareOf[unit.key] === undefined).length;

  function assign(key: string, shareIndex: number) {
    setShareOf((current) => ({ ...current, [key]: shareIndex }));
  }

  function setShares(next: number) {
    setShareCount(next);
    // A share that no longer exists cannot keep its units, and the claim cannot name it either.
    setShareOf((current) => Object.fromEntries(Object.entries(current).filter(([, index]) => index < next)));
    setClaimShareIndex((current) => Math.min(current, next - 1));
  }

  function confirm() {
    if (!ready || busy) return;
    onCreate({
      clientRequestId: newClientRequestId(),
      mode,
      ...(mode === "EVEN" ? { shareCount } : {}),
      ...(mode === "ITEMS" ? { assignments: assignmentsFrom(units, shareOf) } : {}),
      ...(claiming && privacy
        ? {
          statutoryClaim: {
            shareIndex: claimShareIndex,
            type: claimType,
            consent: { noticeVersion: privacy.noticeVersion, acknowledged: true },
            customerName: customerName.trim(),
            idType: claimType === "SENIOR_CITIZEN" ? "SENIOR_CITIZEN_ID" : "PWD_ID",
            idReference: idReference.trim(),
          },
        }
        : {}),
    });
  }

  return (
    <Sheet
      title="Split the bill"
      onClose={onClose}
      footer={
        <>
          <p className="cm-tab__sheet-total"><span>Bill total</span><Money centavos={tab.amountDueCentavos} /></p>
          <Button className="cm-tab__sheet-confirm" loading={busy} disabled={!ready || busy} onClick={confirm}>
            {busy ? "Splitting…" : "Split the bill"}
          </Button>
        </>
      }
    >
      <div className="cm-tab__sheet-content">
      {error ? <p className="cm-notice-card cm-notice-card--danger" role="alert">{error}</p> : null}

      <fieldset className="cm-tab__modes">
        <legend className="cm-tab__section-title">How to split</legend>
        {SPLIT_MODES.map((option) => (
          <label key={option} className="cm-tab__mode" data-selected={mode === option || undefined}>
            <input
              type="radio"
              name="tab-split-mode"
              value={option}
              checked={mode === option}
              disabled={busy || (option === "SEATS" && seats.length < 2)}
              onChange={() => setMode(option)}
            />
            <span className="cm-tab__mode-label">{splitModeLabel(option)}</span>
            <small>
              {option === "SEATS" && seats.length < 2
                ? "Everything on this tab was ordered from one seat."
                : splitModeHint(option)}
            </small>
          </label>
        ))}
      </fieldset>

      {mode === "EVEN" || mode === "ITEMS" ? (
        <div className="cm-tab__people">
          <p id="cm-tab-people-label" className="cm-tab__section-title">{mode === "EVEN" ? "How many people are splitting?" : "How many shares?"}</p>
          <div className="cm-stepper cm-tab__people-stepper" role="group" aria-labelledby="cm-tab-people-label">
            <button
              type="button"
              className="cm-stepper__button qd-focusable"
              aria-label="Remove a person"
              disabled={busy || shareCount <= MIN_EVEN_SHARES}
              onClick={() => setShares(Math.max(MIN_EVEN_SHARES, shareCount - 1))}
            >
              <MinusIcon />
            </button>
            <output className="cm-stepper__count" aria-live="polite">{shareCount}</output>
            <button
              type="button"
              className="cm-stepper__button qd-focusable"
              aria-label="Add a person"
              disabled={busy || shareCount >= MAX_EVEN_SHARES}
              onClick={() => setShares(Math.min(MAX_EVEN_SHARES, shareCount + 1))}
            >
              <PlusIcon />
            </button>
          </div>
          <p className="cm-tab__hint">
            {mode === "EVEN"
              ? "Each person pays their own share. The restaurant splits the total to the centavo."
              : "Give every dish to the person who ordered it. Every share must pay for something."}
          </p>
        </div>
      ) : null}

      {mode === "ITEMS" ? (
        <section className="cm-tab__assign" aria-labelledby="cm-tab-assign-title">
          <h3 id="cm-tab-assign-title" className="cm-tab__section-title">Who pays for what</h3>
          {unassigned > 0 ? (
            <p className="cm-tab__hint" role="status">{unassigned === 1 ? "1 item still needs a share." : `${unassigned} items still need a share.`}</p>
          ) : null}
          <ul className="cm-tab__units">
            {units.map((unit) => {
              const id = `tab-unit-${unit.key.replace(/[^a-z0-9]/gi, "-")}`;
              return (
                <li key={unit.key} className="cm-tab__unit">
                  <label htmlFor={id}>
                    <span className="cm-tab__unit-name">{unit.name}</span>
                    <span className="cm-tab__line-detail">
                      {roundLabel(unit)}{unit.chairLabel ? ` · ${unit.chairLabel}` : ""}{unit.unitCount > 1 ? ` · unit ${unit.unit} of ${unit.unitCount}` : ""}
                    </span>
                  </label>
                  <Money centavos={unit.unitAmountCentavos} className="cm-tab__line-amount" />
                  <select
                    id={id}
                    value={shareOf[unit.key] ?? ""}
                    disabled={busy}
                    onChange={(event) => assign(unit.key, Number(event.target.value))}
                  >
                    <option value="" disabled>Choose a share</option>
                    {shareLabels.map((label, index) => <option key={label} value={index}>{label}</option>)}
                  </select>
                </li>
              );
            })}
          </ul>
        </section>
      ) : null}

      {mode === "SEATS" ? (
        <p className="cm-tab__hint">
          Each seat pays for what was ordered from it: {seats.join(", ")}. Quantities exclude evenly split items.
        </p>
      ) : null}

      <section className="cm-tab__claim" aria-labelledby="cm-tab-claim-title">
        <h3 id="cm-tab-claim-title" className="cm-tab__section-title">Senior or PWD discount</h3>
        {privacy === null ? (
          <p className="cm-tab__hint">Ask a staff member to add a Senior Citizen or PWD discount to a share.</p>
        ) : (
        <label className="cm-tab__claim-toggle" data-selected={claiming || undefined}>
          <input type="checkbox" checked={claiming} disabled={busy} onChange={(event) => setClaiming(event.target.checked)} />
          <span>One of us claims a Senior Citizen or PWD discount</span>
        </label>
        )}
        {claiming && privacy ? (
          <div className="cm-tab__claim-fields">
            <fieldset className="cm-tab__claim-type">
              <legend>Discount type</legend>
              <label className="cm-tab__choice" data-selected={claimType === "SENIOR_CITIZEN" || undefined}>
                <input type="radio" name="tab-claim-type" checked={claimType === "SENIOR_CITIZEN"} disabled={busy} onChange={() => setClaimType("SENIOR_CITIZEN")} />
                <span>Senior Citizen</span>
              </label>
              <label className="cm-tab__choice" data-selected={claimType === "PWD" || undefined}>
                <input type="radio" name="tab-claim-type" checked={claimType === "PWD"} disabled={busy} onChange={() => setClaimType("PWD")} />
                <span>PWD</span>
              </label>
            </fieldset>
            <div className="cm-tab__field">
              <label htmlFor="tab-claim-share">Which share claims it</label>
              <select id="tab-claim-share" value={claimShareIndex} disabled={busy} onChange={(event) => setClaimShareIndex(Number(event.target.value))}>
                {shareLabels.map((label, index) => <option key={label} value={index}>{label}</option>)}
              </select>
            </div>
            <div className="cm-tab__field">
              <label htmlFor="tab-claim-name">Full name on ID</label>
              <input id="tab-claim-name" autoComplete="name" value={customerName} maxLength={120} disabled={busy} onChange={(event) => setCustomerName(event.target.value)} />
            </div>
            <div className="cm-tab__field">
              <label htmlFor="tab-claim-id">{claimType === "SENIOR_CITIZEN" ? "Senior Citizen ID number" : "PWD ID number"}</label>
              <input id="tab-claim-id" autoComplete="off" autoCapitalize="characters" value={idReference} maxLength={40} disabled={busy} onChange={(event) => setIdReference(event.target.value)} />
            </div>
            <p className="cm-tab__hint">The restaurant checks the ID before this share can be paid. The discount applies to that share only.</p>
            <div className="cm-consent">
              <p className="cm-consent__summary">{consentSummary(privacy)}</p>
              <Link className="cm-link qd-focusable" href={privacyNoticePath(scene)} prefetch={false} target="_blank" rel="noreferrer">Read the privacy notice</Link>
              <label className="cm-consent__check" htmlFor="tab-claim-consent">
                <input
                  id="tab-claim-consent"
                  type="checkbox"
                  required
                  checked={acknowledged}
                  disabled={busy}
                  onChange={(event) => setAcknowledged(event.target.checked)}
                />
                <span>{consentLabel(privacy)}</span>
              </label>
            </div>
          </div>
        ) : null}
      </section>
      </div>
    </Sheet>
  );
}
