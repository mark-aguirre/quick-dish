"use client";

import { useRef, useState } from "react";
import type { FormEvent } from "react";
import { Button, Field } from "@quickdish/ui";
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

/**
 * The one promotion code an order may carry. The diner enters it and applies it on purpose; the code is
 * trimmed and upper-cased here only so they see what is sent. Whether it exists, what it is worth and
 * whether it beats today's deals are the server's answers, repeated below in the diner's words.
 */
export function PromoCodeField({ appliedCode, outcome, busy, onApply, onRemove }: PromoCodeFieldProps) {
  const [draft, setDraft] = useState("");
  const input = useRef<HTMLInputElement>(null);
  const applied = appliedCode !== null && outcome === "APPLIED";

  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const code = normalizePromoCode(draft);
    if (code === "" || busy) return;
    onApply(code);
  }

  function remove() {
    setDraft("");
    onRemove();
    input.current?.focus();
  }

  return (
    <section className="cm-promo" aria-labelledby="cm-promo-title">
      <h2 className="cm-promo__title" id="cm-promo-title">
        Promo code
      </h2>
      {applied ? (
        <div className="cm-promo__applied">
          <p role="status">Code {appliedCode} applied.</p>
          <Button variant="secondary" onClick={remove}>
            Remove code
          </Button>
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
          <Button type="submit" variant="secondary" disabled={busy || normalizePromoCode(draft) === ""}>
            Apply
          </Button>
        </form>
      )}
      {outcome === "UNAVAILABLE" ? (
        <p className="cm-promo__message" role="alert">
          This code can’t be used for this order.
        </p>
      ) : null}
      {outcome === "BETTER_AUTOMATIC_DEAL" ? (
        <p className="cm-promo__message" role="status">
          Today’s deals already save you at least as much, so we kept them. You pay no more.
        </p>
      ) : null}
    </section>
  );
}
