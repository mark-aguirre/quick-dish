import type {
  PermitRequirement,
  Promotion,
  PromotionActivation,
  PromotionBundleTarget,
  PromotionSchedule,
  PromotionStacking,
  PromotionTarget,
  PromotionType,
  QualifierScope,
} from "./promotion-schemas";

export const DAYS = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"] as const;
export type Day = (typeof DAYS)[number];

export interface RecurringScheduleDraft {
  dayOfWeek: Day;
  startsAt: string;
  endsAt: string;
}

/** One choice of a bundle as the builder edits it: its name, how many it includes, and what guests may pick. */
export interface BundleGroupDraft {
  name: string;
  requiredQuantity: string;
  productIds: string[];
  categoryIds: string[];
}

export interface PromotionDraft {
  name: string;
  type: PromotionType;
  percentage: string;
  fixedAmount: string;
  bundlePrice: string;
  bundleGroups: BundleGroupDraft[];
  buyQuantity: string;
  rewardQuantity: string;
  rewardPercentage: string;
  rewardProductId: string;
  qualifierScope: QualifierScope;
  activation: PromotionActivation;
  code: string;
  minimumSpend: string;
  maximumDiscount: string;
  includeAddOns: boolean;
  includedProductIds: string[];
  includedCategoryIds: string[];
  excludedProductIds: string[];
  excludedCategoryIds: string[];
  tableIds: string[];
  startsAt: string;
  endsAt: string;
  recurring: boolean;
  recurringSchedules: RecurringScheduleDraft[];
  stacking: PromotionStacking;
  priority: string;
  limited: boolean;
  maximumRedemptions: string;
  maximumBudget: string;
  permitRequirement: PermitRequirement;
  agency: string;
  permitNumber: string;
  validFrom: string;
  validUntil: string;
}

export interface PromotionUpsertPayload {
  name: string;
  type: PromotionType;
  activation: PromotionActivation;
  code: string | null;
  stacking: PromotionStacking;
  priority: number;
  startsAt: string;
  endsAt: string;
  minimumSpendCentavos: number;
  reward: {
    percentageBasisPoints: number | null;
    fixedDiscountCentavos: number | null;
    maximumDiscountCentavos: number | null;
    buyQuantity: number | null;
    qualifierScope: QualifierScope | null;
    rewardQuantity: number | null;
    rewardProductId: string | null;
    rewardDiscountBasisPoints: number | null;
    bundlePriceCentavos: number | null;
    bundleGroups: { name: string; requiredQuantity: number; targets: PromotionBundleTarget[] }[] | null;
  };
  includeAddOns: boolean;
  targets: PromotionTarget[];
  schedules: PromotionSchedule[];
  usageLimits: { maximumRedemptions: number | null; maximumBudgetCentavos: number | null };
  compliance: { permitRequirement: PermitRequirement; agency: string | null; permitNumber: string | null; validFrom: string | null; validUntil: string | null };
  expectedVersion?: number;
}

export class DraftValidationError extends Error {}

const MAX_CENTAVOS = 100_000_000;
const DEFAULT_SCHEDULE: RecurringScheduleDraft = { dayOfWeek: "MONDAY", startsAt: "14:00", endsAt: "17:00" };
const DEFAULT_BUNDLE_GROUP: BundleGroupDraft = { name: "", requiredQuantity: "1", productIds: [], categoryIds: [] };
const EMPTY_DRAFT: PromotionDraft = {
  name: "",
  type: "PERCENTAGE",
  percentage: "10",
  fixedAmount: "100",
  bundlePrice: "999",
  bundleGroups: [],
  buyQuantity: "1",
  rewardQuantity: "1",
  rewardPercentage: "100",
  rewardProductId: "",
  qualifierScope: "REWARD_PRODUCT",
  activation: "AUTOMATIC",
  code: "",
  minimumSpend: "0",
  maximumDiscount: "",
  includeAddOns: false,
  includedProductIds: [],
  includedCategoryIds: [],
  excludedProductIds: [],
  excludedCategoryIds: [],
  tableIds: [],
  startsAt: "",
  endsAt: "",
  recurring: false,
  recurringSchedules: [],
  stacking: "EXCLUSIVE",
  priority: "10",
  limited: false,
  maximumRedemptions: "",
  maximumBudget: "",
  permitRequirement: "NOT_SURE",
  agency: "",
  permitNumber: "",
  validFrom: "",
  validUntil: "",
};

function peso(centavos: number | null | undefined): string {
  return centavos == null ? "" : (centavos / 100).toFixed(2).replace(/\.00$/, "");
}

function manilaLocalDateTime(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return "";
  const parts = new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Manila",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).formatToParts(date);
  const part = (type: Intl.DateTimeFormatPartTypes) => parts.find((candidate) => candidate.type === type)?.value ?? "";
  return `${part("year")}-${part("month")}-${part("day")}T${part("hour")}:${part("minute")}:${part("second")}`;
}

function localTimeInput(value: string): string {
  const match = /^(\d{2}:\d{2})(?::(\d{2}))?/.exec(value);
  return match ? `${match[1]}${match[2] === undefined ? "" : `:${match[2]}`}` : "";
}

function targetIds(targets: PromotionTarget[], purpose: PromotionTarget["purpose"], type: PromotionTarget["type"]): string[] {
  return targets.filter((target) => target.purpose === purpose && target.type === type).map((target) => target.targetId);
}

export function initialPromotionDraft(promotion?: Promotion): PromotionDraft {
  if (!promotion) return { ...EMPTY_DRAFT, recurringSchedules: [] };
  return {
    name: promotion.name,
    type: promotion.type,
    percentage: promotion.reward.percentageBasisPoints == null ? "10" : String(promotion.reward.percentageBasisPoints / 100),
    fixedAmount: peso(promotion.reward.fixedDiscountCentavos),
    bundlePrice: promotion.reward.bundlePriceCentavos == null ? "999" : peso(promotion.reward.bundlePriceCentavos),
    bundleGroups: (promotion.reward.bundleGroups ?? []).map((group) => ({
      name: group.name,
      requiredQuantity: String(group.requiredQuantity),
      productIds: group.targets.filter((target) => target.type === "PRODUCT").map((target) => target.targetId),
      categoryIds: group.targets.filter((target) => target.type === "CATEGORY").map((target) => target.targetId),
    })),
    buyQuantity: String(promotion.reward.buyQuantity ?? 1),
    rewardQuantity: String(promotion.reward.rewardQuantity ?? 1),
    rewardPercentage: String((promotion.reward.rewardDiscountBasisPoints ?? 10000) / 100),
    rewardProductId: promotion.reward.rewardProductId ?? "",
    qualifierScope: promotion.reward.qualifierScope ?? "REWARD_PRODUCT",
    activation: promotion.activation,
    code: promotion.code ?? "",
    minimumSpend: peso(promotion.minimumSpendCentavos),
    maximumDiscount: peso(promotion.reward.maximumDiscountCentavos),
    includeAddOns: promotion.includeAddOns,
    includedProductIds: targetIds(promotion.targets, "INCLUDE", "PRODUCT"),
    includedCategoryIds: targetIds(promotion.targets, "INCLUDE", "CATEGORY"),
    excludedProductIds: targetIds(promotion.targets, "EXCLUDE", "PRODUCT"),
    excludedCategoryIds: targetIds(promotion.targets, "EXCLUDE", "CATEGORY"),
    tableIds: targetIds(promotion.targets, "INCLUDE", "TABLE"),
    startsAt: manilaLocalDateTime(promotion.startsAt),
    endsAt: manilaLocalDateTime(promotion.endsAt),
    recurring: promotion.schedules.length > 0,
    recurringSchedules: promotion.schedules.map((schedule) => ({
      dayOfWeek: schedule.dayOfWeek as Day,
      startsAt: localTimeInput(schedule.startsAt),
      endsAt: localTimeInput(schedule.endsAt),
    })),
    stacking: promotion.stacking,
    priority: String(promotion.priority),
    limited: promotion.usageLimits.maximumRedemptions != null || promotion.usageLimits.maximumBudgetCentavos != null,
    maximumRedemptions: promotion.usageLimits.maximumRedemptions == null ? "" : String(promotion.usageLimits.maximumRedemptions),
    maximumBudget: peso(promotion.usageLimits.maximumBudgetCentavos),
    permitRequirement: promotion.compliance.permitRequirement,
    agency: promotion.compliance.agency ?? "",
    permitNumber: promotion.compliance.permitNumber ?? "",
    validFrom: promotion.compliance.validFrom ?? "",
    validUntil: promotion.compliance.validUntil ?? "",
  };
}

export function defaultRecurringSchedule(): RecurringScheduleDraft {
  return { ...DEFAULT_SCHEDULE };
}

export function defaultBundleGroup(): BundleGroupDraft {
  return { ...DEFAULT_BUNDLE_GROUP, productIds: [], categoryIds: [] };
}

function decimalToHundredths(value: string, label: string, allowBlank = false): number | null {
  const normalized = value.trim();
  if (allowBlank && normalized === "") return null;
  if (!/^\d+(?:\.\d{1,2})?$/.test(normalized)) throw new DraftValidationError(`${label} must use no more than two decimal places.`);
  const [whole, fraction = ""] = normalized.split(".");
  return Number(whole) * 100 + Number(fraction.padEnd(2, "0"));
}

function moneyToCentavos(value: string, label: string, allowBlank = false): number | null {
  const centavos = decimalToHundredths(value, label, allowBlank);
  if (centavos !== null && centavos > MAX_CENTAVOS) throw new DraftValidationError(`${label} must not exceed ₱1,000,000.`);
  return centavos;
}

function manilaDateTime(value: string, label: string): string {
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?$/.test(value)) throw new DraftValidationError(`${label} is required.`);
  return `${value.length === 16 ? `${value}:00` : value}+08:00`;
}

function localTime(value: string, label: string): string {
  if (!/^\d{2}:\d{2}(?::\d{2})?$/.test(value)) throw new DraftValidationError(`${label} is required.`);
  return value.length === 5 ? `${value}:00` : value;
}

function nullable(value: string): string | null {
  const trimmed = value.trim();
  return trimmed === "" ? null : trimmed;
}

/**
 * An unlimited promotion carries no limits at all. A limited one needs at least one of the two: how many orders may
 * redeem it, and how much discount it may give away in total.
 */
function buildUsageLimits(draft: PromotionDraft): PromotionUpsertPayload["usageLimits"] {
  if (!draft.limited) return { maximumRedemptions: null, maximumBudgetCentavos: null };
  const count = draft.maximumRedemptions.trim();
  let maximumRedemptions: number | null = null;
  if (count !== "") {
    maximumRedemptions = Number(count);
    if (!Number.isInteger(maximumRedemptions) || maximumRedemptions < 1) throw new DraftValidationError("Maximum redemptions must be a whole number of 1 or more.");
  }
  const maximumBudgetCentavos = moneyToCentavos(draft.maximumBudget, "Maximum promotion cost", true);
  if (maximumRedemptions === null && maximumBudgetCentavos === null) throw new DraftValidationError("Set a maximum number of redemptions, a maximum promotion cost, or choose Unlimited.");
  if (maximumBudgetCentavos !== null && maximumBudgetCentavos < 1) throw new DraftValidationError("Maximum promotion cost must be at least ₱0.01.");
  return { maximumRedemptions, maximumBudgetCentavos };
}

/**
 * A bundle: one price and the choices guests fill. Each choice needs a name, how many of it the bundle
 * includes, and at least one item or category guests may pick from. The server refuses a price at or above
 * what the same items cost normally, so the bundle is always a deal.
 */
function buildBundle(draft: PromotionDraft): Pick<PromotionUpsertPayload["reward"], "bundlePriceCentavos" | "bundleGroups"> {
  const bundlePriceCentavos = moneyToCentavos(draft.bundlePrice, "Bundle price");
  if (bundlePriceCentavos === null || bundlePriceCentavos < 1) throw new DraftValidationError("Bundle price must be at least ₱0.01.");
  if (draft.bundleGroups.length === 0) throw new DraftValidationError("Add at least one choice to the bundle.");
  if (draft.bundleGroups.length > 10) throw new DraftValidationError("A bundle can have at most 10 choices.");
  const bundleGroups = draft.bundleGroups.map((group, index) => {
    const name = group.name.trim();
    if (!name) throw new DraftValidationError(`Choice ${index + 1} needs a name, such as “1 Main”.`);
    const targets: PromotionBundleTarget[] = [
      ...group.productIds.map((targetId) => ({ type: "PRODUCT" as const, targetId })),
      ...group.categoryIds.map((targetId) => ({ type: "CATEGORY" as const, targetId })),
    ];
    if (targets.length === 0) throw new DraftValidationError(`“${name}” needs at least one item or category guests can choose from.`);
    return { name, requiredQuantity: itemCount(group.requiredQuantity, `“${name}” quantity`), targets };
  });
  return { bundlePriceCentavos, bundleGroups };
}

/** A whole number of items, such as how many units a guest buys or gets. */
function itemCount(value: string, label: string): number {
  const count = Number(value.trim());
  if (!Number.isInteger(count) || count < 1 || count > 99) throw new DraftValidationError(`${label} must be a whole number from 1 to 99.`);
  return count;
}

/**
 * The reward of the chosen type and nothing else, so the campaign is never saved with two rewards or half of
 * one. An item reward names the product the guest receives; a Buy X Get Y may instead leave it empty, which
 * gives the cheapest qualifying item already in the order.
 */
function buildReward(draft: PromotionDraft): PromotionUpsertPayload["reward"] {
  const empty = {
    percentageBasisPoints: null,
    fixedDiscountCentavos: null,
    maximumDiscountCentavos: null,
    buyQuantity: null,
    qualifierScope: null,
    rewardQuantity: null,
    rewardProductId: null,
    rewardDiscountBasisPoints: null,
    bundlePriceCentavos: null,
    bundleGroups: null,
  };
  if (draft.type === "BUNDLE") return { ...empty, ...buildBundle(draft) };
  if (draft.type === "PERCENTAGE") {
    const percentageBasisPoints = decimalToHundredths(draft.percentage, "Percentage");
    if (percentageBasisPoints === null || percentageBasisPoints < 1 || percentageBasisPoints > 10000) throw new DraftValidationError("Percentage must be between 0.01 and 100.");
    return { ...empty, percentageBasisPoints, maximumDiscountCentavos: moneyToCentavos(draft.maximumDiscount, "Maximum discount", true) };
  }
  if (draft.type === "FIXED_AMOUNT") {
    const fixedDiscountCentavos = moneyToCentavos(draft.fixedAmount, "Fixed discount");
    if (fixedDiscountCentavos === null || fixedDiscountCentavos < 1) throw new DraftValidationError("Fixed discount must be at least ₱0.01.");
    return { ...empty, fixedDiscountCentavos };
  }
  if (draft.type === "BUY_X_GET_Y") {
    const rewardDiscountBasisPoints = decimalToHundredths(draft.rewardPercentage, "Reward discount");
    if (rewardDiscountBasisPoints === null || rewardDiscountBasisPoints < 1 || rewardDiscountBasisPoints > 10000) throw new DraftValidationError("Reward discount must be between 0.01 and 100.");
    const rewardProductId = draft.rewardProductId.trim() === "" ? null : draft.rewardProductId;
    if (draft.qualifierScope === "REWARD_PRODUCT" && rewardProductId === null) throw new DraftValidationError("Choose the reward item, or count every item the promotion covers instead.");
    return {
      ...empty,
      buyQuantity: itemCount(draft.buyQuantity, "Buy quantity"),
      qualifierScope: draft.qualifierScope,
      rewardQuantity: itemCount(draft.rewardQuantity, "Reward quantity"),
      rewardProductId,
      rewardDiscountBasisPoints,
    };
  }
  if (draft.rewardProductId.trim() === "") throw new DraftValidationError("Choose the free item guests receive.");
  return { ...empty, rewardProductId: draft.rewardProductId, rewardQuantity: itemCount(draft.rewardQuantity, "Free item quantity") };
}

export function buildPromotionPayload(draft: PromotionDraft, promotion?: Promotion): PromotionUpsertPayload {
  const name = draft.name.trim();
  if (!name) throw new DraftValidationError("Promotion name is required.");
  const startsAt = manilaDateTime(draft.startsAt, "Start date and time");
  const endsAt = manilaDateTime(draft.endsAt, "End date and time");
  if (draft.endsAt <= draft.startsAt) throw new DraftValidationError("End date and time must be after the start.");

  // A bundle's own price is its condition, so it never carries a minimum spend.
  const minimumSpendCentavos = draft.type === "BUNDLE" ? 0 : moneyToCentavos(draft.minimumSpend, "Minimum spend") ?? 0;
  const reward = buildReward(draft);

  const code = draft.activation === "PROMO_CODE" ? draft.code.trim().toUpperCase() : null;
  if (draft.activation === "PROMO_CODE" && !code) throw new DraftValidationError("Promo code is required.");

  const schedules: PromotionSchedule[] = [];
  if (draft.recurring) {
    if (draft.recurringSchedules.length === 0) throw new DraftValidationError("Add at least one recurring window.");
    schedules.push(...draft.recurringSchedules.map((schedule, index) => {
      if (!schedule.startsAt || !schedule.endsAt) throw new DraftValidationError(`Recurring window ${index + 1} needs start and end times.`);
      if (schedule.endsAt <= schedule.startsAt) throw new DraftValidationError(`Recurring hours cannot cross midnight in window ${index + 1}. Split the hours into two schedules.`);
      return {
        dayOfWeek: schedule.dayOfWeek,
        startsAt: localTime(schedule.startsAt, `Recurring window ${index + 1} start`),
        endsAt: localTime(schedule.endsAt, `Recurring window ${index + 1} end`),
      };
    }));
  }

  const priority = Number(draft.priority);
  if (!Number.isInteger(priority) || priority < 0 || priority > 1_000_000) throw new DraftValidationError("Priority must be a whole number from 0 to 1,000,000.");

  const usageLimits = buildUsageLimits(draft);

  const targets: PromotionTarget[] = [
    ...draft.includedProductIds.map((targetId) => ({ purpose: "INCLUDE" as const, type: "PRODUCT" as const, targetId })),
    ...draft.includedCategoryIds.map((targetId) => ({ purpose: "INCLUDE" as const, type: "CATEGORY" as const, targetId })),
    ...draft.excludedProductIds.map((targetId) => ({ purpose: "EXCLUDE" as const, type: "PRODUCT" as const, targetId })),
    ...draft.excludedCategoryIds.map((targetId) => ({ purpose: "EXCLUDE" as const, type: "CATEGORY" as const, targetId })),
    ...draft.tableIds.map((targetId) => ({ purpose: "INCLUDE" as const, type: "TABLE" as const, targetId })),
    ...(promotion?.targets.filter((target) => !(
      ((target.purpose === "INCLUDE" || target.purpose === "EXCLUDE") && (target.type === "PRODUCT" || target.type === "CATEGORY"))
      || (target.purpose === "INCLUDE" && target.type === "TABLE")
    )) ?? []),
  ];

  return {
    name,
    type: draft.type,
    activation: draft.activation,
    code,
    stacking: draft.stacking,
    priority,
    startsAt,
    endsAt,
    minimumSpendCentavos,
    reward,
    includeAddOns: draft.includeAddOns,
    targets,
    schedules,
    usageLimits,
    compliance: {
      permitRequirement: draft.permitRequirement,
      agency: nullable(draft.agency),
      permitNumber: nullable(draft.permitNumber),
      validFrom: nullable(draft.validFrom),
      validUntil: nullable(draft.validUntil),
    },
    ...(promotion ? { expectedVersion: promotion.version } : {}),
  };
}
