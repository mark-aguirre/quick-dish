import type { components } from "@quickdish/api-client";
import { amountRows, tenderRows } from "../orders/receipt-view";
import { formatManilaDateTime, formatPhp } from "../shared/format";

export type PrinterPaper = components["schemas"]["PrinterPaper"];
export type PrinterRole = components["schemas"]["PrinterRole"];
export type PrinterTransport = components["schemas"]["PrinterTransport"];
export type RegisterPrinter = components["schemas"]["RegisterPrinter"];
export type PrintJob = components["schemas"]["PrintJob"];
export type PrintJobState = components["schemas"]["PrintJobState"];
type StaffReceipt = components["schemas"]["StaffReceipt"];

/** How many characters one line holds, per roll width, in the printer's default font. */
export const PAPER_CHARACTERS: Readonly<Record<PrinterPaper, number>> = { "58MM": 32, "80MM": 48 };

/** One line of a document, in the two attributes every thermal printer has. */
export interface PrintLine {
  text: string;
  align?: "left" | "center" | "right";
  emphasis?: boolean;
}

/**
 * A document as the byte builder takes it: lines, a roll width, and what to do at the end. It is deliberately
 * free of receipts, tickets and the DOM, so one builder serves both documents and can be read on its own.
 */
export interface PrintDocument {
  paper: PrinterPaper;
  lines: readonly PrintLine[];
  /** Cuts the paper when the device supports it. */
  cut: boolean;
  /** Kicks the cash drawer, which a receipt does at the counter and a kitchen ticket never does. */
  openDrawer: boolean;
}

/** Wraps one paragraph to the roll's character width, breaking on spaces where it can. */
export function wrapText(text: string, width: number): string[] {
  if (width < 1) return [text];
  const words = text.split(/\s+/).filter((word) => word !== "");
  if (words.length === 0) return [""];
  const lines: string[] = [];
  let line = "";
  for (const word of words) {
    if (line === "") line = word.slice(0, width);
    else if (line.length + 1 + word.length <= width) line = `${line} ${word}`;
    else { lines.push(line); line = word.slice(0, width); }
    // A single word longer than the roll is cut rather than pushed off the paper.
    while (word.length > width && line === word.slice(0, width)) {
      lines.push(line);
      line = word.slice(lines.length * width, lines.length * width + width);
      if (line === "") break;
    }
  }
  if (line !== "") lines.push(line);
  return lines;
}

/** A label on the left and an amount on the right, padded to the roll's width. */
export function columns(left: string, right: string, width: number): string {
  const room = Math.max(width - right.length - 1, 1);
  const label = left.length > room ? left.slice(0, room) : left;
  return `${label}${" ".repeat(Math.max(width - label.length - right.length, 1))}${right}`;
}

/**
 * The restaurant's receipt as a thermal document. It prints what the dialog shows and nothing it does not: the
 * registered name and tax identity, the lines, the amounts, the tenders, the statutory claim, the reprint mark
 * and the notice — including the sentence that this is not a BIR-accredited receipt, which is never dropped to
 * fit a narrow roll.
 */
export function receiptDocument(staffReceipt: StaffReceipt, paper: PrinterPaper): PrintDocument {
  const width = PAPER_CHARACTERS[paper];
  const receipt = staffReceipt.receipt;
  const lines: PrintLine[] = [];
  const centered = (text: string) => wrapText(text, width).forEach((line) => lines.push({ text: line, align: "center" }));
  const plain = (text: string) => wrapText(text, width).forEach((line) => lines.push({ text: line }));

  if (staffReceipt.reprint) centered("REPRINT");
  lines.push({ text: receipt.restaurant.registeredName.slice(0, width), align: "center", emphasis: true });
  if (receipt.restaurant.businessAddress) centered(receipt.restaurant.businessAddress);
  if (receipt.restaurant.tin) centered(`TIN ${receipt.restaurant.tin}`);
  if (receipt.restaurant.branchCode) centered(`Branch code ${receipt.restaurant.branchCode}`);
  if (receipt.restaurant.birPermitNumber) centered(`Permit ${receipt.restaurant.birPermitNumber}`);
  if (receipt.restaurant.birMin) centered(`MIN ${receipt.restaurant.birMin}`);
  if (receipt.restaurant.birSerialNumber) centered(`Serial ${receipt.restaurant.birSerialNumber}`);
  lines.push({ text: "" });
  lines.push({ text: receipt.receiptNumber, align: "center", emphasis: true });
  plain(`Issued ${formatManilaDateTime(receipt.issuedAt)}`);
  plain(`Table ${receipt.order.chairLabel ? `${receipt.order.tableLabel} · ${receipt.order.chairLabel}` : receipt.order.tableLabel}`);
  lines.push({ text: "-".repeat(width) });

  for (const line of receipt.lines) {
    lines.push({ text: columns(`${line.quantity} x ${line.name}`, formatPhp(line.netLineTotalCentavos), width) });
  }
  lines.push({ text: "-".repeat(width) });
  // The same rows the dialog shows, from the same function, so the paper and the screen can never disagree
  // about an amount — including the best-eligible statutory discount and the service charge.
  for (const row of amountRows(receipt)) {
    const amount = row.deduction ? `-${formatPhp(row.centavos)}` : formatPhp(row.centavos);
    lines.push({ text: columns(row.label, amount, width), emphasis: row.total === true });
  }
  if (receipt.statutoryDiscount) {
    plain(`ID ${receipt.statutoryDiscount.maskedIdReference}`);
    if (staffReceipt.statutoryCustomerName) plain(staffReceipt.statutoryCustomerName);
  }
  lines.push({ text: "" });
  for (const tender of tenderRows(receipt)) {
    lines.push({ text: columns(tender.label, formatPhp(tender.amountCentavos), width) });
  }
  lines.push({ text: "" });
  centered(receipt.notice);
  return { paper, lines, cut: true, openDrawer: receipt.payment.method === "cash" };
}

/** What a job's state is called on screen. */
export function printStateLabel(state: PrintJobState): string {
  const labels: Record<PrintJobState, string> = {
    QUEUED: "Queued",
    PRINTED: "Printed",
    FAILED: "Failed",
    OFFLINE: "Printer offline",
  };
  return labels[state];
}

/**
 * One sentence per stable failure code. A device message is never shown: the codes are the product's own, and a
 * cashier needs to know what to do rather than what the driver said.
 */
export function printFailureSentence(code: string | null | undefined): string {
  const sentences: Record<string, string> = {
    DEVICE_NOT_FOUND: "No printer answered. Check that it is on and connected, then try again.",
    PERMISSION_DENIED: "This device has not been allowed to use the printer. Pair it in Printers.",
    TRANSPORT_UNSUPPORTED: "This browser cannot reach a printer directly. Print through the browser instead.",
    WRITE_TIMEOUT: "The printer did not finish the document in time. Check the paper, then try again.",
    WRITE_FAILED: "The printer refused the document. Check the paper and the cover, then try again.",
  };
  return code ? sentences[code] ?? "The printer did not finish this document. Try again." : "The printer did not finish this document. Try again.";
}
