import { describe, expect, it } from "vitest";
import { receiptSchema } from "./receipt-schema";
import { nonVatReceiptFixture, receiptFixture } from "./receipt.fixture";

describe("the receipt schema", () => {
  it("accepts a full contract response unchanged, field for field", () => {
    const receipt = receiptFixture();

    const parsed = receiptSchema.safeParse(receipt);

    expect(parsed.success).toBe(true);
    expect(parsed.success && parsed.data).toEqual(receipt);
  });

  it("accepts the non-VAT shape too", () => {
    expect(receiptSchema.safeParse(nonVatReceiptFixture()).success).toBe(true);
  });

  /**
   * Zod drops what it does not name, so a field the contract gained and the schema forgot would vanish from
   * the document without a word. This snapshot is the guard: adding a field to the contract has to add it here.
   */
  it("names every key the document renders", () => {
    const parsed = receiptSchema.parse(receiptFixture());

    expect(Object.keys(parsed).sort()).toEqual([
      "amounts", "creditNotes", "currency", "issuedAt", "lines", "notice", "official", "order", "payment",
      "promotions", "receiptNumber", "restaurant", "statutoryDiscount",
    ]);
    expect(Object.keys(parsed.restaurant).sort()).toEqual([
      "birPermit", "branchCode", "businessAddress", "invoiceSeries", "registeredName", "tin", "tradeName", "vatRegistration",
    ]);
    expect(Object.keys(parsed.amounts).sort()).toEqual([
      "grossCentavos", "merchantDiscountCentavos", "netOfRefundsCentavos", "nonVatSalesCentavos", "refundedCentavos",
      "serviceChargeCentavos", "statutoryDiscountCentavos", "totalDueCentavos", "vatAmountCentavos",
      "vatExemptSalesCentavos", "vatableSalesCentavos", "zeroRatedSalesCentavos",
    ]);
    expect(Object.keys(parsed.creditNotes[0]!).sort()).toEqual([
      "amountCentavos", "creditNoteNumber", "grossCentavos", "issuedAt", "lines", "merchantDiscountCentavos",
      "nonVatSalesCentavos", "reasonCode", "refundId", "serviceChargeCentavos", "status",
      "statutoryDiscountCentavos", "vatAmountCentavos", "vatExemptSalesCentavos", "vatableSalesCentavos",
      "zeroRatedSalesCentavos",
    ]);
  });

  it.each([
    ["the receipt number", { receiptNumber: "42" }],
    ["the notice", { notice: "" }],
    ["the currency", { currency: "USD" }],
    ["the registration", { restaurant: { ...receiptFixture().restaurant, vatRegistration: "EXEMPT" } }],
    ["a credit-note number", { creditNotes: [{ ...receiptFixture().creditNotes[0]!, creditNoteNumber: "CN1" }] }],
  ])("rejects a response whose %s is not what the contract defines", (_label, override) => {
    expect(receiptSchema.safeParse({ ...receiptFixture(), ...override }).success).toBe(false);
  });

  it("rejects a response that omits a required field", () => {
    const receipt: Record<string, unknown> = { ...receiptFixture() };
    delete receipt.amounts;

    expect(receiptSchema.safeParse(receipt).success).toBe(false);
  });

  it("never passes on a field the contract does not define", () => {
    const parsed = receiptSchema.parse({ ...receiptFixture(), restaurantId: "internal", orderAccessToken: "secret" });

    expect(JSON.stringify(parsed)).not.toContain("secret");
    expect(Object.keys(parsed)).not.toContain("restaurantId");
  });
});
