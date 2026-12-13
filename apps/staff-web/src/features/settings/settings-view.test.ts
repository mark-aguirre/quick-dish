import { describe, expect, it } from "vitest";
import {
  dayLabel,
  draftChanged,
  draftFromSettings,
  draftToOpeningHours,
  hoursError,
  hoursToDraft,
  nameError,
  noteError,
  normalizeNote,
  parseClockTime,
  pausedAtLabel,
  paymentMethodLabel,
  paymentMethodSentence,
  requestFromDraft,
  selectedMethods,
  type DayDraft,
  type RestaurantSettings,
} from "./settings-view";

const SETTINGS: RestaurantSettings = {
  name: "Casa Verde",
  slug: "casa-verde",
  logoImageId: "0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90",
  openingHours: [
    { dayOfWeek: 1, opensAt: "17:00", closesAt: "24:00" },
    { dayOfWeek: 1, opensAt: "11:00", closesAt: "14:00" },
    { dayOfWeek: 2, opensAt: "00:00", closesAt: "02:00" },
  ],
  timeZone: "Asia/Manila",
  openNow: true,
  paymentMethods: { supported: ["card", "gcash", "qrph"], selected: ["gcash"], effective: ["gcash"] },
  ordering: { acceptingOrders: true, pausedAt: null, note: null, updatedAt: "2026-12-11T03:00:00Z" },
  updatedAt: "2026-12-11T03:00:00Z",
};

function day(dayOfWeek: number, windows: Array<[string, string]>): DayDraft {
  return { dayOfWeek, windows: windows.map(([opensAt, closesAt]) => ({ opensAt, closesAt })) };
}

describe("clock times", () => {
  it("reads a local clock time as minutes after midnight", () => {
    expect(parseClockTime("00:00")).toBe(0);
    expect(parseClockTime("11:30")).toBe(690);
    expect(parseClockTime("23:59")).toBe(1439);
  });

  it("accepts midnight at the end of the day as its own spelling", () => {
    expect(parseClockTime("24:00")).toBe(1440);
  });

  it("refuses anything that is not a time this contract accepts", () => {
    for (const value of ["", "9:00", "24:01", "25:00", "11:60", "11.00", "noon", "11:00 PM"]) {
      expect(parseClockTime(value)).toBeUndefined();
    }
  });
});

describe("the week in the editor", () => {
  it("gives every weekday a row, earliest window first", () => {
    const draft = hoursToDraft(SETTINGS.openingHours);

    expect(draft).toHaveLength(7);
    expect(draft.map((row) => row.dayOfWeek)).toEqual([1, 2, 3, 4, 5, 6, 7]);
    expect(draft[0]!.windows).toEqual([
      { opensAt: "11:00", closesAt: "14:00" },
      { opensAt: "17:00", closesAt: "24:00" },
    ]);
    expect(draft[1]!.windows).toEqual([{ opensAt: "00:00", closesAt: "02:00" }]);
    expect(draft[2]!.windows).toEqual([]);
  });

  it("drops the rows the administrator never filled in", () => {
    const hours = draftToOpeningHours([day(1, [["11:00", "14:00"], ["", ""]]), day(2, [])]);

    expect(hours).toEqual([{ dayOfWeek: 1, opensAt: "11:00", closesAt: "14:00" }]);
  });

  it("round-trips the published week", () => {
    expect(draftToOpeningHours(hoursToDraft(SETTINGS.openingHours))).toEqual([
      { dayOfWeek: 1, opensAt: "11:00", closesAt: "14:00" },
      { dayOfWeek: 1, opensAt: "17:00", closesAt: "24:00" },
      { dayOfWeek: 2, opensAt: "00:00", closesAt: "02:00" },
    ]);
  });

  it("names the days as a diner's week reads", () => {
    expect([1, 5, 7].map(dayLabel)).toEqual(["Monday", "Friday", "Sunday"]);
  });
});

describe("the first problem with the edited hours", () => {
  it("accepts an empty week and windows that only touch", () => {
    expect(hoursError([day(1, [])])).toBeUndefined();
    expect(hoursError([day(1, [["11:00", "14:00"], ["14:00", "22:00"]])])).toBeUndefined();
    expect(hoursError([day(5, [["18:00", "24:00"]]), day(6, [["00:00", "02:00"]])])).toBeUndefined();
  });

  it("asks for both times before anything else", () => {
    expect(hoursError([day(1, [["11:00", ""]])])).toBe("Enter both an opening and a closing time.");
    expect(hoursError([day(1, [["", "14:00"]])])).toBe("Enter both an opening and a closing time.");
  });

  it("refuses a window that does not close after it opens", () => {
    expect(hoursError([day(1, [["14:00", "11:00"]])])).toBe("A window must close after it opens.");
    expect(hoursError([day(1, [["14:00", "14:00"]])])).toBe("A window must close after it opens.");
  });

  it("refuses overlapping windows and more than two a day, in the server's own words", () => {
    expect(hoursError([day(1, [["11:00", "15:00"], ["14:00", "22:00"]])]))
      .toBe("Opening hours for one day must not overlap.");
    expect(hoursError([day(1, [["14:00", "22:00"], ["11:00", "15:00"]])]))
      .toBe("Opening hours for one day must not overlap.");
    expect(hoursError([day(1, [["08:00", "10:00"], ["11:00", "14:00"], ["17:00", "22:00"]])]))
      .toBe("Set at most two opening windows a day.");
  });
});

describe("the name and the diner message", () => {
  it("asks for a name a diner can read", () => {
    expect(nameError("Casa Verde")).toBeUndefined();
    expect(nameError("  Casa Verde  ")).toBeUndefined();
    expect(nameError("")).toBe("Enter the name diners see.");
    expect(nameError("   ")).toBe("Enter the name diners see.");
    expect(nameError("x".repeat(121))).toBe("Keep the name to 120 characters.");
    expect(nameError("Casa\nVerde")).toBe("The name must not contain control characters.");
  });

  it("trims the note and treats a blank one as no note at all", () => {
    expect(normalizeNote("  Back in 15 minutes.  ")).toBe("Back in 15 minutes.");
    expect(normalizeNote("   ")).toBeNull();
    expect(normalizeNote("")).toBeNull();
  });

  it("holds the note to what the contract accepts", () => {
    expect(noteError("Back soon")).toBeUndefined();
    expect(noteError("x".repeat(140))).toBeUndefined();
    expect(noteError("x".repeat(141))).toBe("Keep the note to 140 characters.");
    expect(noteError("Back\nsoon")).toBe("The note must not contain control characters.");
  });

  it("reads the pause time in Philippine time, not the reader's", () => {
    // 11:42Z is 19:42 in Manila, whatever the machine running this is set to.
    expect(pausedAtLabel("2026-12-11T11:42:00Z")).toMatch(/^7:42\s?PM$/i);
  });
});

describe("payment methods", () => {
  it("uses the brand spellings a diner sees, not the wire names", () => {
    expect(["card", "gcash", "paymaya", "qrph"].map((method) => paymentMethodLabel(method as "card")))
      .toEqual(["Card", "GCash", "Maya", "QR Ph"]);
  });

  it("names what the PayMongo setup supports as a sentence", () => {
    expect(paymentMethodSentence([])).toBe("");
    expect(paymentMethodSentence(["card"])).toBe("Card");
    expect(paymentMethodSentence(["card", "gcash"])).toBe("Card and GCash");
    expect(paymentMethodSentence(["card", "gcash", "paymaya"])).toBe("Card, GCash and Maya");
  });

  it("shows the restaurant's own choice, or what its setup already offers", () => {
    const draft = draftFromSettings(SETTINGS);

    expect(selectedMethods(draft, SETTINGS)).toEqual(["gcash"]);
    expect(selectedMethods({ ...draft, paymentMethods: null }, SETTINGS)).toEqual(["gcash"]);
    expect(selectedMethods({ ...draft, paymentMethods: null },
      { ...SETTINGS, paymentMethods: { supported: ["card", "gcash"], selected: null, effective: ["card", "gcash"] } }))
      .toEqual(["card", "gcash"]);
  });
});

describe("the document a save sends", () => {
  it("carries the trimmed name, the logo, the week and the choice, and nothing else", () => {
    const request = requestFromDraft({ ...draftFromSettings(SETTINGS), name: "  Casa Verde Kitchen  " });

    expect(Object.keys(request).sort()).toEqual(["logoImageId", "name", "openingHours", "paymentMethods"]);
    expect(request.name).toBe("Casa Verde Kitchen");
    expect(request.logoImageId).toBe(SETTINGS.logoImageId);
    expect(request.openingHours).toHaveLength(3);
    expect(request.paymentMethods).toEqual(["gcash"]);
  });

  it("never carries the accepting-orders switch, which has its own operations", () => {
    expect(JSON.stringify(requestFromDraft(draftFromSettings(SETTINGS)))).not.toContain("acceptingOrders");
  });

  it("is dirty only once the form says something else", () => {
    const draft = draftFromSettings(SETTINGS);

    expect(draftChanged(draft, SETTINGS)).toBe(false);
    expect(draftChanged({ ...draft, name: "Casa Azul" }, SETTINGS)).toBe(true);
    expect(draftChanged({ ...draft, logoImageId: null }, SETTINGS)).toBe(true);
    expect(draftChanged({ ...draft, paymentMethods: ["card"] }, SETTINGS)).toBe(true);
    expect(draftChanged({ ...draft, hours: hoursToDraft([]) }, SETTINGS)).toBe(true);
    // The same name with padding around it is the same document, because a save trims it.
    expect(draftChanged({ ...draft, name: "  Casa Verde  " }, SETTINGS)).toBe(false);
  });
});
