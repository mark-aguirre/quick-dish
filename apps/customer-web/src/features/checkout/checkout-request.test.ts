import { describe, expect, it } from "vitest";
import { MAX_CHECKOUT_LINES, buildCheckoutRequest, checkoutFingerprint, newClientRequestId } from "./checkout-request";
import { CLIENT_REQUEST_ID, EGG_OPTION_ID, LARGE_OPTION_ID, RICE_ID, SISIG_ID, SISIG_IMAGE_URL, cartItems } from "./checkout.fixture";

/** Every claim carries the acknowledgement of the notice the diner was shown; a claim without one is not one. */
const CONSENT = { noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0", acknowledged: true } as const;


describe("buildCheckoutRequest", () => {
  it("sends only ids, quantities, notes and modifier option ids", () => {
    const request = buildCheckoutRequest(cartItems(), CLIENT_REQUEST_ID);
    expect(request).toEqual({
      clientRequestId: CLIENT_REQUEST_ID,
      items: [
        { productId: SISIG_ID, quantity: 2, note: "No onions", modifierOptionIds: [EGG_OPTION_ID, LARGE_OPTION_ID].sort() },
        { productId: RICE_ID, quantity: 1 },
      ],
    });
  });

  it("never carries a photo, price, name, total or group id", () => {
    const text = JSON.stringify(buildCheckoutRequest(cartItems(), CLIENT_REQUEST_ID));
    for (const forbidden of ["imageUrl", SISIG_IMAGE_URL, "price", "Price", "Centavos", "total", "Pork sisig", "Large", "groupId", "name"]) {
      expect(text).not.toContain(forbidden);
    }
  });

  it("adds only normalized statutory claim evidence when selected", () => {
    const claim = { type: "PWD" as const, preference: "BEST" as const, consent: CONSENT, customerName: "  Maria Santos  ", idType: " PWD_ID ", idReference: " PWD-12345678 " };
    const request = buildCheckoutRequest(cartItems(), CLIENT_REQUEST_ID, claim);
    expect(request.statutoryClaim).toEqual({ type: "PWD", preference: "BEST", consent: CONSENT, customerName: "Maria Santos", idType: "PWD_ID", idReference: "PWD-12345678" });
    expect(JSON.stringify(request)).not.toMatch(/discountCentavos|vatExempt|amountCentavos|totalCentavos/);
  });

  it("omits an empty note and an empty modifier list, and trims the note", () => {
    const [line] = cartItems();
    const request = buildCheckoutRequest([{ ...line!, note: "  ", selectedModifiers: [] }], CLIENT_REQUEST_ID);
    expect(request.items[0]).toEqual({ productId: SISIG_ID, quantity: 2 });
    expect(buildCheckoutRequest([{ ...line!, note: "  less salt  " }], CLIENT_REQUEST_ID).items[0]?.note).toBe("less salt");
  });
});

describe("checkoutFingerprint", () => {
  it("is the same for the same order in any line or modifier order", () => {
    const items = cartItems();
    const shuffled = [...items].reverse().map((line) => ({ ...line, selectedModifiers: [...line.selectedModifiers].reverse() }));
    expect(checkoutFingerprint(shuffled)).toBe(checkoutFingerprint(items));
  });

  it("ignores display prices, names and images, which the server decides", () => {
    const items = cartItems();
    const repriced = items.map((line) => ({ ...line, unitPriceCentavos: line.unitPriceCentavos + 500, productName: "Renamed", imageUrl: null }));
    expect(checkoutFingerprint(repriced)).toBe(checkoutFingerprint(items));
  });

  it("changes when statutory claim evidence changes", () => {
    const items = cartItems();
    const senior = { type: "SENIOR_CITIZEN" as const, preference: "BEST" as const, consent: CONSENT, customerName: "Juan", idType: "NCSC", idReference: "1234" };
    const pwd = { type: "PWD" as const, preference: "BEST" as const, consent: CONSENT, customerName: "Juan", idType: "PWD_ID", idReference: "1234" };
    expect(checkoutFingerprint(items, senior)).not.toBe(checkoutFingerprint(items));
    expect(checkoutFingerprint(items, senior)).not.toBe(checkoutFingerprint(items, pwd));
  });

  it("changes with quantity, note, modifiers and lines", () => {
    const items = cartItems();
    const base = checkoutFingerprint(items);
    expect(checkoutFingerprint(items.map((line, i) => (i === 0 ? { ...line, quantity: 3 } : line)))).not.toBe(base);
    expect(checkoutFingerprint(items.map((line, i) => (i === 0 ? { ...line, note: "Extra spicy" } : line)))).not.toBe(base);
    expect(checkoutFingerprint(items.map((line, i) => (i === 0 ? { ...line, selectedModifiers: [] } : line)))).not.toBe(base);
    expect(checkoutFingerprint(items.slice(0, 1))).not.toBe(base);
  });
});

describe("newClientRequestId", () => {
  it("returns a lowercase canonical v4 UUID, different each time", () => {
    const a = newClientRequestId();
    const b = newClientRequestId();
    expect(a).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    expect(a).not.toBe(b);
  });

  it("does not need a secure context", () => {
    const original = Object.getOwnPropertyDescriptor(globalThis.crypto, "randomUUID");
    Object.defineProperty(globalThis.crypto, "randomUUID", { value: undefined, configurable: true });
    try {
      expect(newClientRequestId()).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    } finally {
      if (original) Object.defineProperty(globalThis.crypto, "randomUUID", original);
    }
  });
});

describe("limits", () => {
  it("matches the contract's 50 lines per order", () => {
    expect(MAX_CHECKOUT_LINES).toBe(50);
  });
});
