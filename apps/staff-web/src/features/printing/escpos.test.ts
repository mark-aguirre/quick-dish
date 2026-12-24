// @vitest-environment node
import { describe, expect, it } from "vitest";
import { escposBytes, testPageDocument } from "./escpos";
import { PAPER_CHARACTERS, columns, printFailureSentence, printStateLabel, receiptDocument, wrapText } from "./print-view";
import type { PrintDocument } from "./print-view";
import { receipt, staffReceipt } from "../orders/receipt-fixtures";

const ESC = 0x1b;
const GS = 0x1d;
const LF = 0x0a;

/** The bytes as text, so an assertion can say what a line reads rather than which code points it holds. */
function text(bytes: Uint8Array): string {
  return String.fromCharCode(...bytes);
}

function document(overrides: Partial<PrintDocument> = {}): PrintDocument {
  return { paper: "80MM", lines: [{ text: "Casa Verde" }], cut: false, openDrawer: false, ...overrides };
}

describe("ESC/POS bytes", () => {
  it("initialises the printer before anything it prints", () => {
    const bytes = escposBytes(document());

    // ESC @ clears whatever the last document left set, so a bold total never bleeds into the next receipt.
    expect([...bytes.slice(0, 2)]).toEqual([ESC, 0x40]);
  });

  it("writes each line with its alignment and ends it with a feed", () => {
    const bytes = escposBytes(document({ lines: [{ text: "Hi", align: "center" }] }));

    expect([...bytes]).toEqual([ESC, 0x40, ESC, 0x61, 1, 0x48, 0x69, LF, LF, LF]);
  });

  it("turns emphasis on for one line and off again after it", () => {
    const bytes = escposBytes(document({ lines: [{ text: "TOTAL", emphasis: true }, { text: "after" }] }));
    const stream = [...bytes];

    expect(stream.slice(5, 7)).toEqual([ESC, 0x45]);
    expect(stream).toContainEqual(0x00);
    // The second line is plain: emphasis is cleared rather than left on for the rest of the roll.
    expect(text(bytes)).toContain("after");
  });

  it("cuts the paper when the document asks, and only feeds when it does not", () => {
    expect([...escposBytes(document({ cut: true })).slice(-4)]).toEqual([GS, 0x56, 0x42, 0x03]);
    expect([...escposBytes(document({ cut: false })).slice(-2)]).toEqual([LF, LF]);
  });

  it("kicks the drawer only when the document is one that takes cash", () => {
    const kick = [ESC, 0x70, 0x00, 0x19, 0xfa];

    expect([...escposBytes(document({ openDrawer: true })).slice(2, 7)]).toEqual(kick);
    expect([...escposBytes(document({ openDrawer: false }))]).not.toContain(0xfa);
  });

  it("prints the peso sign as the letter these rolls can print", () => {
    // The glyph is outside the default code page. Printing a P keeps the figure readable; dropping the character
    // would leave a money line that reads as a bare number.
    expect(text(escposBytes(document({ lines: [{ text: "₱342.00" }] })))).toContain("P342.00");
  });

  it("replaces a character the roll cannot print rather than dropping it", () => {
    const printed = text(escposBytes(document({ lines: [{ text: "甲" }] })));

    expect(printed).toContain("?");
  });

  it("wraps a line to the roll it is printing on", () => {
    const narrow = escposBytes(document({ paper: "58MM", lines: [{ text: "a".repeat(40) }] }));

    // 32 characters per line on a 58 mm roll, so forty of them are two lines and nothing runs off the paper.
    expect(text(narrow).split(String.fromCharCode(LF)).filter((line) => line.includes("a"))).toHaveLength(2);
  });
});

describe("laying out a thermal line", () => {
  it("pads a label and an amount to the width of the roll", () => {
    expect(columns("Total", "P342.00", 32)).toHaveLength(32);
    expect(columns("Total", "P342.00", 32)).toBe(`Total${" ".repeat(20)}P342.00`);
  });

  it("truncates a label that would collide with its amount, never the amount", () => {
    const line = columns("A very long product name indeed", "P1,234.00", 20);

    expect(line).toHaveLength(20);
    expect(line).toContain("P1,234.00");
  });

  it("breaks a paragraph on spaces and cuts a word longer than the roll", () => {
    expect(wrapText("one two three", 7)).toEqual(["one two", "three"]);
    expect(wrapText("", 32)).toEqual([""]);
    expect(wrapText("abcdefghij", 4)[0]).toBe("abcd");
  });

  it("holds the two roll widths this product supports", () => {
    expect(PAPER_CHARACTERS).toEqual({ "58MM": 32, "80MM": 48 });
  });
});

describe("the receipt as a thermal document", () => {
  it("keeps the non-accreditation notice on the narrow roll", () => {
    const narrow = receiptDocument(staffReceipt(), "58MM");
    const printed = narrow.lines.map((line) => line.text).join(" ");

    expect(printed).toContain("not a BIR-accredited receipt");
    // Every line fits the roll, notice included: it is wrapped rather than shortened.
    expect(narrow.lines.every((line) => line.text.length <= 32)).toBe(true);
  });

  it("marks a second copy as a reprint, at the top where it cannot be missed", () => {
    const reprint = receiptDocument(staffReceipt({ reprint: true }), "80MM");

    expect(reprint.lines[0]?.text).toBe("REPRINT");
  });

  it("opens the drawer for a cash sale and leaves it shut for an online one", () => {
    const paidBy = (method: "cash" | "gcash") =>
      staffReceipt({ receipt: { ...receipt(), payment: { ...receipt().payment, method } } });

    expect(receiptDocument(paidBy("cash"), "80MM").openDrawer).toBe(true);
    expect(receiptDocument(paidBy("gcash"), "80MM").openDrawer).toBe(false);
  });

  it("prints the receipt number the document was issued with", () => {
    const printed = receiptDocument(staffReceipt(), "80MM").lines.map((line) => line.text);

    expect(printed).toContain(staffReceipt().receipt.receiptNumber);
  });
});

describe("what a cashier is told about a print", () => {
  it("names each state in the words the screen uses", () => {
    expect(printStateLabel("QUEUED")).toBe("Queued");
    expect(printStateLabel("PRINTED")).toBe("Printed");
    expect(printStateLabel("FAILED")).toBe("Failed");
    expect(printStateLabel("OFFLINE")).toBe("Printer offline");
  });

  it("gives every failure a sentence that says what to do, and never the driver's own", () => {
    for (const code of ["DEVICE_NOT_FOUND", "PERMISSION_DENIED", "TRANSPORT_UNSUPPORTED", "WRITE_TIMEOUT", "WRITE_FAILED"]) {
      expect(printFailureSentence(code), code).not.toBe("");
      expect(printFailureSentence(code), code).not.toContain("_");
    }
    expect(printFailureSentence(null)).toBe("The printer did not finish this document. Try again.");
    expect(printFailureSentence("SOMETHING_NEW")).toBe("The printer did not finish this document. Try again.");
  });
});

describe("the test page", () => {
  it("prints the width it was paired on, so a 58 mm roll shows 32 characters", () => {
    const page = testPageDocument("58MM", "Epson TM-T20");

    expect(page.paper).toBe("58MM");
    expect(page.lines.map((line) => line.text)).toContain("58MM · 32 characters");
    expect(page.lines.at(-1)?.text).toHaveLength(32);
    // Nothing is sold by a test page, so the drawer stays shut.
    expect(page.openDrawer).toBe(false);
  });
});
