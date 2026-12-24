import { PAPER_CHARACTERS, wrapText } from "./print-view";
import type { PrintDocument, PrintLine, PrinterPaper } from "./print-view";

/**
 * One document as ESC/POS bytes. It is a pure function of the document: no DOM, no network and no device, so the
 * byte stream a 58 mm roll gets can be asserted on directly.
 *
 * <p>Only the commands every thermal printer in this class implements are used — initialise, justify, emphasise,
 * feed, cut and the drawer kick — because a receipt that prints on one brand and not another is worse than a
 * plain one.
 */
const ESC = 0x1b;
const GS = 0x1d;
const LF = 0x0a;

/** The four alignment values ESC a takes, keyed by the document's own words. */
const ALIGNMENT: Readonly<Record<NonNullable<PrintLine["align"]>, number>> = { left: 0, center: 1, right: 2 };

/** Initialise the printer: ESC @ clears whatever the last document left set. */
const INITIALISE = [ESC, 0x40];
/** Feed three lines and cut, so the tear is below the last line rather than through it. */
const FEED_AND_CUT = [GS, 0x56, 0x42, 0x03];
/** Kick the drawer connected to pin 2, the pin every counter drawer in this class is wired to. */
const DRAWER_KICK = [ESC, 0x70, 0x00, 0x19, 0xfa];

/**
 * Encodes text for the printer's default code page. Anything outside Latin-1 is replaced rather than dropped, so
 * a character the roll cannot print never silently shortens a money line.
 */
function encode(text: string): number[] {
  const bytes: number[] = [];
  for (const character of text) {
    const point = character.codePointAt(0) ?? 0x3f;
    if (point === 0x20ac) bytes.push(0x45, 0x55, 0x52); // the euro sign, spelled out
    else if (point === 0x20b1) bytes.push(0x50); // the peso sign, which these rolls print as P
    else if (point < 0x100) bytes.push(point);
    else bytes.push(0x3f);
  }
  return bytes;
}

/** The bytes one line takes: its alignment, its emphasis, its text and the line feed. */
function lineBytes(line: PrintLine, width: number): number[] {
  const bytes: number[] = [ESC, 0x61, ALIGNMENT[line.align ?? "left"]];
  if (line.emphasis) bytes.push(ESC, 0x45, 0x01);
  for (const wrapped of wrapText(line.text, width)) {
    bytes.push(...encode(wrapped), LF);
  }
  if (line.emphasis) bytes.push(ESC, 0x45, 0x00);
  return bytes;
}

/** The whole document, ready to be written to a device. */
export function escposBytes(document: PrintDocument): Uint8Array {
  const width = PAPER_CHARACTERS[document.paper];
  const bytes: number[] = [...INITIALISE];
  if (document.openDrawer) bytes.push(...DRAWER_KICK);
  for (const line of document.lines) {
    bytes.push(...lineBytes(line, width));
  }
  if (document.cut) bytes.push(...FEED_AND_CUT);
  else bytes.push(LF, LF);
  return Uint8Array.from(bytes);
}

/** A one-line page that proves a pairing works, in the width it was paired on. */
export function testPageDocument(paper: PrinterPaper, deviceLabel: string): PrintDocument {
  return {
    paper,
    cut: true,
    openDrawer: false,
    lines: [
      { text: "QuickDish test page", align: "center", emphasis: true },
      { text: deviceLabel, align: "center" },
      { text: `${paper} · ${PAPER_CHARACTERS[paper]} characters` , align: "center" },
      { text: "" },
      { text: "0123456789".repeat(Math.ceil(PAPER_CHARACTERS[paper] / 10)).slice(0, PAPER_CHARACTERS[paper]) },
    ],
  };
}
