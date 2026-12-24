import { z } from "zod";
import type { PrintJob, RegisterPrinter } from "./print-view";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const uuid = z.string().regex(UUID);

/**
 * The printing documents as the contract defines them, field for field. Unknown fields are dropped, so a field
 * the server adds and this schema does not name never reaches a screen.
 */
export const registerPrinterSchema: z.ZodType<RegisterPrinter> = z.object({
  id: uuid,
  registerId: uuid,
  role: z.enum(["RECEIPT", "KITCHEN"]),
  paper: z.enum(["58MM", "80MM"]),
  transport: z.enum(["WEBSERIAL", "WEBUSB", "BROWSER"]),
  stationId: uuid.nullable(),
  stationName: z.string().max(40).nullable(),
  deviceLabel: z.string().max(60),
  active: z.boolean(),
  updatedAt: z.string().max(64),
});

export const registerPrinterListSchema = z.object({ items: z.array(registerPrinterSchema).max(100) });

export const printJobSchema: z.ZodType<PrintJob> = z.object({
  id: uuid,
  registerId: uuid,
  kind: z.enum(["RECEIPT", "KITCHEN_TICKET"]),
  state: z.enum(["QUEUED", "PRINTED", "FAILED", "OFFLINE"]),
  attempts: z.number().int().min(0).max(1000),
  lastErrorCode: z.string().max(40).nullable(),
  receiptId: uuid.nullable(),
  orderId: uuid.nullable(),
  requestedBy: z.object({ id: uuid, displayName: z.string().max(120) }),
  createdAt: z.string().max(64),
  updatedAt: z.string().max(64),
});
