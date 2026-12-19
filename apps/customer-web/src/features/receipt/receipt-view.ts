import type { Receipt, ReceiptCreditNote } from "./receipt-schema";

type Amounts = Receipt["amounts"];
type Payment = Receipt["payment"];
type StatutoryDiscount = NonNullable<Receipt["statutoryDiscount"]>;

/** One line of the amount block: what it is called on the printed document and the money beside it. */
export interface AmountRow {
  /** Stable key for tests and for the print stylesheet, never shown to a diner. */
  key: string;
  label: string;
  centavos: number;
  /** True for the amount the diner actually paid, which the document sets apart. */
  total?: boolean;
  /** True for a figure that came off the sale rather than adding to it. */
  deduction?: boolean;
}

/** The brand spellings a diner recognises, not the wire names. */
const PAYMENT_METHOD_LABELS: Readonly<Record<NonNullable<Payment["method"]>, string>> = {
  card: "Card",
  gcash: "GCash",
  paymaya: "Maya",
  qrph: "QR Ph",
  cash: "Cash",
};

const CLAIM_LABELS: Readonly<Record<StatutoryDiscount["type"], string>> = {
  SENIOR_CITIZEN: "Senior citizen",
  PWD: "PWD",
};

const CLAIM_STATUS_SENTENCES: Readonly<Record<StatutoryDiscount["status"], string>> = {
  PENDING: "Staff have not verified this claim yet.",
  VERIFIED: "Staff verified this claim.",
  REJECTED: "Staff could not verify this claim, so the regular price applied.",
  CANCELLED: "This claim was cancelled, so the regular price applied.",
};

const CREDIT_NOTE_STATUS_LABELS: Readonly<Record<ReceiptCreditNote["status"], string>> = {
  REQUESTED: "Being confirmed",
  PENDING: "On its way",
  SUCCEEDED: "Sent",
  FAILED: "Failed",
};

const REFUND_REASON_LABELS: Readonly<Record<ReceiptCreditNote["reasonCode"], string>> = {
  CUSTOMER_CANCELLED: "Diner cancelled",
  ITEM_UNAVAILABLE: "An item wasn't available",
  WRONG_ORDER: "Wrong order",
  KITCHEN_ERROR: "Kitchen error",
  DUPLICATE_ORDER: "Duplicate order",
  PRICE_DISPUTE: "Price dispute",
  OTHER: "Other",
};

/** The heading the document carries. A restaurant that entered no permit information claims nothing. */
export function receiptHeading(official: boolean): string {
  return official ? "Official receipt" : "System-generated receipt";
}

/** True when the sale carried no VAT at all, which the amount block states rather than printing zeros. */
export function isNonVat(receipt: Receipt): boolean {
  return receipt.restaurant.vatRegistration === "NON_VAT";
}

/**
 * The TIN as it is printed: `NNN-NNN-NNN` for nine digits and `NNN-NNN-NNN-NNN` for twelve. The API already
 * renders it this way; a value that arrives with dashes, spaces or none of either is grouped the same way, so
 * one presentation rule covers both.
 */
export function formatTin(tin: string | null): string | null {
  if (tin === null) return null;
  const digits = tin.replace(/[^0-9]/g, "");
  if (digits.length < 9) return null;
  const groups = [digits.slice(0, 3), digits.slice(3, 6), digits.slice(6, 9)];
  const suffix = digits.slice(9);
  return suffix === "" ? groups.join("-") : [...groups, suffix].join("-");
}

/** A date and time in Philippine time, which is the only time zone this product reports in. */
export function formatManilaDateTime(value: string): string {
  return new Intl.DateTimeFormat("en-PH", { timeZone: "Asia/Manila", year: "numeric", month: "short", day: "numeric", hour: "numeric", minute: "2-digit" }).format(new Date(value));
}

/** A calendar date, for a permit validity the receipt prints without a time of day. */
export function formatManilaDate(value: string): string {
  return new Intl.DateTimeFormat("en-PH", { timeZone: "UTC", year: "numeric", month: "short", day: "numeric" }).format(new Date(`${value}T00:00:00Z`));
}
export function paymentMethodLabel(method: Payment["method"]): string {
  return method === null ? "Not recorded" : PAYMENT_METHOD_LABELS[method];
}

export function statutoryLabel(type: StatutoryDiscount["type"]): string {
  return CLAIM_LABELS[type];
}

export function statutoryStatusSentence(status: StatutoryDiscount["status"]): string {
  return CLAIM_STATUS_SENTENCES[status];
}

export function creditNoteStatusLabel(status: ReceiptCreditNote["status"]): string {
  return CREDIT_NOTE_STATUS_LABELS[status];
}

export function refundReasonLabel(reasonCode: ReceiptCreditNote["reasonCode"]): string {
  return REFUND_REASON_LABELS[reasonCode];
}

/**
 * The amount block for this registration. A VAT-registered sale is broken into its sale classes and its VAT;
 * a non-VAT sale carries one `Non-VAT sales` line instead, because printing a VAT of zero would read as a
 * restaurant that charges 0% VAT rather than one that charges none. A row that is zero is left out, except
 * the two that always have to be readable: the gross and the total due.
 */
export function amountRows(receipt: Receipt): AmountRow[] {
  const amounts: Amounts = receipt.amounts;
  const rows: AmountRow[] = [{ key: "grossSales", label: "Gross sales", centavos: amounts.grossCentavos }];
  if (amounts.merchantDiscountCentavos > 0) {
    rows.push({ key: "merchantDiscount", label: "Promotion discount", centavos: amounts.merchantDiscountCentavos, deduction: true });
  }
  if (isNonVat(receipt)) {
    rows.push({ key: "nonVatSales", label: "Non-VAT sales", centavos: amounts.nonVatSalesCentavos });
  } else {
    rows.push({ key: "vatableSales", label: "VATable sales", centavos: amounts.vatableSalesCentavos });
    rows.push({ key: "vatAmount", label: "VAT (12%)", centavos: amounts.vatAmountCentavos });
    if (amounts.vatExemptSalesCentavos > 0) rows.push({ key: "vatExemptSales", label: "VAT-exempt sales", centavos: amounts.vatExemptSalesCentavos });
    if (amounts.zeroRatedSalesCentavos > 0) rows.push({ key: "zeroRatedSales", label: "Zero-rated sales", centavos: amounts.zeroRatedSalesCentavos });
  }
  // Service charge is reported inside the sale classes above, so the row is informational: it says how much
  // of the total is service charge, which is what a diner checks it against.
  if (amounts.serviceChargeCentavos > 0) {
    rows.push({ key: "serviceCharge", label: "Service charge", centavos: amounts.serviceChargeCentavos });
  }
  if (amounts.statutoryDiscountCentavos > 0) {
    const label = receipt.statutoryDiscount ? `${statutoryLabel(receipt.statutoryDiscount.type)} discount` : "Statutory discount";
    rows.push({ key: "statutoryDiscount", label, centavos: amounts.statutoryDiscountCentavos, deduction: true });
  }
  rows.push({ key: "totalDue", label: "Total due", centavos: amounts.totalDueCentavos, total: true });
  // What was handed over at the counter and what came back, under the total where a cash receipt prints them.
  // A payment that reached a provider carries neither; a cash sale carries both, and change of zero is an
  // exact tender, so the pair appears together or not at all.
  const { tenderedCentavos, changeCentavos } = receipt.payment;
  if (tenderedCentavos !== null && changeCentavos !== null) {
    rows.push({ key: "tendered", label: "Cash tendered", centavos: tenderedCentavos });
    rows.push({ key: "change", label: "Change", centavos: changeCentavos });
  }
  if (amounts.refundedCentavos > 0) {
    rows.push({ key: "refunded", label: "Refunded", centavos: amounts.refundedCentavos, deduction: true });
    rows.push({ key: "netOfRefunds", label: "Net of refunds", centavos: amounts.netOfRefundsCentavos, total: true });
  }
  return rows;
}

/** The sentence under the amount block for a restaurant that charges no VAT. */
export const NON_VAT_SENTENCE = "This restaurant is not VAT-registered.";
