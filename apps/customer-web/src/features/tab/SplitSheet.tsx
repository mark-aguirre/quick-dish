"use client";

import { useState } from "react";
import { Button, Money } from "@quickdish/ui";
import { MinusIcon, PlusIcon } from "../../components/icons";
import { Sheet } from "../../components/Sheet";
import { newClientRequestId } from "../checkout/checkout-request";
import type { CreateSplitRequest } from "./tab-request";
import { MAX_EVEN_SHARES, MIN_EVEN_SHARES } from "./tab-request";
import type { Tab } from "./tab-schema";
import { SPLIT_MODES, splitModeHint, splitModeLabel } from "./tab-view";
import type { SplitMode } from "./tab-view";

interface SplitSheetProps {
  tab: Tab;
  busy: boolean;
  /** The refusal the diners are reading, written by this app. */
  error?: string | undefined;
  onClose(): void;
  onCreate(body: CreateSplitRequest): void;
}

/**
 * How the table divides the bill. Only the server prices a split, so this sheet sends what was chosen and
 * shows nothing but the tab's own running total until the priced shares come back.
 *
 * Splitting by item or by seat is offered but not yet taken here: the contract's assignments name each unit
 * by its order item id, and the diner's copy of a round carries no line ids, so this app cannot say which
 * units belong to which share. Staff split those bills from the console.
 */
export function SplitSheet({ tab, busy, error, onClose, onCreate }: Readonly<SplitSheetProps>) {
  const [mode, setMode] = useState<SplitMode>("EVEN");
  const [shareCount, setShareCount] = useState(2);
  const [claiming, setClaiming] = useState(false);
  const [claimType, setClaimType] = useState<"SENIOR_CITIZEN" | "PWD">("SENIOR_CITIZEN");
  const [claimShareIndex, setClaimShareIndex] = useState(0);
  const [customerName, setCustomerName] = useState("");
  const [idReference, setIdReference] = useState("");

  const assignable = mode === "ITEMS" || mode === "SEATS";
  const shares = mode === "EVEN" ? shareCount : 1;
  const claimComplete = !claiming || (customerName.trim() !== "" && idReference.trim() !== "");
  const claimIndexValid = !claiming || claimShareIndex < shares;
  const ready = !assignable && claimComplete && claimIndexValid && tab.amountDueCentavos > 0;

  function confirm() {
    if (!ready || busy) return;
    onCreate({
      clientRequestId: newClientRequestId(),
      mode,
      ...(mode === "EVEN" ? { shareCount } : {}),
      ...(claiming
        ? {
          statutoryClaim: {
            shareIndex: claimShareIndex,
            type: claimType,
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
      {error ? <p className="cm-notice-card cm-notice-card--danger" role="alert">{error}</p> : null}

      <fieldset className="cm-tab__modes">
        <legend>How to split</legend>
        {SPLIT_MODES.map((option) => {
          const unavailable = option === "ITEMS" || option === "SEATS";
          return (
            <label key={option} className="cm-tab__mode" data-selected={mode === option || undefined}>
              <input
                type="radio"
                name="tab-split-mode"
                value={option}
                checked={mode === option}
                disabled={busy || unavailable}
                onChange={() => setMode(option)}
              />
              <span className="cm-tab__mode-label">{splitModeLabel(option)}</span>
              <small>{unavailable ? "Ask a staff member to split the bill this way." : splitModeHint(option)}</small>
            </label>
          );
        })}
      </fieldset>

      {mode === "EVEN" ? (
        <div className="cm-tab__people">
          <p id="cm-tab-people-label">How many people are splitting?</p>
          <div className="cm-stepper cm-tab__people-stepper" role="group" aria-labelledby="cm-tab-people-label">
            <button
              type="button"
              className="cm-stepper__button qd-focusable"
              aria-label="Remove a person"
              disabled={busy || shareCount <= MIN_EVEN_SHARES}
              onClick={() => setShareCount((count) => Math.max(MIN_EVEN_SHARES, count - 1))}
            >
              <MinusIcon />
            </button>
            <output className="cm-stepper__count" aria-live="polite">{shareCount}</output>
            <button
              type="button"
              className="cm-stepper__button qd-focusable"
              aria-label="Add a person"
              disabled={busy || shareCount >= MAX_EVEN_SHARES}
              onClick={() => setShareCount((count) => Math.min(MAX_EVEN_SHARES, count + 1))}
            >
              <PlusIcon />
            </button>
          </div>
          <p className="cm-tab__hint">Each person pays their own share. The restaurant splits the total to the centavo.</p>
        </div>
      ) : null}

      <section className="cm-tab__claim" aria-labelledby="cm-tab-claim-title">
        <h3 id="cm-tab-claim-title">Senior or PWD discount</h3>
        <label className="cm-tab__claim-toggle">
          <input type="checkbox" checked={claiming} disabled={busy} onChange={(event) => setClaiming(event.target.checked)} />
          <span>One of us claims a Senior Citizen or PWD discount</span>
        </label>
        {claiming ? (
          <div className="cm-tab__claim-fields">
            <fieldset className="cm-tab__claim-type">
              <legend>Discount type</legend>
              <label>
                <input type="radio" name="tab-claim-type" checked={claimType === "SENIOR_CITIZEN"} disabled={busy} onChange={() => setClaimType("SENIOR_CITIZEN")} />
                <span>Senior Citizen</span>
              </label>
              <label>
                <input type="radio" name="tab-claim-type" checked={claimType === "PWD"} disabled={busy} onChange={() => setClaimType("PWD")} />
                <span>PWD</span>
              </label>
            </fieldset>
            <div className="cm-field">
              <label htmlFor="tab-claim-share">Which share claims it</label>
              <select id="tab-claim-share" value={claimShareIndex} disabled={busy} onChange={(event) => setClaimShareIndex(Number(event.target.value))}>
                {Array.from({ length: shares }, (_, index) => (
                  <option key={index} value={index}>{shares === 1 ? "The whole bill" : `Share ${index + 1} of ${shares}`}</option>
                ))}
              </select>
            </div>
            <div className="cm-field">
              <label htmlFor="tab-claim-name">Full name on ID</label>
              <input id="tab-claim-name" value={customerName} maxLength={120} disabled={busy} onChange={(event) => setCustomerName(event.target.value)} />
            </div>
            <div className="cm-field">
              <label htmlFor="tab-claim-id">{claimType === "SENIOR_CITIZEN" ? "Senior Citizen ID number" : "PWD ID number"}</label>
              <input id="tab-claim-id" value={idReference} maxLength={40} disabled={busy} onChange={(event) => setIdReference(event.target.value)} />
            </div>
            <p className="cm-tab__hint">The restaurant checks the ID before this share can be paid. The discount applies to that share only.</p>
          </div>
        ) : null}
      </section>
    </Sheet>
  );
}
