import { formatManilaDateTime } from "../shared/format";
import type { Receipt, ReceiptCreditNote } from "./receipt-schema";

type StatutoryDiscount = NonNullable<Receipt["statutoryDiscount"]>;

/** One line of the amount block: its stable key, what the document calls it and the money beside it. */
export interface AmountRow {
  key: string;
  label: string;
  centavos: number;
  total?: boolean;
  deduction?: boolean;
}

const PAYMENT_METHOD_LABELS: Readonly<Record<NonNullable<Receipt["payment"]["method"]>, string>> = {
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

const CREDIT_NOTE_STATUS_LABELS: Readonly<Record<ReceiptCreditNote["status"], string>> = {
  REQUESTED: "Being confirmed",
  PENDING: "On its way",
  SUCCEEDED: "Sent",
  FAILED: "Failed",
};

export const NON_VAT_SENTENCE = "This restaurant is not VAT-registered.";

/** The heading the document carries. A restaurant that entered no permit information claims nothing. */
export function receiptHeading(official: boolean): string {
  return official ? "Official receipt" : "System-generated receipt";
}

export function isNonVat(receipt: Receipt): boolean {
  return receipt.restaurant.vatRegistration === "NON_VAT";
}

export function paymentMethodLabel(method: Receipt["payment"]["method"]): string {
  return method === null ? "Not recorded" : PAYMENT_METHOD_LABELS[method];
}

export function statutoryLabel(type: StatutoryDiscount["type"]): string {
  return CLAIM_LABELS[type];
}

export function creditNoteStatusLabel(status: ReceiptCreditNote["status"]): string {
  return CREDIT_NOTE_STATUS_LABELS[status];
}

/** One tender of the sale, as the document prints it. */
export interface TenderRow {
  key: string;
  label: string;
  amountCentavos: number;
  tenderedCentavos: number | null;
  changeCentavos: number | null;
  settledAt: string;
}

/**
 * Every tender that settled this sale, oldest first. A receipt issued before mixed tender existed carries none,
 * and its own payment block is then the one tender there was, so the list is derived from that instead: a
 * document already handed over never changes shape because the server learned to hold several.
 */
export function tenderRows(receipt: Receipt): TenderRow[] {
  const tenders = receipt.tenders ?? [];
  if (tenders.length > 0) {
    return tenders.map((tender, index) => ({
      key: `${tender.settledAt}-${index}`,
      label: paymentMethodLabel(tender.method),
      amountCentavos: tender.amountCentavos,
      tenderedCentavos: tender.tenderedCentavos,
      changeCentavos: tender.changeCentavos,
      settledAt: tender.settledAt,
    }));
  }
  return [{
    key: receipt.payment.settledAt,
    label: paymentMethodLabel(receipt.payment.method),
    amountCentavos: receipt.amounts.totalDueCentavos,
    tenderedCentavos: receipt.payment.tenderedCentavos,
    changeCentavos: receipt.payment.changeCentavos,
    settledAt: receipt.payment.settledAt,
  }];
}

/** Statuses an order only reaches once its payment was confirmed. */
const PAID_STATUSES: ReadonlySet<string> = new Set(["NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED"]);

/**
 * True when this order can have a receipt, so the console offers to open one. An issued number says so
 * outright; otherwise the order's status does, and a cancelled order counts only once money moved on it,
 * because an order cancelled before payment never had a sale to receipt. The API decides the same question
 * from the payment row and answers 409 when it disagrees.
 */
export function receiptReadable(detail: Readonly<{ status: string; receiptNumber?: string | null; refunds?: readonly unknown[] }>): boolean {
  if (detail.receiptNumber) return true;
  if (PAID_STATUSES.has(detail.status)) return true;
  return detail.status === "CANCELLED" && (detail.refunds?.length ?? 0) > 0;
}

/** What the reprint badge explains when staff hover it: which receipt this copies and when it first printed. */
export function reprintTooltip(receiptNumber: string, firstPrintedAt: string | undefined): string {
  return firstPrintedAt === undefined
    ? `A copy of receipt ${receiptNumber}.`
    : `A copy of receipt ${receiptNumber}, first printed ${formatManilaDateTime(firstPrintedAt)}.`;
}

/**
 * The amount block for this registration. A VAT-registered sale is broken into its sale classes and its VAT; a
 * non-VAT sale carries one `Non-VAT sales` line instead, because a VAT of zero would read as a restaurant that
 * charges 0% VAT rather than one that charges none.
 */
export function amountRows(receipt: Receipt): AmountRow[] {
  const amounts = receipt.amounts;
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
  // The cash trio sits under the total, where a counter receipt prints it. A provider payment carries neither
  // figure; a cash sale carries both, and a change of zero is an exact tender, so the pair is shown together or
  // not at all. On a bill settled by several tenders the tender block below states each one, so the pair here
  // would repeat only the last of them and is left out.
  const { tenderedCentavos, changeCentavos } = receipt.payment;
  if (tenderRows(receipt).length < 2 && tenderedCentavos !== null && changeCentavos !== null) {
    rows.push({ key: "tendered", label: "Cash tendered", centavos: tenderedCentavos });
    rows.push({ key: "change", label: "Change", centavos: changeCentavos });
  }
  if (amounts.refundedCentavos > 0) {
    rows.push({ key: "refunded", label: "Refunded", centavos: amounts.refundedCentavos, deduction: true });
    rows.push({ key: "netOfRefunds", label: "Net of refunds", centavos: amounts.netOfRefundsCentavos, total: true });
  }
  return rows;
}
