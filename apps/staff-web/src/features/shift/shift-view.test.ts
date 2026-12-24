// @vitest-environment node
import { describe, expect, it } from "vitest";
import {
  MAX_COUNT_CENTAVOS,
  MAX_FLOAT_CENTAVOS,
  MAX_REGISTER_NAME_LENGTH,
  amountError,
  businessDateChoice,
  businessDateLabel,
  canApproveVariance,
  canCloseBusinessDay,
  expectedDrawerCentavos,
  isZRead,
  noteError,
  canManageRegisters,
  defaultRegisterId,
  openableRegisters,
  readPaperOf,
  readRefusal,
  registerNameError,
  registerRefusal,
  shiftRefusal,
  varianceCentavos,
  varianceTone,
  varianceWording,
} from "./shift-view";
import { REGISTER_ID, SECOND_REGISTER_ID, register, registerRead, zRead } from "./shift-fixtures";

const drawer = {
  openingFloatCentavos: 200_000,
  cashSalesCentavos: 200_000,
  cashSaleCount: 8,
  cashRefundedCentavos: 10_000,
  paidInCentavos: 5_000,
  paidOutCentavos: 50_000,
};

describe("the drawer arithmetic", () => {
  it("adds the five terms that moved through the drawer", () => {
    expect(expectedDrawerCentavos(drawer)).toBe(345_000);
    expect(expectedDrawerCentavos({ ...drawer, cashSalesCentavos: 0, cashRefundedCentavos: 0, paidInCentavos: 0, paidOutCentavos: 0 })).toBe(200_000);
  });

  it("reads a variance as the count less what was expected, signed", () => {
    expect(varianceCentavos(345_000, 350_000)).toBe(-5_000);
    expect(varianceCentavos(352_000, 350_000)).toBe(2_000);
    expect(varianceCentavos(350_000, 350_000)).toBe(0);
  });

  it("calls an exact or tolerated drawer settled, an over a warning and a short the one to chase", () => {
    expect(varianceTone(0, true)).toBe("success");
    expect(varianceTone(1_500, true)).toBe("success");
    expect(varianceTone(5_000, false)).toBe("warning");
    expect(varianceTone(-5_000, false)).toBe("danger");
    expect([varianceWording(0), varianceWording(2_000), varianceWording(-2_000)]).toEqual(["Exact", "Over", "Short"]);
  });
});

describe("who may close a business day", () => {
  it("is a manager or an administrator, never a cashier or a cook", () => {
    for (const roles of [["ADMIN"], ["MANAGER"], ["CASHIER", "MANAGER"]] as const) expect(canCloseBusinessDay([...roles])).toBe(true);
    for (const roles of [["CASHIER"], ["KITCHEN"], []] as const) expect(canCloseBusinessDay([...roles])).toBe(false);
    expect(canApproveVariance(["CASHIER"])).toBe(false);
    expect(canApproveVariance(["MANAGER"])).toBe(true);
  });
});

describe("the business date a Z-read closes", () => {
  it("offers today by default once the trading day has started", () => {
    // 22:00 in Manila on 23 March 2026.
    const choice = businessDateChoice(new Date("2026-03-23T14:00:00Z"));

    expect(choice).toEqual({ today: "2026-03-23", yesterday: "2026-03-22", mustChoose: false, suggested: "2026-03-23" });
  });

  it("has no default in the small hours, when a read usually means the night that just ended", () => {
    // 01:30 in Manila on 24 March 2026: a restaurant that traded past midnight.
    const choice = businessDateChoice(new Date("2026-03-23T17:30:00Z"));

    expect(choice).toEqual({ today: "2026-03-24", yesterday: "2026-03-23", mustChoose: true, suggested: null });
  });

  it("crosses a month and a year boundary in Manila time, not in UTC", () => {
    expect(businessDateChoice(new Date("2026-12-31T16:30:00Z"))).toMatchObject({ today: "2027-01-01", yesterday: "2026-12-31" });
    expect(businessDateChoice(new Date("2026-02-28T20:00:00Z"))).toMatchObject({ today: "2026-03-01", yesterday: "2026-02-28" });
  });

  it("spells a date out rather than leaving the digits to be read", () => {
    expect(businessDateLabel("2026-03-23")).toContain("2026");
    expect(businessDateLabel("not-a-date")).toBe("not-a-date");
  });
});

describe("what the browser refuses before the server has to", () => {
  it("names the bound a float or a count is outside", () => {
    expect(amountError(undefined, 0, MAX_FLOAT_CENTAVOS)).toBe("Enter an amount in pesos, such as 2000 or 1500.50.");
    expect(amountError(0, 0, MAX_FLOAT_CENTAVOS)).toBeUndefined();
    expect(amountError(0, 1, MAX_FLOAT_CENTAVOS)).toBe("Enter more than zero.");
    expect(amountError(MAX_FLOAT_CENTAVOS, 0, MAX_FLOAT_CENTAVOS)).toBeUndefined();
    expect(amountError(MAX_FLOAT_CENTAVOS + 1, 0, MAX_FLOAT_CENTAVOS)).toContain("or less.");
    expect(amountError(MAX_COUNT_CENTAVOS, 0, MAX_COUNT_CENTAVOS)).toBeUndefined();
  });

  it("requires a note only when the reason is something else, and never accepts a control character", () => {
    expect(noteError("OTHER", "   ")).toBe("Say what this movement was for.");
    expect(noteError("OTHER", "Paid the fishmonger")).toBeUndefined();
    expect(noteError("BANK_DEPOSIT", "")).toBeUndefined();
    expect(noteError("BANK_DEPOSIT", "a".repeat(281))).toBe("Keep the note to 280 characters.");
    expect(noteError("BANK_DEPOSIT", "line\u0007break")).toBe("The note must not contain control characters.");
  });

  it("answers every refusal in this console's own words", () => {
    expect(shiftRefusal("shift-already-open")).toContain("already open");
    expect(shiftRefusal("shift-not-open")).toContain("No shift is open");
    expect(shiftRefusal("business-day-locked")).toContain("closed");
    expect(shiftRefusal(undefined)).toBe("We couldn't record that. Try again.");
    expect(readRefusal("shift-open")).toContain("Count and close it");
    expect(readRefusal("business-date-invalid")).toContain("Choose the business date");
    expect(readRefusal(undefined)).toBe("We couldn't take that read. Try again.");
  });
});

describe("the read document", () => {
  it("tells a stored Z-read from a drawer's X-read by its kind", () => {
    expect(isZRead(zRead())).toBe(true);
    expect(isZRead(registerRead())).toBe(false);
  });

  it("falls back to the 80 mm roll for a paper size it does not print on", () => {
    expect([readPaperOf("58mm"), readPaperOf("a4"), readPaperOf(undefined), readPaperOf("letter")]).toEqual(["58mm", "a4", "80mm", "80mm"]);
  });
});

describe("which drawer a terminal is working", () => {
  it("offers only the drawers still in use", () => {
    const live = register();
    const retired = register({ id: SECOND_REGISTER_ID, name: "Old till", active: false, openShiftId: null });

    expect(openableRegisters([live, retired]).map((drawer) => drawer.id)).toEqual([REGISTER_ID]);
  });

  it("lands on the drawer that is trading, so a cashier joining mid-shift finds their own", () => {
    const idle = register({ id: SECOND_REGISTER_ID, name: "Kiosk", openShiftId: null });
    const trading = register();

    expect(defaultRegisterId([idle, trading])).toBe(REGISTER_ID);
  });

  it("keeps the drawer this terminal already chose, even when another one is trading", () => {
    const chosen = register({ id: SECOND_REGISTER_ID, name: "Kiosk", openShiftId: null });

    expect(defaultRegisterId([register(), chosen], SECOND_REGISTER_ID)).toBe(SECOND_REGISTER_ID);
  });

  it("falls back to the first live drawer, and to nothing when there is none", () => {
    expect(defaultRegisterId([register({ openShiftId: null })])).toBe(REGISTER_ID);
    expect(defaultRegisterId([register({ active: false, openShiftId: null })])).toBeUndefined();
    expect(defaultRegisterId([])).toBeUndefined();
  });

  it("keeps naming and retiring a drawer away from the counter", () => {
    expect(canManageRegisters(["ADMIN"])).toBe(true);
    expect(canManageRegisters(["MANAGER"])).toBe(true);
    expect(canManageRegisters(["CASHIER"])).toBe(false);
    expect(canManageRegisters(["KITCHEN"])).toBe(false);
  });

  it("checks a drawer's name before it is sent", () => {
    expect(registerNameError("Register 2")).toBeUndefined();
    expect(registerNameError("   ")).toContain("Give the register a name");
    expect(registerNameError("x".repeat(MAX_REGISTER_NAME_LENGTH + 1))).toContain("60 characters");
    expect(registerNameError("Till\u0007")).toContain("control characters");
  });

  it("says every refused register act in the console's own words", () => {
    expect(registerRefusal("register-name-taken")).toContain("already has that name");
    expect(registerRefusal("register-has-open-shift")).toContain("Count and close it");
    expect(registerRefusal("register-limit-reached")).toContain("Retire one");
    expect(registerRefusal(undefined)).toContain("Try again");
  });

  it("explains a close the offline queue is holding, rather than a generic failure", () => {
    expect(shiftRefusal("offline-commands-unsynced")).toContain("hasn't synced");
    expect(readRefusal("offline-commands-unsynced")).toContain("hasn't synced");
  });
});