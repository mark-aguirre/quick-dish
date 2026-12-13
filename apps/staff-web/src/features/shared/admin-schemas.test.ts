import { describe, expect, it } from "vitest";
import { orderingStateSchema, restaurantSettingsSchema } from "./admin-schemas";

/**
 * Zod strips what it does not know, so a field the contract gained but a schema missed would disappear at
 * runtime without any test or type failing. These parse a complete document and compare it field for field.
 */
const SETTINGS = {
  name: "Casa Verde",
  slug: "casa-verde",
  logoImageId: "0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90",
  openingHours: [
    { dayOfWeek: 1, opensAt: "11:00", closesAt: "14:00" },
    { dayOfWeek: 1, opensAt: "17:00", closesAt: "24:00" },
  ],
  timeZone: "Asia/Manila",
  openNow: true,
  paymentMethods: { supported: ["card", "gcash", "paymaya", "qrph"], selected: ["card", "gcash"], effective: ["card", "gcash"] },
  ordering: { acceptingOrders: false, pausedAt: "2026-12-11T11:42:00Z", note: "We're catching up on orders.", updatedAt: "2026-12-11T11:42:00Z" },
  updatedAt: "2026-12-11T11:42:00Z",
} as const;

describe("the restaurant settings schema", () => {
  it("keeps every field of a complete document", () => {
    const parsed = restaurantSettingsSchema.parse(structuredClone(SETTINGS));

    expect(parsed).toEqual(SETTINGS);
    expect(Object.keys(parsed).sort()).toEqual([
      "logoImageId", "name", "openNow", "openingHours", "ordering", "paymentMethods", "slug", "timeZone", "updatedAt",
    ]);
    expect(Object.keys(parsed.ordering).sort()).toEqual(["acceptingOrders", "note", "pausedAt", "updatedAt"]);
    expect(Object.keys(parsed.paymentMethods).sort()).toEqual(["effective", "selected", "supported"]);
  });

  it("accepts a restaurant with no logo, no hours and no choice of its own", () => {
    const bare = { ...SETTINGS, logoImageId: null, openingHours: [], paymentMethods: { supported: [], selected: null, effective: [] } };

    const parsed = restaurantSettingsSchema.parse(structuredClone(bare));

    expect(parsed).toEqual(bare);
  });

  it("refuses a document that is not the contract's", () => {
    expect(restaurantSettingsSchema.safeParse({ ...SETTINGS, timeZone: "Asia/Singapore" }).success).toBe(false);
    expect(restaurantSettingsSchema.safeParse({ ...SETTINGS, logoImageId: "not-a-uuid" }).success).toBe(false);
    expect(restaurantSettingsSchema.safeParse({ ...SETTINGS, openNow: "yes" }).success).toBe(false);
    expect(restaurantSettingsSchema.safeParse({ ...SETTINGS, openingHours: [{ dayOfWeek: 8, opensAt: "11:00", closesAt: "14:00" }] }).success).toBe(false);
    expect(restaurantSettingsSchema.safeParse({
      ...SETTINGS,
      paymentMethods: { supported: ["bitcoin"], selected: null, effective: [] },
    }).success).toBe(false);
    const { ordering, ...withoutOrdering } = SETTINGS;
    expect(ordering.acceptingOrders).toBe(false);
    expect(restaurantSettingsSchema.safeParse(withoutOrdering).success).toBe(false);
  });
});

describe("the ordering state schema", () => {
  it("keeps the whole switch, open or paused", () => {
    const open = { acceptingOrders: true, pausedAt: null, note: null, updatedAt: "2026-12-11T03:00:00Z" };

    expect(orderingStateSchema.parse(structuredClone(open))).toEqual(open);
    expect(orderingStateSchema.parse(structuredClone(SETTINGS.ordering))).toEqual(SETTINGS.ordering);
  });

  it("refuses a half-answered switch", () => {
    expect(orderingStateSchema.safeParse({ acceptingOrders: false }).success).toBe(false);
    expect(orderingStateSchema.safeParse({ acceptingOrders: "false", pausedAt: null, note: null, updatedAt: "x" }).success).toBe(false);
  });
});
