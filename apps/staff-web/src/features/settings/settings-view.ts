import type { components } from "@quickdish/api-client";

export type RestaurantSettings = components["schemas"]["RestaurantSettings"];
export type RestaurantSettingsRequest = components["schemas"]["RestaurantSettingsRequest"];
export type OpeningHour = components["schemas"]["OpeningHour"];
export type OrderingState = components["schemas"]["OrderingState"];
export type OrderingMode = components["schemas"]["OrderingMode"];
export type PaymentMethod = components["schemas"]["PaymentMethodName"];
export type TaxSettings = components["schemas"]["TaxSettings"];
export type TaxSettingsRequest = components["schemas"]["TaxSettingsRequest"];
export type VatRegistration = components["schemas"]["VatRegistration"];
export type PrivacySettings = components["schemas"]["PrivacySettings"];
export type PrivacySettingsRequest = components["schemas"]["PrivacySettingsRequest"];

/** The contract's limits, repeated here so the browser can explain a refusal before the server has to. */
export const MAX_WINDOWS_A_DAY = 2;
export const MAX_NAME_LENGTH = 120;
export const MAX_PAUSE_NOTE_LENGTH = 140;
/** Midnight at the end of the day: the one closing time that is not a wall-clock reading (design D17). */
export const END_OF_DAY = "24:00";

/** One opening window being edited. An empty string is a time the administrator has not filled in yet. */
export interface WindowDraft {
  opensAt: string;
  closesAt: string;
}

/** One weekday of the editor. ISO-8601 weekday numbering: 1 is Monday. */
export interface DayDraft {
  dayOfWeek: number;
  windows: WindowDraft[];
}

const DAY_LABELS = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"] as const;

/** The brand spellings a diner sees at checkout, not the wire names. */
const PAYMENT_METHOD_LABELS: Readonly<Record<PaymentMethod, string>> = {
  card: "Card",
  gcash: "GCash",
  paymaya: "Maya",
  qrph: "QR Ph",
};

export function dayLabel(dayOfWeek: number): string {
  return DAY_LABELS[dayOfWeek - 1] ?? `Day ${dayOfWeek}`;
}

export function paymentMethodLabel(method: PaymentMethod): string {
  return PAYMENT_METHOD_LABELS[method];
}

/** "Card, GCash and Maya", for the hint that names what the PayMongo setup supports. */
export function paymentMethodSentence(methods: readonly PaymentMethod[]): string {
  const labels = methods.map(paymentMethodLabel);
  if (labels.length === 0) return "";
  if (labels.length === 1) return labels[0]!;
  return `${labels.slice(0, -1).join(", ")} and ${labels[labels.length - 1]}`;
}

/** Minutes after local midnight, or undefined when the text is not a time this contract accepts. */
export function parseClockTime(value: string): number | undefined {
  if (value === END_OF_DAY) return 1440;
  const match = /^([01][0-9]|2[0-3]):([0-5][0-9])$/.exec(value);
  if (!match) return undefined;
  return Number(match[1]) * 60 + Number(match[2]);
}

/** Seven day rows, carrying the windows the restaurant has published for each. */
export function hoursToDraft(hours: readonly OpeningHour[]): DayDraft[] {
  return DAY_LABELS.map((_, index) => ({
    dayOfWeek: index + 1,
    windows: hours
      .filter((hour) => hour.dayOfWeek === index + 1)
      .map((hour) => ({ opensAt: hour.opensAt, closesAt: hour.closesAt }))
      .sort((left, right) => (parseClockTime(left.opensAt) ?? 0) - (parseClockTime(right.opensAt) ?? 0)),
  }));
}

/** The draft as the contract's opening hours, weekday first and opening time second. Empty rows are dropped. */
export function draftToOpeningHours(draft: readonly DayDraft[]): OpeningHour[] {
  return draft.flatMap((day) =>
    day.windows
      .filter((window) => window.opensAt !== "" || window.closesAt !== "")
      .map((window) => ({ dayOfWeek: day.dayOfWeek, opensAt: window.opensAt, closesAt: window.closesAt })),
  );
}

/**
 * The first problem with the edited hours, in the server's own words so the two never disagree, or
 * undefined when the whole week can be saved.
 */
export function hoursError(draft: readonly DayDraft[]): string | undefined {
  for (const day of draft) {
    const filled = day.windows.filter((window) => window.opensAt !== "" || window.closesAt !== "");
    if (filled.length > MAX_WINDOWS_A_DAY) return "Set at most two opening windows a day.";
    const minutes: { opens: number; closes: number }[] = [];
    for (const window of filled) {
      const opens = parseClockTime(window.opensAt);
      const closes = parseClockTime(window.closesAt);
      if (opens === undefined || closes === undefined) return "Enter both an opening and a closing time.";
      if (closes <= opens) return "A window must close after it opens.";
      minutes.push({ opens, closes });
    }
    const ordered = [...minutes].sort((left, right) => left.opens - right.opens);
    for (let index = 1; index < ordered.length; index += 1) {
      if (ordered[index]!.opens < ordered[index - 1]!.closes) return "Opening hours for one day must not overlap.";
    }
  }
  return undefined;
}

/** The time staff paused ordering, in Philippine time. */
export function pausedAtLabel(pausedAt: string): string {
  return new Intl.DateTimeFormat("en-PH", { timeZone: "Asia/Manila", hour: "numeric", minute: "2-digit" }).format(new Date(pausedAt));
}

/** The note as the contract takes it: trimmed, and a blank note is no note at all. */
export function normalizeNote(note: string): string | null {
  const trimmed = note.trim();
  return trimmed === "" ? null : trimmed;
}

/** The first problem with the note the administrator typed, or undefined when it can be sent. */
export function noteError(note: string): string | undefined {
  const trimmed = note.trim();
  if (trimmed.length > MAX_PAUSE_NOTE_LENGTH) return "Keep the note to 140 characters.";
  if (/[\u0000-\u001f\u007f]/.test(trimmed)) return "The note must not contain control characters.";
  return undefined;
}

/** The first problem with the name, or undefined when it can be sent. */
export function nameError(name: string): string | undefined {
  const trimmed = name.trim();
  if (trimmed === "") return "Enter the name diners see.";
  if (trimmed.length > MAX_NAME_LENGTH) return "Keep the name to 120 characters.";
  if (/[\u0000-\u001f\u007f]/.test(trimmed)) return "The name must not contain control characters.";
  return undefined;
}

/** The contract's limits for the tax identity, repeated so the browser can explain a refusal first. */
export const MAX_REGISTERED_NAME_LENGTH = 200;
export const MAX_BUSINESS_ADDRESS_LENGTH = 300;
export const MAX_BIR_TEXT_LENGTH = 300;
export const MAX_PERMIT_NUMBER_LENGTH = 60;
export const MAX_MIN_LENGTH = 40;
export const MAX_SERIAL_NUMBER_LENGTH = 40;
export const MAX_ACCREDITATION_NUMBER_LENGTH = 60;
export const MAX_SERIES_PREFIX_LENGTH = 8;
/**
 * The highest number a series may name. Eight prefix characters plus the rendered ten digits is what keeps a
 * printed receipt number inside the column it is stored in, so the bound is the contract's, not a preference.
 */
export const MAX_SERIES_NUMBER = 9_999_999_999;

/** The tax identity being edited. Every field is text, and a blank field clears what was stored. */
export interface TaxDraft {
  vatRegistration: VatRegistration;
  registeredName: string;
  tin: string;
  businessAddress: string;
  branchCode: string;
  birPermit: string;
  invoiceSeries: string;
  birPermitNumber: string;
  birPermitIssuedOn: string;
  birPermitValidUntil: string;
  birMin: string;
  birSerialNumber: string;
  birAccreditationNumber: string;
  invoiceSeriesPrefix: string;
  /** The first number of the authorized series, as typed. Blank reads as 1, which prints the counter unchanged. */
  invoiceSeriesStart: string;
  /** The last number of the authorized series, as typed. Blank is a series with no stated end. */
  invoiceSeriesEnd: string;
}

/** The digits of a typed TIN, so `123-456-789`, `123 456 789` and `123456789` are the one same TIN (D22). */
export function tinDigits(tin: string): string {
  return tin.replace(/[^0-9]/g, "");
}

/** The TIN as it is printed: `NNN-NNN-NNN`, with the branch suffix appended when there is one. */
export function formatTin(tin: string): string {
  const digits = tinDigits(tin);
  if (digits.length < 9) return tin.trim();
  const groups = [digits.slice(0, 3), digits.slice(3, 6), digits.slice(6, 9)];
  const suffix = digits.slice(9);
  return suffix === "" ? groups.join("-") : [...groups, suffix].join("-");
}

function controlCharacters(value: string): boolean {
  return /[\u0000-\u001f\u007f]/.test(value);
}

/** The first problem with the tax identity the administrator typed, or undefined when it can be sent. */
export function taxError(draft: TaxDraft): string | undefined {
  const registeredName = draft.registeredName.trim();
  if (registeredName === "") return "Enter the registered business name.";
  if (registeredName.length > MAX_REGISTERED_NAME_LENGTH) return "Keep the registered business name to 200 characters.";
  if (controlCharacters(registeredName)) return "The registered business name must not contain control characters.";
  const tin = draft.tin.trim();
  if (tin !== "") {
    if (!/^[0-9 -]+$/.test(tin)) return "Enter the TIN as digits, with or without dashes.";
    const digits = tinDigits(tin);
    if (digits.length !== 9 && digits.length !== 12) return "Enter a 9-digit TIN, or 12 with the branch suffix.";
  }
  const branchCode = draft.branchCode.trim();
  if (branchCode !== "" && !/^[0-9]{3,5}$/.test(branchCode)) return "Enter the branch code as 3 to 5 digits.";
  if (draft.businessAddress.trim().length > MAX_BUSINESS_ADDRESS_LENGTH) return "Keep the business address to 300 characters.";
  if (draft.birPermit.trim().length > MAX_BIR_TEXT_LENGTH) return "Keep the BIR permit to 300 characters.";
  if (draft.invoiceSeries.trim().length > MAX_BIR_TEXT_LENGTH) return "Keep the invoice series to 300 characters.";
  for (const value of [draft.businessAddress, draft.birPermit, draft.invoiceSeries]) {
    if (controlCharacters(value.trim())) return "These details must not contain control characters.";
  }
  return permitError(draft);
}

/** Whole digits, or undefined when the text is not a series number this form may send. */
function seriesNumber(value: string): number | undefined {
  const trimmed = value.trim();
  if (!/^[0-9]{1,11}$/.test(trimmed)) return undefined;
  const parsed = Number(trimmed);
  return Number.isSafeInteger(parsed) ? parsed : undefined;
}

/**
 * The first problem with the permit details and the invoice series, or undefined when they can be sent. The
 * rules mirror the contract's patterns, so the browser refuses what the server would, and no message ever
 * repeats the value that was typed.
 */
export function permitError(draft: TaxDraft): string | undefined {
  const texts: readonly [string, string, number][] = [
    ["permit number", draft.birPermitNumber, MAX_PERMIT_NUMBER_LENGTH],
    ["machine identification number", draft.birMin, MAX_MIN_LENGTH],
    ["POS serial number", draft.birSerialNumber, MAX_SERIAL_NUMBER_LENGTH],
    ["accreditation number", draft.birAccreditationNumber, MAX_ACCREDITATION_NUMBER_LENGTH],
  ];
  for (const [label, value, limit] of texts) {
    const trimmed = value.trim();
    if (trimmed.length > limit) return `Keep the ${label} to ${limit} characters.`;
    if (controlCharacters(trimmed)) return `The ${label} must not contain control characters.`;
  }

  const issuedOn = draft.birPermitIssuedOn.trim();
  const validUntil = draft.birPermitValidUntil.trim();
  if (issuedOn !== "" && validUntil !== "" && validUntil < issuedOn) return "The permit cannot expire before it was issued.";

  const prefix = draft.invoiceSeriesPrefix.trim();
  if (prefix !== "" && !/^[A-Z0-9-]{1,8}$/.test(prefix)) return "Use 1 to 8 characters of A-Z, 0-9 and - for the series prefix.";

  const start = draft.invoiceSeriesStart.trim();
  if (start !== "") {
    const parsed = seriesNumber(start);
    if (parsed === undefined || parsed < 1 || parsed > MAX_SERIES_NUMBER) return "Enter a series start from 1 to 9,999,999,999.";
  }
  const end = draft.invoiceSeriesEnd.trim();
  if (end !== "") {
    const parsed = seriesNumber(end);
    if (parsed === undefined || parsed < 1 || parsed > MAX_SERIES_NUMBER) return "Enter a series end from 1 to 9,999,999,999.";
    if (parsed < (seriesNumber(start) ?? 1)) return "The series end cannot be below its start.";
  }
  return undefined;
}

/**
 * The bounds the database enforces as well as this form. The floor on claim evidence is the shortest period
 * that cannot expire before the assessment window on that taxable year closes, which is why it is a floor and
 * not a preference: a settings screen is not where a statutory minimum should be editable.
 */
export const MIN_CLAIM_EVIDENCE_RETENTION_DAYS = 1216;
export const MIN_RETENTION_DAYS = 365;
export const MAX_RETENTION_DAYS = 3650;
export const MAX_DPO_NAME_LENGTH = 120;
export const MAX_DPO_EMAIL_LENGTH = 254;
export const MAX_DPO_PHONE_LENGTH = 32;
export const MAX_NPC_NUMBER_LENGTH = 60;

/** The privacy program being edited. Every period is text, as typed; a blank contact field clears it. */
export interface PrivacyDraft {
  claimEvidenceRetentionDays: string;
  staffChangeRetentionDays: string;
  dsrRecordRetentionDays: string;
  dpoName: string;
  dpoEmail: string;
  dpoPhone: string;
  npcRegistrationNumber: string;
}

function retentionError(label: string, value: string, floor: number): string | undefined {
  const trimmed = value.trim();
  if (!/^[0-9]{1,5}$/.test(trimmed)) return `Enter the ${label} as a whole number of days.`;
  const days = Number(trimmed);
  if (days < floor || days > MAX_RETENTION_DAYS) return `Keep the ${label} between ${floor} and ${MAX_RETENTION_DAYS} days.`;
  return undefined;
}

/** The first problem with the privacy program the administrator typed, or undefined when it can be sent. */
export function privacyError(draft: PrivacyDraft): string | undefined {
  const periods = retentionError("claim evidence period", draft.claimEvidenceRetentionDays, MIN_CLAIM_EVIDENCE_RETENTION_DAYS)
    ?? retentionError("staff access history period", draft.staffChangeRetentionDays, MIN_RETENTION_DAYS)
    ?? retentionError("request record period", draft.dsrRecordRetentionDays, MIN_RETENTION_DAYS);
  if (periods) return periods;
  const email = draft.dpoEmail.trim();
  if (email !== "" && !/^[^\s@]+@[^\s@.]+(\.[^\s@.]+)+$/.test(email)) return "Enter the Data Protection Officer's email address.";
  for (const [label, value, limit] of [
    ["name", draft.dpoName, MAX_DPO_NAME_LENGTH],
    ["phone number", draft.dpoPhone, MAX_DPO_PHONE_LENGTH],
    ["NPC registration number", draft.npcRegistrationNumber, MAX_NPC_NUMBER_LENGTH],
  ] as const) {
    const trimmed = value.trim();
    if (trimmed.length > limit) return `Keep the ${label} to ${limit} characters.`;
    if (controlCharacters(trimmed)) return `The ${label} must not contain control characters.`;
  }
  return undefined;
}

/** The privacy program as the form shows it. */
export function privacyDraftFromSettings(settings: RestaurantSettings): PrivacyDraft {
  const privacy = settings.privacy;
  return {
    claimEvidenceRetentionDays: String(privacy?.claimEvidenceRetentionDays ?? MIN_CLAIM_EVIDENCE_RETENTION_DAYS),
    staffChangeRetentionDays: String(privacy?.staffChangeRetentionDays ?? MIN_RETENTION_DAYS),
    dsrRecordRetentionDays: String(privacy?.dsrRecordRetentionDays ?? MIN_RETENTION_DAYS),
    dpoName: privacy?.dpo?.name ?? "",
    dpoEmail: privacy?.dpo?.email ?? "",
    dpoPhone: privacy?.dpo?.phone ?? "",
    npcRegistrationNumber: privacy?.npcRegistrationNumber ?? "",
  };
}

/**
 * The privacy half of the whole-document replace. A field left blank is an explicit null, which clears it.
 * `consentRequiredFrom` is deliberately not sent: the cutoff is set once by the deploy and this form has no
 * reason to move it, and an absent value leaves it as it stands.
 */
export function privacyRequestFromDraft(draft: PrivacyDraft): PrivacySettingsRequest {
  const cleared = (value: string) => (value.trim() === "" ? null : value.trim());
  return {
    claimEvidenceRetentionDays: Number(draft.claimEvidenceRetentionDays.trim()),
    staffChangeRetentionDays: Number(draft.staffChangeRetentionDays.trim()),
    dsrRecordRetentionDays: Number(draft.dsrRecordRetentionDays.trim()),
    dpoName: cleared(draft.dpoName),
    dpoEmail: draft.dpoEmail.trim() === "" ? null : draft.dpoEmail.trim().toLowerCase(),
    dpoPhone: cleared(draft.dpoPhone),
    npcRegistrationNumber: cleared(draft.npcRegistrationNumber),
  };
}

export interface SettingsDraft {
  name: string;
  logoImageId: string | null;
  /** Which payment model the restaurant runs: an order at a time, or one running tab a table settles. */
  orderingMode: OrderingMode;
  hours: DayDraft[];
  /** The methods the restaurant offers, or null to follow whatever its PayMongo setup enables. */
  paymentMethods: PaymentMethod[] | null;
  /** The service charge as the administrator types it: a percentage, or empty for none. */
  serviceChargePercent: string;
  tax: TaxDraft;
  privacy: PrivacyDraft;
}

/** The highest service charge an administrator may set, as a percentage. */
export const MAX_SERVICE_CHARGE_PERCENT = 20;

/**
 * The typed percentage as basis points, or undefined when it is not a rate this form may send. Empty is zero,
 * which is how an administrator switches the charge off. Parsing is textual rather than through `Number`, so a
 * rate with two decimal places becomes an exact integer and never a float: `12.5` is 1250, not 1249.9999.
 */
export function serviceChargeBasisPoints(percent: string): number | undefined {
  const trimmed = percent.trim();
  if (trimmed === "") return 0;
  const match = /^(\d{1,2})(?:\.(\d{1,2}))?$/.exec(trimmed);
  if (!match) return undefined;
  const hundredths = (match[2] ?? "").padEnd(2, "0");
  const basisPoints = Number(match[1]) * 100 + Number(hundredths);
  return basisPoints > MAX_SERVICE_CHARGE_PERCENT * 100 ? undefined : basisPoints;
}

/** The first problem with the typed service charge, or undefined when it can be sent. */
export function serviceChargeError(percent: string): string | undefined {
  if (serviceChargeBasisPoints(percent) === undefined) {
    return `Enter a service charge from 0 to ${MAX_SERVICE_CHARGE_PERCENT}%, with at most two decimal places.`;
  }
  return undefined;
}

/** Basis points as the percentage the form shows. Zero is blank, because the charge is off. */
export function serviceChargePercentText(basisPoints: number): string {
  if (basisPoints === 0) return "";
  const hundredths = basisPoints % 100;
  const percent = (basisPoints - hundredths) / 100;
  return hundredths === 0 ? String(percent) : `${percent}.${String(hundredths).padStart(2, "0").replace(/0$/, "")}`;
}

/**
 * The tax identity as the form shows it. A restaurant that has entered no registered name starts from the
 * name diners already know it by, which is the same fallback the receipt itself prints, so saving any other
 * setting does not first demand a form the administrator never opened.
 */
export function taxDraftFromSettings(settings: RestaurantSettings): TaxDraft {
  // `tax` is required by the contract and by the schema this screen parses with; it is optional in the
  // generated types only until the API half of this feature flips it, which is why the registration has a
  // default here rather than an assertion.
  const tax = settings.tax;
  return {
    vatRegistration: tax?.vatRegistration ?? "VAT_REGISTERED",
    registeredName: tax?.registeredName ?? settings.name,
    tin: tax?.tin ?? "",
    businessAddress: tax?.businessAddress ?? "",
    branchCode: tax?.branchCode ?? "",
    birPermit: tax?.birPermit ?? "",
    invoiceSeries: tax?.invoiceSeries ?? "",
    birPermitNumber: tax?.birPermitNumber ?? "",
    birPermitIssuedOn: tax?.birPermitIssuedOn ?? "",
    birPermitValidUntil: tax?.birPermitValidUntil ?? "",
    birMin: tax?.birMin ?? "",
    birSerialNumber: tax?.birSerialNumber ?? "",
    birAccreditationNumber: tax?.birAccreditationNumber ?? "",
    invoiceSeriesPrefix: tax?.invoiceSeriesPrefix ?? "",
    // A restaurant that has entered no series reads 1, which prints the gap-free counter unchanged.
    invoiceSeriesStart: String(tax?.invoiceSeriesStart ?? 1),
    invoiceSeriesEnd: tax?.invoiceSeriesEnd === null || tax?.invoiceSeriesEnd === undefined ? "" : String(tax.invoiceSeriesEnd),
  };
}

/** The tax half of the whole-document replace. A field left blank is an explicit null, which clears it. */
export function taxRequestFromDraft(draft: TaxDraft): TaxSettingsRequest {
  const cleared = (value: string) => (value.trim() === "" ? null : value.trim());
  return {
    vatRegistration: draft.vatRegistration,
    registeredName: draft.registeredName.trim(),
    tin: draft.tin.trim() === "" ? null : tinDigits(draft.tin),
    businessAddress: cleared(draft.businessAddress),
    branchCode: cleared(draft.branchCode),
    birPermit: cleared(draft.birPermit),
    invoiceSeries: cleared(draft.invoiceSeries),
    birPermitNumber: cleared(draft.birPermitNumber),
    birPermitIssuedOn: cleared(draft.birPermitIssuedOn),
    birPermitValidUntil: cleared(draft.birPermitValidUntil),
    birMin: cleared(draft.birMin),
    birSerialNumber: cleared(draft.birSerialNumber),
    birAccreditationNumber: cleared(draft.birAccreditationNumber),
    invoiceSeriesPrefix: cleared(draft.invoiceSeriesPrefix),
    invoiceSeriesStart: seriesNumber(draft.invoiceSeriesStart) ?? 1,
    invoiceSeriesEnd: draft.invoiceSeriesEnd.trim() === "" ? null : (seriesNumber(draft.invoiceSeriesEnd) ?? null),
  };
}

export function draftFromSettings(settings: RestaurantSettings): SettingsDraft {
  return {
    name: settings.name,
    logoImageId: settings.logoImageId,
    orderingMode: settings.orderingMode ?? "PAY_PER_ORDER",
    hours: hoursToDraft(settings.openingHours),
    paymentMethods: settings.paymentMethods.selected === null ? null : [...settings.paymentMethods.selected],
    serviceChargePercent: serviceChargePercentText(settings.serviceChargeRateBasisPoints ?? 0),
    tax: taxDraftFromSettings(settings),
    privacy: privacyDraftFromSettings(settings),
  };
}

/** The whole-document replace this draft stands for. */
export function requestFromDraft(draft: SettingsDraft): RestaurantSettingsRequest {
  return {
    name: draft.name.trim(),
    logoImageId: draft.logoImageId,
    // The mode is named on every save rather than omitted: the API reads a missing mode as "leave it as it
    // is", and this console knows the field, so saying it is what makes the form and the restaurant agree.
    orderingMode: draft.orderingMode,
    openingHours: draftToOpeningHours(draft.hours),
    paymentMethods: draft.paymentMethods === null ? null : [...draft.paymentMethods],
    serviceChargeRateBasisPoints: serviceChargeBasisPoints(draft.serviceChargePercent) ?? 0,
    tax: taxRequestFromDraft(draft.tax),
    privacy: privacyRequestFromDraft(draft.privacy),
  };
}

/** True once the form says something other than what the server last returned. */
export function draftChanged(draft: SettingsDraft, settings: RestaurantSettings): boolean {
  return JSON.stringify(requestFromDraft(draft)) !== JSON.stringify(requestFromDraft(draftFromSettings(settings)));
}

/** The methods to show as chosen: the restaurant's own selection, or what its setup already offers. */
export function selectedMethods(draft: SettingsDraft, settings: RestaurantSettings): readonly PaymentMethod[] {
  return draft.paymentMethods ?? settings.paymentMethods.effective;
}
