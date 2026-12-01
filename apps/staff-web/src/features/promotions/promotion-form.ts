import type { PermitRequirement, Promotion, PromotionActivation, PromotionSchedule, PromotionStacking, PromotionTarget, PromotionType } from "./promotion-schemas";

export const DAYS = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"] as const;
export type Day = (typeof DAYS)[number];

export interface RecurringScheduleDraft {
  dayOfWeek: Day;
  startsAt: string;
  endsAt: string;
}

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
  reward: { percentageBasisPoints: number | null; fixedDiscountCentavos: number | null; maximumDiscountCentavos: number | null };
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

export function buildPromotionPayload(draft: PromotionDraft, promotion?: Promotion): PromotionUpsertPayload {
  const name = draft.name.trim();
  if (!name) throw new DraftValidationError("Promotion name is required.");
  const startsAt = manilaDateTime(draft.startsAt, "Start date and time");
  const endsAt = manilaDateTime(draft.endsAt, "End date and time");
  if (draft.endsAt <= draft.startsAt) throw new DraftValidationError("End date and time must be after the start.");

  const minimumSpendCentavos = moneyToCentavos(draft.minimumSpend, "Minimum spend") ?? 0;
  const maximumDiscountCentavos = draft.type === "PERCENTAGE" ? moneyToCentavos(draft.maximumDiscount, "Maximum discount", true) : null;
  const percentageBasisPoints = draft.type === "PERCENTAGE" ? decimalToHundredths(draft.percentage, "Percentage") : null;
  const fixedDiscountCentavos = draft.type === "FIXED_AMOUNT" ? moneyToCentavos(draft.fixedAmount, "Fixed discount") : null;
  if (percentageBasisPoints !== null && (percentageBasisPoints < 1 || percentageBasisPoints > 10000)) throw new DraftValidationError("Percentage must be between 0.01 and 100.");
  if (fixedDiscountCentavos !== null && fixedDiscountCentavos < 1) throw new DraftValidationError("Fixed discount must be at least ₱0.01.");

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
    reward: { percentageBasisPoints, fixedDiscountCentavos, maximumDiscountCentavos },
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
