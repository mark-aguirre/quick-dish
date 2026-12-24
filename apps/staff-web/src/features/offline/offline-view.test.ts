// @vitest-environment node
import { describe, expect, it } from "vitest";
import {
  OFFLINE_AVAILABLE_ACTIONS,
  OFFLINE_COMMAND_KINDS,
  OFFLINE_COMMAND_LABELS,
  OFFLINE_CONFLICT_SENTENCES,
  OFFLINE_PAYMENT_REFUSAL,
  OFFLINE_REFUSED_ACTIONS,
  conflictSentence,
  unsyncedSentence,
} from "./offline-view";
import type { OfflineConflictCode } from "./offline-view";

describe("what a terminal may do with no network", () => {
  it("permits four cash acts and no provider payment at all", () => {
    expect(OFFLINE_COMMAND_KINDS).toEqual(["COLLECT_ORDER_CASH", "COLLECT_SHARE_CASH", "RECORD_DRAWER_MOVEMENT", "HOLD_CART"]);
    // Nothing in the list reaches a provider: only the provider can say an online payment arrived.
    expect(OFFLINE_COMMAND_KINDS.join(" ")).not.toMatch(/CARD|GCASH|ONLINE|CHECKOUT/i);
  });

  it("labels every queueable act in words a cashier reads", () => {
    for (const kind of OFFLINE_COMMAND_KINDS) {
      expect(OFFLINE_COMMAND_LABELS[kind], kind).not.toBe("");
      expect(OFFLINE_COMMAND_LABELS[kind], kind).not.toContain("_");
    }
  });

  it("says plainly that online payments and the day close are refused", () => {
    expect(OFFLINE_AVAILABLE_ACTIONS.length).toBeGreaterThan(0);
    expect(OFFLINE_REFUSED_ACTIONS.join(" ")).toContain("Card and e-wallet payments");
    expect(OFFLINE_REFUSED_ACTIONS.join(" ")).toContain("Z-read");
    expect(OFFLINE_PAYMENT_REFUSAL).toContain("only the provider can confirm one");
  });
});

describe("what a cashier is told about a refused act", () => {
  it("gives every conflict code a sentence, with no backend prose in it", () => {
    const codes = Object.keys(OFFLINE_CONFLICT_SENTENCES) as OfflineConflictCode[];

    expect(codes).toHaveLength(8);
    for (const code of codes) {
      const sentence = conflictSentence(code);
      expect(sentence, code).not.toBe("");
      expect(sentence, code).not.toContain("_");
      expect(sentence, code).toMatch(/\.$/);
    }
  });

  it("answers a code it has never seen with a sentence rather than nothing", () => {
    expect(conflictSentence("SOMETHING_NEW" as OfflineConflictCode)).toBe("The server could not apply this act.");
  });
});

describe("the count that holds the day open", () => {
  it.each([
    [0, "Everything taken offline has synced."],
    [1, "1 act taken offline is waiting to sync."],
    [4, "4 acts taken offline are waiting to sync."],
  ])("states %i waiting as a sentence", (count, sentence) => {
    expect(unsyncedSentence(count)).toBe(sentence);
  });
});
