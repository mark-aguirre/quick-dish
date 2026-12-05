"use client";

import { useEffect, useId, useRef, useState } from "react";
import type { FormEvent } from "react";
import { Button, Field } from "@quickdish/ui";
import { ChevronRightIcon, TagIcon } from "../../components/icons";
import { MAX_PROMO_CODE_LENGTH, normalizePromoCode } from "./promotion-schema";
import type { PromotionCodeOutcome } from "./promotion-schema";

interface PromoCodeFieldProps {
  /** The normalized code the server is pricing with, or null when none was applied. */
  appliedCode: string | null;
  outcome: PromotionCodeOutcome;
  /** True while the server is pricing the cart, so the diner cannot queue a second code. */
  busy: boolean;
  onApply(code: string): void;
  onRemove(): void;
}

/** One optional promotion code, kept compact until the diner chooses to enter it. */
export function PromoCodeField({ appliedCode, outcome, busy, onApply, onRemove }: PromoCodeFieldProps) {
  const [draft, setDraft] = useState("");
  const [expanded, setExpanded] = useState(false);
  const [collapsedWithCode, setCollapsedWithCode] = useState(false);
  const [focusRequest, setFocusRequest] = useState(0);
  const regionId = useId();
  const titleId = useId();
  const input = useRef<HTMLInputElement>(null);
  const applied = appliedCode !== null && outcome === "APPLIED";
  const open = appliedCode !== null ? !collapsedWithCode : expanded;

  useEffect(() => {
    if (focusRequest > 0 && !applied) input.current?.focus();
  }, [applied, focusRequest]);

  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const code = normalizePromoCode(draft);
    if (code === "" || busy) return;
    onApply(code);
  }

  function remove() {
    setDraft("");
    setExpanded(true);
    setCollapsedWithCode(false);
    setFocusRequest((request) => request + 1);
    onRemove();
  }

  return (
    <section className="cm-disclosure cm-promo" aria-labelledby={titleId}>
      <h2 className="qd-sr-only" id={titleId}>Promo code</h2>
      <button
        type="button"
        className="cm-disclosure__trigger qd-focusable"
        aria-expanded={open}
        aria-controls={regionId}
        onClick={() => (appliedCode !== null ? setCollapsedWithCode((current) => !current) : setExpanded((current) => !current))}
      >
        <span className="cm-disclosure__icon" aria-hidden="true"><TagIcon /></span>
        <span className="cm-disclosure__copy">
          <span className="cm-disclosure__title">{applied ? `${appliedCode} applied` : "Add a promo code"}</span>
          {applied ? <span className="cm-disclosure__hint">Your total includes this code.</span> : null}
        </span>
        <span className="cm-disclosure__action">{applied ? "Applied" : open ? "Close" : "Add"}</span>
        <ChevronRightIcon className="cm-disclosure__chevron" />
      </button>
      {open ? (
        <div className="cm-disclosure__region" id={regionId}>
          {applied ? (
            <div className="cm-promo__applied">
              <p role="status">Code {appliedCode} applied.</p>
              <Button variant="secondary" onClick={remove}>Remove code</Button>
            </div>
          ) : (
            <form className="cm-promo__form" onSubmit={apply}>
              <Field
                label="Enter a promo code"
                hint="One code per order."
                ref={input}
                value={draft}
                name="promoCode"
                maxLength={MAX_PROMO_CODE_LENGTH}
                autoCapitalize="characters"
                autoComplete="off"
                spellCheck={false}
                onChange={(event) => setDraft(event.target.value)}
              />
              <Button type="submit" variant="secondary" disabled={busy || normalizePromoCode(draft) === ""}>Apply</Button>
            </form>
          )}
          {outcome === "UNAVAILABLE" ? <p className="cm-promo__message" role="alert">This code can’t be used for this order.</p> : null}
          {outcome === "BETTER_AUTOMATIC_DEAL" ? (
            <p className="cm-promo__message" role="status">Today’s deals already save you at least as much, so we kept them. You pay no more.</p>
          ) : null}
        </div>
      ) : null}
    </section>
  );
}
