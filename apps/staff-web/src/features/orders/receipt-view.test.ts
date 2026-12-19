import { describe, expect, it } from "vitest";
import { receipt, RECEIPT_NUMBER } from "./receipt-fixtures";
import { refund } from "./refund-fixtures";
import { amountRows, isNonVat, paymentMethodLabel, receiptHeading, receiptReadable, reprintTooltip, statutoryLabel } from "./receipt-view";

const keys = (document: ReturnType<typeof receipt>) => amountRows(document).map((row) => row.key);
const row = (document: ReturnType<typeof receipt>, key: string) => amountRows(document).find((entry) => entry.key === key);

describe("whether the console offers a receipt", () => {
  it.each([["NEW"], ["ACCEPTED"], ["PREPARING"], ["READY"], ["COMPLETED"]])("offers one on a %s order", (status) => {
    expect(receiptReadable({ status })).toBe(true);
  });

  it.each([["AWAITING_PAYMENT"], ["PAYMENT_FAILED"]])("offers none on a %s order", (status) => {
    expect(receiptReadable({ status })).toBe(false);
  });

  it("offers one on a cancelled order only once money moved on it", () => {
    expect(receiptReadable({ status: "CANCELLED", refunds: [] })).toBe(false);
    expect(receiptReadable({ status: "CANCELLED", refunds: [refund()] })).toBe(true);
  });

  it("offers one whenever a number was already issued, whatever the status says", () => {
    expect(receiptReadable({ status: "AWAITING_PAYMENT", receiptNumber: RECEIPT_NUMBER })).toBe(true);
  });
});

describe("the document's own wording", () => {
  it("claims nothing until the restaurant entered its permit information", () => {
    expect(receiptHeading(false)).toBe("System-generated receipt");
    expect(receiptHeading(true)).toBe("Official receipt");
  });

  it("names the payment method and the claim the way staff read them", () => {
    expect(paymentMethodLabel("gcash")).toBe("GCash");
    expect(paymentMethodLabel(null)).toBe("Not recorded");
    expect(statutoryLabel("PWD")).toBe("PWD");
  });

  it("says which receipt a reprint copies, and when it first printed", () => {
    expect(reprintTooltip(RECEIPT_NUMBER, "2026-03-23T13:00:00Z")).toMatch(/^A copy of receipt 0000000042, first printed Mar 23, 2026/);
    expect(reprintTooltip(RECEIPT_NUMBER, undefined)).toBe("A copy of receipt 0000000042.");
  });
});

describe("the amount block", () => {
  it("breaks a VAT-registered sale into its classes and its VAT", () => {
    expect(keys(receipt())).toEqual(["grossSales", "vatableSales", "vatAmount", "totalDue"]);
    expect(row(receipt(), "vatAmount")?.centavos).toBe(4821);
  });

  it("states a non-VAT sale as non-VAT instead of printing a VAT of zero", () => {
    const base = receipt();
    const nonVat = {
      ...base,
      restaurant: { ...base.restaurant, vatRegistration: "NON_VAT" as const },
      amounts: { ...base.amounts, vatableSalesCentavos: 0, vatAmountCentavos: 0, nonVatSalesCentavos: 45000 },
    };

    expect(isNonVat(nonVat)).toBe(true);
    expect(keys(nonVat)).toEqual(["grossSales", "nonVatSales", "totalDue"]);
  });

  it("adds the refunded and net rows once money went back", () => {
    const refunded = receipt({ amounts: { ...receipt().amounts, refundedCentavos: 5000, netOfRefundsCentavos: 40000 } });

    expect(keys(refunded).slice(-2)).toEqual(["refunded", "netOfRefunds"]);
    expect(row(refunded, "refunded")?.deduction).toBe(true);
  });

  it("prints the cash trio under the total, and an exact tender as a change of zero", () => {
    const base = receipt();
    const cash = { ...base, payment: { ...base.payment, method: "cash" as const, maskedProviderId: null, tenderedCentavos: 50_000, changeCentavos: 5000 } };
    const exact = { ...cash, payment: { ...cash.payment, tenderedCentavos: 45_000, changeCentavos: 0 } };

    expect(paymentMethodLabel("cash")).toBe("Cash");
    expect(keys(cash)).toEqual(["grossSales", "vatableSales", "vatAmount", "totalDue", "tendered", "change"]);
    expect(row(cash, "change")?.centavos).toBe(5000);
    expect(row(exact, "change")?.centavos).toBe(0);
    // A payment that reached a provider carries neither figure, so neither row is printed.
    expect(keys(base)).not.toContain("tendered");
  });

  it("names the statutory discount by the claim it came from", () => {
    const claimed = receipt({
      amounts: { ...receipt().amounts, statutoryDiscountCentavos: 8036 },
      statutoryDiscount: { type: "PWD", status: "VERIFIED", maskedIdReference: "••••7788", idType: null, vatExemptCentavos: 4821, discountCentavos: 8036 },
    });

    expect(row(claimed, "statutoryDiscount")?.label).toBe("PWD discount");
  });
});
