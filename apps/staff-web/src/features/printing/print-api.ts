"use client";

import { adminRequest } from "../shared/admin-api";
import { printJobSchema, registerPrinterListSchema, registerPrinterSchema } from "./printing-schema";
import type { PrintJob, PrinterPaper, PrinterRole, PrinterTransport, RegisterPrinter } from "./print-view";

/**
 * The console's calls into the printing routes. Every write carries its own `clientRequestId`, so a double-tapped
 * Print replays the job it already queued rather than queueing a second document.
 */

/** The printers paired to one register, retired ones included. */
export async function listPrinters(registerId: string, signal?: AbortSignal): Promise<readonly RegisterPrinter[]> {
  const list = await adminRequest(`/api/printing/registers/${registerId}/printers`, registerPrinterListSchema, { signal });
  return list.items;
}

/** Pairs a printer to a register, or repairs or retires one. */
export async function savePrinter(registerId: string, body: {
  printerId?: string;
  role: PrinterRole;
  paper: PrinterPaper;
  transport: PrinterTransport;
  stationId?: string | null;
  deviceLabel: string;
  active?: boolean;
}): Promise<RegisterPrinter> {
  return adminRequest(`/api/printing/registers/${registerId}/printers`, registerPrinterSchema, {
    method: "POST",
    body: JSON.stringify({ clientRequestId: crypto.randomUUID(), ...body }),
  });
}

/** Queues one issued receipt for a register's printer. */
export async function queueReceiptJob(registerId: string, receiptId: string): Promise<PrintJob> {
  return adminRequest("/api/printing/jobs", printJobSchema, {
    method: "POST",
    body: JSON.stringify({ clientRequestId: crypto.randomUUID(), registerId, kind: "RECEIPT", receiptId }),
  });
}

/** Reports what the printer did with a queued job. */
export async function reportPrintJob(jobId: string, state: "PRINTED" | "FAILED" | "OFFLINE", errorCode?: string): Promise<PrintJob> {
  return adminRequest(`/api/printing/jobs/${jobId}/result`, printJobSchema, {
    method: "POST",
    body: JSON.stringify({ clientRequestId: crypto.randomUUID(), state, errorCode: state === "FAILED" ? errorCode ?? "WRITE_FAILED" : null }),
  });
}

/** Sends a failed or offline document again. It produces no new document and no new number. */
export async function retryPrintJob(jobId: string): Promise<PrintJob> {
  return adminRequest(`/api/printing/jobs/${jobId}/retry`, printJobSchema, {
    method: "POST",
    body: JSON.stringify({ clientRequestId: crypto.randomUUID() }),
  });
}
