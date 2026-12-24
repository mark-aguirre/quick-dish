// @vitest-environment node
import { afterEach, describe, expect, it, vi } from "vitest";
import {
  AUDIT_EVENT_LABELS,
  CATEGORIES,
  CATEGORY_LABELS,
  MAX_RANGE_DAYS,
  auditQuery,
  auditRefusalSentence,
  detailLabel,
  eventLabel,
  formatOccurredAt,
  isUsableRange,
  rangeForPreset,
  subjectSentence,
} from "./audit-view";
import { auditEventNameSchema } from "./audit-schema";

afterEach(() => vi.useRealTimers());

describe("the audit event catalog", () => {
  it("labels every name the contract declares, and labels nothing twice", () => {
    const names = Object.keys(AUDIT_EVENT_LABELS);

    expect(names).toHaveLength(75);
    for (const name of names) {
      const label = AUDIT_EVENT_LABELS[name as keyof typeof AUDIT_EVENT_LABELS];
      expect(auditEventNameSchema.safeParse(name).success, name).toBe(true);
      expect(label, name).not.toBe("");
      expect(label, name).not.toContain("_");
    }
    expect(new Set(Object.values(AUDIT_EVENT_LABELS)).size).toBe(names.length);
  });

  it("refuses a name this console has no label for, rather than showing upper snake case", () => {
    expect(auditEventNameSchema.safeParse("SOMETHING_NEW").success).toBe(false);
    expect(eventLabel("MENU_PRICE_CHANGED")).toBe("Price changed");
    expect(eventLabel("MANAGER_OVERRIDE_USED")).toBe("Manager approval used");
  });

  it("names the three acts a member of counter staff takes on a table's tab", () => {
    expect(eventLabel("TAB_OPENED_BY_STAFF")).toBe("Tab opened by staff");
    expect(eventLabel("TAB_ROUND_ADDED_BY_STAFF")).toBe("Round added by staff");
    expect(eventLabel("TAB_SPLIT_PREPARED_BY_STAFF")).toBe("Bill split by staff");
  });

  it("names all six areas", () => {
    expect(CATEGORIES.map((category) => CATEGORY_LABELS[category])).toEqual(["Menu", "Money", "Settings", "Staff", "Shift", "Privacy"]);
  });
});

describe("the audit window", () => {
  it("reads a preset in the restaurant's own zone", () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-03-15T20:30:00Z")); // 04:30 on 16 March in Manila

    expect(rangeForPreset("today")).toEqual({ from: "2026-03-16", to: "2026-03-16" });
    expect(rangeForPreset("7-days")).toEqual({ from: "2026-03-10", to: "2026-03-16" });
    expect(rangeForPreset("this-month")).toEqual({ from: "2026-03-01", to: "2026-03-16" });
  });

  it("accepts a window the API accepts and refuses the ones it would turn down", () => {
    expect(isUsableRange({ from: "2026-01-01", to: "2026-01-01" })).toBe(true);
    expect(isUsableRange({ from: "2026-01-01", to: "2026-04-02" })).toBe(true); // 92 days
    expect(isUsableRange({ from: "2026-01-01", to: "2026-04-03" })).toBe(false); // 93
    expect(isUsableRange({ from: "2026-01-02", to: "2026-01-01" })).toBe(false);
    expect(isUsableRange({ from: "", to: "2026-01-01" })).toBe(false);
    expect(MAX_RANGE_DAYS).toBe(92);
  });

  it("asks only for the filters that are set", () => {
    expect(auditQuery({ from: "2026-03-01", to: "2026-03-15" }, { category: "", actorId: "", page: 0, size: 25 }))
      .toBe("from=2026-03-01&to=2026-03-15&page=0&size=25");
    expect(auditQuery({ from: "2026-03-01", to: "2026-03-15" }, { category: "MONEY", actorId: "a-1", page: 2, size: 25 }))
      .toBe("from=2026-03-01&to=2026-03-15&category=MONEY&actorId=a-1&page=2&size=25");
  });
});

describe("how a row reads", () => {
  it("says when, in the restaurant's zone", () => {
    // 01:05 UTC is 09:05 in Manila, which is the hour the restaurant reads.
    const shown = formatOccurredAt("2026-03-15T01:05:00Z");

    expect(shown).toContain("Mar");
    expect(shown).toContain("15");
    expect(shown).toContain("9:05");
    expect(formatOccurredAt("not a date")).toBe("not a date");
  });

  it("names what the act was done to, with the name it had at the time", () => {
    expect(subjectSentence({ subjectType: "PRODUCT", subjectLabel: "Chicken adobo" })).toBe("Product · Chicken adobo");
    expect(subjectSentence({ subjectType: "TAB_SHARE", subjectLabel: null })).toBe("Tab share");
  });

  it("reads a details key as a label and drops the unit from a money key", () => {
    expect(detailLabel("previousCentavos")).toBe("Previous");
    expect(detailLabel("changedFields")).toBe("Changed fields");
    expect(detailLabel("reasonCode")).toBe("Reason code");
  });

  it("explains a refusal in the product's own words", () => {
    expect(auditRefusalSentence("audit-range-invalid", 400)).toContain("92 days or fewer");
    expect(auditRefusalSentence("forbidden", 403)).toBe("Your account can't read the audit log.");
    expect(auditRefusalSentence(undefined, 500)).toContain("could not be loaded");
  });
});
