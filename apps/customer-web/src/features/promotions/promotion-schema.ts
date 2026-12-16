import { z } from "zod";
import type { components } from "@quickdish/api-client";
import type { CartBundle, CartItem } from "../cart/cart-reducer";
import {
  MAX_CHECKOUT_BUNDLES,
  MAX_CHECKOUT_LINES,
  MAX_PROMO_CODE_LENGTH,
  checkoutBundleSchema,
  checkoutItemSchema,
  toRequestBundles,
  toRequestItems,
} from "../checkout/checkout-request";

export type PromotionQuote = components["schemas"]["PromotionQuote"];
export type QuoteRequest = components["schemas"]["PromotionQuoteRequest"];
export type QuotePromotion = components["schemas"]["PromotionQuotePromotion"];
export type PromotionCodeOutcome = components["schemas"]["PromotionCodeOutcome"];
export type PublicPromotion = components["schemas"]["PublicPromotion"];
/** What each of the two lawful options would cost the quoted cart. Advisory: checkout decides again. */
export type StatutoryComparison = NonNullable<PromotionQuote["statutoryComparison"]>;
/** The claim type a diner says they hold, which is all a quote is ever told about their claim. */
export type StatutoryClaimIntent = NonNullable<QuoteRequest["statutoryClaimIntent"]>;

/**
 * Whether this cart can carry no statutory benefit at all, because every eligible line is already priced by
 * a deal. The selector decides that before it reads any preference, so asking for the benefit cannot change
 * the outcome and the surfaces that offer the choice must say so. The shape is exact: nothing comparable is
 * dropped, so both options cost the same and the deal is the recommendation, while a genuine tie between two
 * real options recommends the statutory one instead.
 */
export function noStatutoryBenefit(comparison: StatutoryComparison): boolean {
  return comparison.statutoryPayableCentavos === comparison.merchantPayableCentavos
    && comparison.recommendedOption === "MERCHANT";
}

/**
 * Whether today's deals priced this cart at all. The comparison is built from the stated claim intent alone,
 * so a cart no live campaign applies to still carries a merchant candidate — the cart at catalog price — and
 * nothing may be said, named or offered about a deal for that cart, because there is none. The quote's own
 * merchant discount is that candidate's discount: the engine reconciles
 * `grossCentavos - merchantDiscountCentavos = postPromotionSubtotalCentavos`, and the selector's merchant
 * candidate is the same sum over the same evaluation (design 9.3), so this needs no second amount.
 */
export function merchantDealApplies(quote: PromotionQuote): boolean {
  return quote.merchantDiscountCentavos > 0;
}

export { MAX_PROMO_CODE_LENGTH };

const MAX_REWARD_LINES = 50;
const MAX_PROMOTIONS = 50;
const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * The one normalization a code gets in the browser: surrounding space removed and upper-cased without a
 * locale, exactly as the server does it. Which promotion the code names, and what it is worth, stay the
 * server's decision.
 */
export function normalizePromoCode(value: string): string {
  return value.trim().toUpperCase();
}

const centavos = z.number().int().min(0).max(Number.MAX_SAFE_INTEGER);
const promoCode = z
  .string()
  .min(1)
  .max(MAX_PROMO_CODE_LENGTH)
  .refine((value) => !/[\u0000-\u001f\u007f]/.test(value));

/**
 * The browser-to-BFF quote body. It is strict: a price, a total or any other field is rejected, not ignored.
 * A cart of bundles only carries no items of its own, so `items` may be empty when `bundles` is not.
 */
export const quoteRequestSchema: z.ZodType<QuoteRequest> = z
  .strictObject({
    items: z.array(checkoutItemSchema).max(MAX_CHECKOUT_LINES),
    promoCode: promoCode.optional(),
    bundles: z.array(checkoutBundleSchema).max(MAX_CHECKOUT_BUNDLES).optional(),
    statutoryClaimIntent: z.enum(["SENIOR_CITIZEN", "PWD"]).nullish(),
  })
  .refine((body) => body.items.length > 0 || (body.bundles?.length ?? 0) > 0);

/** The quote as the contract defines it. Unknown fields are dropped, so nothing extra is ever passed on. */
export const promotionQuoteSchema: z.ZodType<PromotionQuote> = z.object({
  grossCentavos: centavos,
  merchantDiscountCentavos: centavos,
  postPromotionSubtotalCentavos: centavos,
  serviceChargeRateBasisPoints: z.number().int().min(0).max(2000),
  serviceChargeCentavos: centavos,
  amountDueCentavos: centavos,
  currency: z.literal("PHP"),
  lines: z
    .array(
      z.object({
        position: z.number().int().min(0).max(MAX_CHECKOUT_LINES),
        grossCentavos: centavos,
        merchantDiscountCentavos: centavos,
        netCentavos: centavos,
      }),
    )
    .max(MAX_CHECKOUT_LINES),
  promotions: z
    .array(
      z.object({
        name: z.string().max(500),
        type: z.enum(["PERCENTAGE", "FIXED_AMOUNT", "BUY_X_GET_Y", "FREE_ITEM", "BUNDLE"]),
        activation: z.enum(["AUTOMATIC", "PROMO_CODE"]),
        offer: z.string().max(500),
        discountCentavos: centavos,
      }),
    )
    .max(MAX_PROMOTIONS),
  rewardLines: z
    .array(
      z.object({
        productId: z.string().regex(UUID_PATTERN),
        productName: z.string().max(500),
        quantity: z.number().int().min(1).max(99),
        unitPriceCentavos: centavos,
        discountCentavos: centavos,
        promotionName: z.string().max(500),
      }),
    )
    .max(MAX_REWARD_LINES),
  promoCode: z.object({
    outcome: z.enum(["NOT_ENTERED", "APPLIED", "UNAVAILABLE", "BETTER_AUTOMATIC_DEAL"]),
    code: z.string().max(MAX_PROMO_CODE_LENGTH).nullable(),
  }),
  statutoryComparison: z
    .object({
      merchantPayableCentavos: centavos,
      statutoryPayableCentavos: centavos,
      recommendedOption: z.enum(["MERCHANT", "STATUTORY"]),
      merchantSelectable: z.boolean(),
      excludedRewardLineCount: z.number().int().min(0).max(MAX_CHECKOUT_LINES + MAX_REWARD_LINES),
    })
    .nullable(),
});

/**
 * Builds the quote body from the cart: the same product ids, quantities, notes and option ids checkout
 * sends, plus at most one normalized code and, when the diner has stated one, the statutory claim type
 * they intend to present. No price, discount or total is ever sent, and the intent carries no name and no
 * ID: it only asks what each of the two lawful options would cost.
 */
export function buildQuoteRequest(items: readonly CartItem[], code: string | null,
  bundles: readonly CartBundle[] = [], statutoryClaimIntent: StatutoryClaimIntent | null = null): QuoteRequest {
  const normalized = code === null ? "" : normalizePromoCode(code);
  return {
    items: toRequestItems(items),
    ...(normalized === "" ? {} : { promoCode: normalized }),
    ...(bundles.length === 0 ? {} : { bundles: toRequestBundles(bundles) }),
    ...(statutoryClaimIntent === null ? {} : { statutoryClaimIntent }),
  };
}
