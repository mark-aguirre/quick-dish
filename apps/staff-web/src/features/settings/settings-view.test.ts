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
  formatTin,
  requestFromDraft,
  selectedMethods,
  serviceChargeBasisPoints,
  serviceChargeError,
  serviceChargePercentText,
  taxDraftFromSettings,
  taxError,
  taxRequestFromDraft,
  tinDigits,
  type DayDraft,
  type RestaurantSettings,
} from "./settings-view";

const SETTINGS: RestaurantSettings = {
  name: "Casa Verde",
  slug: "casa-verde",
  orderingMode: "PAY_PER_ORDER",
  logoImageId: "0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90",
  openingHours: [
    { dayOfWeek: 1, opensAt: "17:00", closesAt: "24:00" },
    { dayOfWeek: 1, opensAt: "11:00", closesAt: "14:00" },
    { dayOfWeek: 2, opensAt: "00:00", closesAt: "02:00" },
  ],
  timeZone: "Asia/Manila",
  serviceChargeRateBasisPoints: 0,
  openNow: true,
  paymentMethods: { supported: ["card", "gcash", "qrph"], selected: ["gcash"], effective: ["gcash"] },
  ordering: { acceptingOrders: true, pausedAt: null, note: null, updatedAt: "2026-12-11T03:00:00Z" },
  tax: {
    vatRegistration: "VAT_REGISTERED",
    registeredName: "Casa Verde Food Corporation",
    tin: "123-456-789",
    businessAddress: "12 Mabini Street, Cebu City",
    branchCode: null,
    birPermit: null,
    invoiceSeries: null,
    birPermitNumber: null,
    birPermitIssuedOn: null,
    birPermitValidUntil: null,
    birMin: null,
    birSerialNumber: null,
    birAccreditationNumber: null,
    invoiceSeriesPrefix: null,
    invoiceSeriesStart: 1,
    invoiceSeriesEnd: null,
    invoiceSeriesLocked: false,
    invoiceSeriesExhausted: false,
    official: false,
  },
  privacy: {
    claimEvidenceRetentionDays: 1825,
    staffChangeRetentionDays: 1095,
    dsrRecordRetentionDays: 1095,
    dpo: { name: "Ana Reyes", email: "dpo@casaverde.example", phone: null },
    npcRegistrationNumber: null,
    consentRequiredFrom: "2026-12-18T03:00:00Z",
    noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0",
    noticePublishedAt: "2026-12-11T03:00:00Z",
    claimsWithoutConsentCount: 0,
    claimsWithPurgedEvidenceCount: 0,
    auditTrailRetention: "kept for ten years",
  },  updatedAt: "2026-12-11T03:00:00Z",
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

describe("the tax identity", () => {
  it("reads the stored identity as the document states it", () => {
    // `registeredName` is non-null in the response: a restaurant that entered none reads back its display
    // name from the API, so there is no null for this function to substitute for.
    expect(taxDraftFromSettings(SETTINGS)).toEqual({
      vatRegistration: "VAT_REGISTERED",
      registeredName: "Casa Verde Food Corporation",
      tin: "123-456-789",
      businessAddress: "12 Mabini Street, Cebu City",
      branchCode: "",
      birPermit: "",
      invoiceSeries: "",
      birPermitNumber: "",
      birPermitIssuedOn: "",
      birPermitValidUntil: "",
      birMin: "",
      birSerialNumber: "",
      birAccreditationNumber: "",
      invoiceSeriesPrefix: "",
      // A restaurant that has entered no series reads 1, which prints the gap-free counter unchanged.
      invoiceSeriesStart: "1",
      invoiceSeriesEnd: "",
    });
  });

  it.each([
    ["123-456-789", "123456789"],
    ["123 456 789", "123456789"],
    ["123456789000", "123456789000"],
  ])("stores a TIN typed as %s as digits only", (typed, stored) => {
    expect(tinDigits(typed)).toBe(stored);
    expect(taxRequestFromDraft({ ...taxDraftFromSettings(SETTINGS), tin: typed }).tin).toBe(stored);
  });

  it.each([
    ["123456789", "123-456-789"],
    ["123456789000", "123-456-789-000"],
  ])("prints %s as %s", (digits, printed) => {
    expect(formatTin(digits)).toBe(printed);
  });

  it("clears a field the administrator emptied with an explicit null", () => {
    const request = taxRequestFromDraft({ ...taxDraftFromSettings(SETTINGS), tin: "", businessAddress: "  " });

    expect(request.tin).toBeNull();
    expect(request.businessAddress).toBeNull();
    expect(request.branchCode).toBeNull();
  });

  it("trims the free text a receipt prints word for word", () => {
    const request = taxRequestFromDraft({ ...taxDraftFromSettings(SETTINGS), birPermit: "  Permit 0123  ", invoiceSeries: " OR 1 to 500 " });

    expect(request.birPermit).toBe("Permit 0123");
    expect(request.invoiceSeries).toBe("OR 1 to 500");
  });

  it.each([
    [{ registeredName: " " }, "Enter the registered business name."],
    [{ registeredName: "x".repeat(201) }, "Keep the registered business name to 200 characters."],
    [{ tin: "12A456789" }, "Enter the TIN as digits, with or without dashes."],
    [{ tin: "12345678" }, "Enter a 9-digit TIN, or 12 with the branch suffix."],
    [{ tin: "1234567890" }, "Enter a 9-digit TIN, or 12 with the branch suffix."],
    // 13 and 14 digits are what TaxSettings.normalizedTin refuses, so the card refuses them inline rather
    // than letting the save return a 400 the administrator cannot act on.
    [{ tin: "1234567890000" }, "Enter a 9-digit TIN, or 12 with the branch suffix."],
    [{ tin: "123-456-789-00000" }, "Enter a 9-digit TIN, or 12 with the branch suffix."],
    [{ branchCode: "12" }, "Enter the branch code as 3 to 5 digits."],
    [{ branchCode: "12a" }, "Enter the branch code as 3 to 5 digits."],
    [{ businessAddress: "x".repeat(301) }, "Keep the business address to 300 characters."],
    [{ birPermit: "x".repeat(301) }, "Keep the BIR permit to 300 characters."],
    [{ invoiceSeries: "x".repeat(301) }, "Keep the invoice series to 300 characters."],
    [{ birPermit: "Permit\u0007" }, "These details must not contain control characters."],
  ])("refuses %o before the server has to", (change, message) => {
    expect(taxError({ ...taxDraftFromSettings(SETTINGS), ...change })).toBe(message);
  });

  it.each([["123456789"], ["123-456-789"], ["123456789000"], ["123-456-789-000"], [""]])("accepts the TIN %s", (tin) => {
    expect(taxError({ ...taxDraftFromSettings(SETTINGS), tin })).toBeUndefined();
  });
});

describe("the document a save sends", () => {
  it("carries the trimmed name, the logo, the week, the ordering mode, the choice and the service charge, and nothing else", () => {
    const request = requestFromDraft({ ...draftFromSettings(SETTINGS), name: "  Casa Verde Kitchen  " });

    expect(Object.keys(request).sort()).toEqual([
      "logoImageId", "name", "openingHours", "orderingMode", "paymentMethods", "privacy", "serviceChargeRateBasisPoints", "tax",
    ]);
    expect(request.name).toBe("Casa Verde Kitchen");
    expect(request.logoImageId).toBe(SETTINGS.logoImageId);
    expect(request.openingHours).toHaveLength(3);
    expect(request.paymentMethods).toEqual(["gcash"]);
    // A whole-document save always states the rate, because an omitted field would switch the charge off.
    expect(request.serviceChargeRateBasisPoints).toBe(0);
  });

  // The conversion is textual, so a rate with two decimal places is an exact integer and never a float.
  it.each([
    ["", 0],
    ["0", 0],
    ["10", 1000],
    ["12.5", 1250],
    ["12.05", 1205],
    ["20", 2000],
  ])("sends %s percent as %i basis points", (percent, expected) => {
    expect(serviceChargeBasisPoints(percent)).toBe(expected);
    expect(serviceChargeError(percent)).toBeUndefined();
  });

  it.each([["20.01"], ["21"], ["-1"], ["10.123"], ["ten"], ["1e2"]])("refuses the rate %s", (percent) => {
    expect(serviceChargeBasisPoints(percent)).toBeUndefined();
    expect(serviceChargeError(percent)).toContain("0 to 20%");
  });

  it("shows a stored rate back as the percentage it was typed as, and zero as blank", () => {
    expect(serviceChargePercentText(0)).toBe("");
    expect(serviceChargePercentText(1000)).toBe("10");
    expect(serviceChargePercentText(1250)).toBe("12.5");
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
    expect(draftChanged({ ...draft, orderingMode: "TABLE_TAB" }, SETTINGS)).toBe(true);
    expect(draftChanged({ ...draft, hours: hoursToDraft([]) }, SETTINGS)).toBe(true);
    expect(draftChanged({ ...draft, tax: { ...draft.tax, vatRegistration: "NON_VAT" } }, SETTINGS)).toBe(true);
    // The same TIN typed without its dashes is the same TIN, because a save stores the digits.
    expect(draftChanged({ ...draft, tax: { ...draft.tax, tin: "123456789" } }, SETTINGS)).toBe(false);
    // The same name with padding around it is the same document, because a save trims it.
    expect(draftChanged({ ...draft, name: "  Casa Verde  " }, SETTINGS)).toBe(false);
  });
});
