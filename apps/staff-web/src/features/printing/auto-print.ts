"use client";

import { adminRequest } from "../shared/admin-api";
import { staffReceiptSchema } from "../orders/receipt-schema";
import { receiptPrintSchema } from "../orders/receipt-schema";
import { queueReceiptJob, reportPrintJob } from "./print-api";
import type { PrintTask } from "./print-queue";
import { receiptDocument } from "./print-view";
import type { PrintJobState } from "./print-view";
import type { ReceiptPrinter } from "./useReceiptPrinter";

/**
 * Prints a receipt the moment a sale is settled, on a counter whose register has a receipt printer paired.
 *
 * <p>It keeps the order every receipt print in this product keeps: the document is read, the print is recorded,
 * and only then is anything sent, so an unrecorded print never happened. It prints to the paired device only.
 * Where the register has a printer the browser cannot reach, the job is reported {@code OFFLINE} rather than
 * printed — the document is still printable once the device returns, and the cashier opens the receipt and prints
 * it through the browser, which is the declared fallback.
 */
export async function autoPrintReceipt(input: {
  documentPath: string;
  printsPath: string;
  printer: ReceiptPrinter;
  enqueue: (task: PrintTask) => number;
}): Promise<PrintJobState> {
  const { documentPath, printsPath, printer, enqueue } = input;
  if (!printer.printer || !printer.registerId) return "QUEUED";
  const staffReceipt = await adminRequest(documentPath, staffReceiptSchema);
  await adminRequest(printsPath, receiptPrintSchema, { method: "POST", body: "{}" });
  const job = await queueReceiptJob(printer.registerId, staffReceipt.receiptId).catch(() => undefined);
  if (!printer.device) {
    if (job) await reportPrintJob(job.id, "OFFLINE").catch(() => undefined);
    return "OFFLINE";
  }
  return new Promise<PrintJobState>((resolve) => {
    enqueue({
      transport: "DEVICE",
      document: receiptDocument(staffReceipt, printer.paper),
      onSettled: (result) => {
        if (job) void reportPrintJob(job.id, result.state, result.errorCode).catch(() => undefined);
        resolve(result.state);
      },
    });
  });
}
