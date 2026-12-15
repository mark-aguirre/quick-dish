import { describe, expect, it } from "vitest";
import { nonVatReceiptFixture, receiptFixture } from "./receipt.fixture";
import {
  amountRows,
  creditNoteStatusLabel,
  formatManilaDateTime,
  formatTin,
  isNonVat,
  paymentMethodLabel,
  receiptHeading,
  refundReasonLabel,
  statutoryLabel,
} from "./receipt-view";

const keys = (receipt: Parameters<typeof amountRows>[0]) => amountRows(receipt).map((row) => row.key);
const row = (receipt: Parameters<typeof amountRows>[0], key: string) => amountRows(receipt).find((entry) => entry.key === key);

describe("the TIN", () => {
  it.each([
    ["123456789", "123-456-789"],
    ["123-456-789", "123-456-789"],
    ["123 456 789", "123-456-789"],
    ["123456789000", "123-456-789-000"],
    ["123-456-789-000", "123-456-789-000"],
  ])("renders %s as %s", (input, expected) => {
    expect(formatTin(input)).toBe(expected);
  });

  it("prints nothing for a restaurant that entered none, or for too few digits to group", () => {
    expect(formatTin(null)).toBeNull();
    expect(formatTin("12345")).toBeNull();
  });
});

describe("the heading", () => {
  it("claims nothing until the restaurant entered its permit information", () => {
    expect(receiptHeading(false)).toBe("System-generated receipt");
    expect(receiptHeading(true)).toBe("Official receipt");
  });
});

describe("dates and labels", () => {
  it("reads a date and time in Philippine time", () => {
    expect(formatManilaDateTime("2026-03-23T03:52:00Z")).toMatch(/Mar 23, 2026.*11:52\s?AM/);
  });

  it("names the payment method the way the diner knows it", () => {
    expect(paymentMethodLabel("gcash")).toBe("GCash");
    expect(paymentMethodLabel("paymaya")).toBe("Maya");
    expect(paymentMethodLabel("qrph")).toBe("QR Ph");
    expect(paymentMethodLabel(null)).toBe("Not recorded");
  });

  it("names the claim, the refund reason and the refund state in the diner's terms", () => {
    expect(statutoryLabel("SENIOR_CITIZEN")).toBe("Senior citizen");
    expect(statutoryLabel("PWD")).toBe("PWD");
    expect(refundReasonLabel("ITEM_UNAVAILABLE")).toBe("An item wasn't available");
    expect(creditNoteStatusLabel("PENDING")).toBe("On its way");
  });
});

describe("the amount block", () => {
  it("breaks a VAT-registered sale into its classes and its VAT", () => {
    const receipt = receiptFixture();

    expect(keys(receipt)).toEqual(["grossSales", "vatableSales", "vatAmount", "totalDue"]);
    expect(row(receipt, "vatAmount")?.label).toBe("VAT (12%)");
    expect(row(receipt, "vatableSales")?.centavos).toBe(89286);
    expect(row(receipt, "totalDue")?.total).toBe(true);
  });

  it("reports VAT-exempt and zero-rated sales only when there are some", () => {
    const receipt = receiptFixture({
      amounts: { ...receiptFixture().amounts, vatExemptSalesCentavos: 5000, zeroRatedSalesCentavos: 2500 },
    });

    expect(keys(receipt)).toContain("vatExemptSales");
    expect(keys(receipt)).toContain("zeroRatedSales");
    expect(keys(receiptFixture())).not.toContain("vatExemptSales");
  });

  it("states a non-VAT sale as non-VAT instead of printing a VAT of zero", () => {
    const receipt = nonVatReceiptFixture();

    expect(isNonVat(receipt)).toBe(true);
    expect(keys(receipt)).toEqual(["grossSales", "nonVatSales", "totalDue"]);
    expect(row(receipt, "nonVatSales")?.centavos).toBe(100000);
  });

  it("names the statutory discount by the claim it came from", () => {
    const base = receiptFixture();
    const receipt = receiptFixture({ amounts: { ...base.amounts, statutoryDiscountCentavos: 17857 } });

    expect(row(receipt, "statutoryDiscount")?.label).toBe("Senior citizen discount");
    expect(row(receipt, "statutoryDiscount")?.deduction).toBe(true);
  });

  it("adds the refunded and net rows once money went back", () => {
    const base = receiptFixture();
    const receipt = receiptFixture({ amounts: { ...base.amounts, refundedCentavos: 20000, netOfRefundsCentavos: 80000 } });

    expect(keys(receipt).slice(-2)).toEqual(["refunded", "netOfRefunds"]);
    expect(row(receipt, "netOfRefunds")?.centavos).toBe(80000);
    expect(keys(base)).not.toContain("refunded");
  });

  it("keeps the promotion discount off a sale that had none", () => {
    expect(keys(receiptFixture())).not.toContain("merchantDiscount");
    expect(keys(receiptFixture({ amounts: { ...receiptFixture().amounts, merchantDiscountCentavos: 10000 } })))
      .toContain("merchantDiscount");
  });
});
