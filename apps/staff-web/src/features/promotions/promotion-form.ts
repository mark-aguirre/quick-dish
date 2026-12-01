import type { PermitRequirement, Promotion, PromotionActivation, PromotionSchedule, PromotionStacking, PromotionTarget, PromotionType } from "./promotion-schemas";

export const DAYS = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"] as const;
export type Day = (typeof DAYS)[number];

export interface PromotionDraft {
  name: string;
  type: PromotionType;
  percentage: string;
  fixedAmount: string;
  activation: PromotionActivation;
  code: string;
  minimumSpend: string;
  maximumDiscount: string;
  includeAddOns: boolean;
  excludedProductIds: string[];
  excludedCategoryIds: string[];
  tableIds: string[];
  startsAt: string;
  endsAt: string;
  recurring: boolean;
  days: Day[];
  recurringStart: string;
  recurringEnd: string;
  stacking: PromotionStacking;
  priority: string;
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
  reward: { percentageBasisPoints: number | null; fixedDiscountCentavos: number | null; maximumDiscountCentavos: number | null };
  includeAddOns: boolean;
  targets: PromotionTarget[];
  schedules: PromotionSchedule[];
  usageLimits: { maximumRedemptions: null; maximumBudgetCentavos: null };
  compliance: { permitRequirement: PermitRequirement; agency: string | null; permitNumber: string | null; validFrom: string | null; validUntil: string | null };
  expectedVersion?: number;
}

export class DraftValidationError extends Error {}

const EMPTY_DRAFT: PromotionDraft = {
  name: "",
  type: "PERCENTAGE",
  percentage: "10",
  fixedAmount: "100",
  activation: "AUTOMATIC",
  code: "",
  minimumSpend: "0",
  maximumDiscount: "",
  includeAddOns: false,
  excludedProductIds: [],
  excludedCategoryIds: [],
  tableIds: [],
  startsAt: "",
  endsAt: "",
  recurring: false,
  days: [],
  recurringStart: "14:00",
  recurringEnd: "17:00",
  stacking: "EXCLUSIVE",
  priority: "10",
  permitRequirement: "NOT_SURE",
  agency: "",
  permitNumber: "",
  validFrom: "",
  validUntil: "",
};

function peso(centavos: number | null | undefined): string {
  return centavos == null ? "" : (centavos / 100).toFixed(2).replace(/\.00$/, "");
}

function localDateTime(value: string): string {
  return value.slice(0, 16);
}

function targetIds(targets: PromotionTarget[], purpose: PromotionTarget["purpose"], type: PromotionTarget["type"]): string[] {
  return targets.filter((target) => target.purpose === purpose && target.type === type).map((target) => target.targetId);
}

export function initialPromotionDraft(promotion?: Promotion): PromotionDraft {
  if (!promotion) return { ...EMPTY_DRAFT };
  return {
    name: promotion.name,
    type: promotion.type,
    percentage: promotion.reward.percentageBasisPoints == null ? "10" : String(promotion.reward.percentageBasisPoints / 100),
    fixedAmount: peso(promotion.reward.fixedDiscountCentavos),
    activation: promotion.activation,
    code: promotion.code ?? "",
    minimumSpend: peso(promotion.minimumSpendCentavos),
    maximumDiscount: peso(promotion.reward.maximumDiscountCentavos),
    includeAddOns: promotion.includeAddOns,
    excludedProductIds: targetIds(promotion.targets, "EXCLUDE", "PRODUCT"),
    excludedCategoryIds: targetIds(promotion.targets, "EXCLUDE", "CATEGORY"),
    tableIds: targetIds(promotion.targets, "INCLUDE", "TABLE"),
    startsAt: localDateTime(promotion.startsAt),
    endsAt: localDateTime(promotion.endsAt),
    recurring: promotion.schedules.length > 0,
    days: promotion.schedules.map((schedule) => schedule.dayOfWeek as Day),
    recurringStart: promotion.schedules[0]?.startsAt.slice(0, 5) ?? "14:00",
    recurringEnd: promotion.schedules[0]?.endsAt.slice(0, 5) ?? "17:00",
    stacking: promotion.stacking,
    priority: String(promotion.priority),
    permitRequirement: promotion.compliance.permitRequirement,
    agency: promotion.compliance.agency ?? "",
    permitNumber: promotion.compliance.permitNumber ?? "",
    validFrom: promotion.compliance.validFrom ?? "",
    validUntil: promotion.compliance.validUntil ?? "",
  };
}

function decimalToHundredths(value: string, label: string, allowBlank = false): number | null {
  const normalized = value.trim();
  if (allowBlank && normalized === "") return null;
  if (!/^\d+(?:\.\d{1,2})?$/.test(normalized)) throw new DraftValidationError(`${label} must use no more than two decimal places.`);
  const [whole, fraction = ""] = normalized.split(".");
  return Number(whole) * 100 + Number(fraction.padEnd(2, "0"));
}

function manilaDateTime(value: string, label: string): string {
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(value)) throw new DraftValidationError(`${label} is required.`);
  return `${value}:00+08:00`;
}

function nullable(value: string): string | null {
  const trimmed = value.trim();
  return trimmed === "" ? null : trimmed;
}

export function buildPromotionPayload(draft: PromotionDraft, promotion?: Promotion): PromotionUpsertPayload {
  const name = draft.name.trim();
  if (!name) throw new DraftValidationError("Promotion name is required.");
  const startsAt = manilaDateTime(draft.startsAt, "Start date and time");
  const endsAt = manilaDateTime(draft.endsAt, "End date and time");
  if (draft.endsAt <= draft.startsAt) throw new DraftValidationError("End date and time must be after the start.");

  const minimumSpendCentavos = decimalToHundredths(draft.minimumSpend, "Minimum spend") ?? 0;
  const maximumDiscountCentavos = draft.type === "PERCENTAGE" ? decimalToHundredths(draft.maximumDiscount, "Maximum discount", true) : null;
  const percentageBasisPoints = draft.type === "PERCENTAGE" ? decimalToHundredths(draft.percentage, "Percentage") : null;
  const fixedDiscountCentavos = draft.type === "FIXED_AMOUNT" ? decimalToHundredths(draft.fixedAmount, "Fixed discount") : null;
  if (percentageBasisPoints !== null && (percentageBasisPoints < 1 || percentageBasisPoints > 10000)) throw new DraftValidationError("Percentage must be between 0.01 and 100.");
  if (fixedDiscountCentavos !== null && fixedDiscountCentavos < 1) throw new DraftValidationError("Fixed discount must be at least ₱0.01.");

  const code = draft.activation === "PROMO_CODE" ? draft.code.trim().toUpperCase() : null;
  if (draft.activation === "PROMO_CODE" && !code) throw new DraftValidationError("Promo code is required.");

  const schedules: PromotionSchedule[] = [];
  if (draft.recurring) {
    if (draft.days.length === 0) throw new DraftValidationError("Choose at least one recurring day.");
    if (!draft.recurringStart || !draft.recurringEnd) throw new DraftValidationError("Recurring start and end times are required.");
    if (draft.recurringEnd <= draft.recurringStart) throw new DraftValidationError("Recurring hours cannot cross midnight. Split the hours into two schedules.");
    schedules.push(...draft.days.map((dayOfWeek) => ({ dayOfWeek, startsAt: `${draft.recurringStart}:00`, endsAt: `${draft.recurringEnd}:00` })));
  }

  const priority = Number(draft.priority);
  if (!Number.isInteger(priority) || priority < 0 || priority > 1_000_000) throw new DraftValidationError("Priority must be a whole number from 0 to 1,000,000.");

  const targets: PromotionTarget[] = [
    ...draft.excludedProductIds.map((targetId) => ({ purpose: "EXCLUDE" as const, type: "PRODUCT" as const, targetId })),
    ...draft.excludedCategoryIds.map((targetId) => ({ purpose: "EXCLUDE" as const, type: "CATEGORY" as const, targetId })),
    ...draft.tableIds.map((targetId) => ({ purpose: "INCLUDE" as const, type: "TABLE" as const, targetId })),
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
    reward: { percentageBasisPoints, fixedDiscountCentavos, maximumDiscountCentavos },
    includeAddOns: draft.includeAddOns,
    targets,
    schedules,
    usageLimits: { maximumRedemptions: null, maximumBudgetCentavos: null },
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
