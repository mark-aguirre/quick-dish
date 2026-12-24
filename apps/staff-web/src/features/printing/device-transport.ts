"use client";

import { escposBytes } from "./escpos";
import type { PrintDocument, PrinterPaper, PrinterTransport } from "./print-view";

/**
 * Sending a document to the printer on this counter. WebSerial is tried first and WebUSB second; a register with
 * no paired device keeps the browser's own dialog, which is what the kitchen board has always used and what the
 * printer settings screen calls the fallback.
 *
 * <p>Permission is granted once per device per origin, through a user gesture on the settings screen, and the
 * browser remembers it. Nothing here stores a serial number or a device path: the handle lives in the page and
 * the server only ever learns the label a person typed.
 */

/** The stable codes a failure is reported under. Never a device message and never part of a document. */
export type PrintErrorCode =
  | "DEVICE_NOT_FOUND"
  | "PERMISSION_DENIED"
  | "TRANSPORT_UNSUPPORTED"
  | "WRITE_TIMEOUT"
  | "WRITE_FAILED";

export class PrintTransportError extends Error {
  constructor(readonly code: PrintErrorCode) {
    super("The document could not be printed");
  }
}

/** How long one document has to reach the device before the attempt is a timeout. */
const WRITE_TIMEOUT_MS = 10_000;

interface SerialPortLike {
  open(options: { baudRate: number }): Promise<void>;
  close(): Promise<void>;
  readonly writable: WritableStream<Uint8Array> | null;
}

interface SerialLike {
  requestPort(): Promise<SerialPortLike>;
  getPorts(): Promise<SerialPortLike[]>;
}

interface UsbEndpointLike { endpointNumber: number; direction: "in" | "out"; type: string }
interface UsbAlternateLike { alternateSetting: number; interfaceClass: number; endpoints: UsbEndpointLike[] }
interface UsbInterfaceLike { interfaceNumber: number; alternates: UsbAlternateLike[] }
interface UsbConfigurationLike { interfaces: UsbInterfaceLike[] }
interface UsbDeviceLike {
  readonly configuration: UsbConfigurationLike | null;
  readonly configurations: UsbConfigurationLike[];
  open(): Promise<void>;
  close(): Promise<void>;
  selectConfiguration(value: number): Promise<void>;
  claimInterface(value: number): Promise<void>;
  transferOut(endpointNumber: number, data: Uint8Array): Promise<{ status: string }>;
}

interface UsbLike {
  requestDevice(options: { filters: Array<{ classCode?: number }> }): Promise<UsbDeviceLike>;
  getDevices(): Promise<UsbDeviceLike[]>;
}

type PrinterNavigator = Navigator & { serial?: SerialLike; usb?: UsbLike };

function browserNavigator(): PrinterNavigator | undefined {
  return typeof navigator === "undefined" ? undefined : (navigator as PrinterNavigator);
}

/** Which transports this browser can actually reach a printer on, in the order they are tried. */
export function availableTransports(): PrinterTransport[] {
  const api = browserNavigator();
  const transports: PrinterTransport[] = [];
  if (api?.serial) transports.push("WEBSERIAL");
  if (api?.usb) transports.push("WEBUSB");
  transports.push("BROWSER");
  return transports;
}

/** A device paired in this page, and the transport it answered on. */
export interface PairedPrinter {
  transport: PrinterTransport;
  send(document: PrintDocument): Promise<void>;
}

/**
 * Asks the person to choose a printer, which is the one moment a browser allows: a click on the settings screen.
 * The chosen device is remembered by the browser for this origin, so the next shift does not have to choose
 * again.
 */
export async function pairPrinter(): Promise<PairedPrinter> {
  const api = browserNavigator();
  if (api?.serial) {
    try {
      const port = await api.serial.requestPort();
      return serialPrinter(port);
    } catch (error) {
      throw pairingFailure(error);
    }
  }
  if (api?.usb) {
    try {
      // Class 7 is the USB printer class, which is what every counter printer in this class declares.
      const device = await api.usb.requestDevice({ filters: [{ classCode: 7 }] });
      return usbPrinter(device);
    } catch (error) {
      throw pairingFailure(error);
    }
  }
  throw new PrintTransportError("TRANSPORT_UNSUPPORTED");
}

/** The printer this origin was already allowed to use, or nothing when none was. */
export async function pairedPrinter(): Promise<PairedPrinter | undefined> {
  const api = browserNavigator();
  const ports = api?.serial ? await api.serial.getPorts().catch(() => []) : [];
  if (ports.length > 0) return serialPrinter(ports[0]);
  const devices = api?.usb ? await api.usb.getDevices().catch(() => []) : [];
  if (devices.length > 0) return usbPrinter(devices[0]);
  return undefined;
}

function pairingFailure(error: unknown): PrintTransportError {
  const name = error instanceof Error ? error.name : "";
  if (name === "NotFoundError") return new PrintTransportError("DEVICE_NOT_FOUND");
  if (name === "SecurityError" || name === "NotAllowedError") return new PrintTransportError("PERMISSION_DENIED");
  return new PrintTransportError("DEVICE_NOT_FOUND");
}

function serialPrinter(port: SerialPortLike): PairedPrinter {
  return {
    transport: "WEBSERIAL",
    async send(document) {
      const bytes = escposBytes(document);
      try {
        await port.open({ baudRate: 9_600 });
      } catch (error) {
        // An already-open port throws InvalidStateError, which is the happy path on the second document.
        if (!(error instanceof Error && error.name === "InvalidStateError")) {
          throw new PrintTransportError("DEVICE_NOT_FOUND");
        }
      }
      const writable = port.writable;
      if (!writable) throw new PrintTransportError("DEVICE_NOT_FOUND");
      const writer = writable.getWriter();
      try {
        await withTimeout(writer.write(bytes));
      } catch (error) {
        throw error instanceof PrintTransportError ? error : new PrintTransportError("WRITE_FAILED");
      } finally {
        writer.releaseLock();
      }
    },
  };
}

function usbPrinter(device: UsbDeviceLike): PairedPrinter {
  return {
    transport: "WEBUSB",
    async send(document) {
      const bytes = escposBytes(document);
      try {
        await device.open();
        if (!device.configuration) await device.selectConfiguration(1);
        const target = printerEndpoint(device);
        if (!target) throw new PrintTransportError("DEVICE_NOT_FOUND");
        await device.claimInterface(target.interfaceNumber);
        const result = await withTimeout(device.transferOut(target.endpointNumber, bytes));
        if (result.status !== "ok") throw new PrintTransportError("WRITE_FAILED");
      } catch (error) {
        throw error instanceof PrintTransportError ? error : new PrintTransportError("WRITE_FAILED");
      }
    },
  };
}

/** The bulk OUT endpoint of the device's printer interface, which is where the bytes go. */
function printerEndpoint(device: UsbDeviceLike): { interfaceNumber: number; endpointNumber: number } | undefined {
  const configuration = device.configuration ?? device.configurations[0];
  for (const candidate of configuration?.interfaces ?? []) {
    for (const alternate of candidate.alternates) {
      if (alternate.interfaceClass !== 7) continue;
      const endpoint = alternate.endpoints.find((item) => item.direction === "out" && item.type === "bulk");
      if (endpoint) return { interfaceNumber: candidate.interfaceNumber, endpointNumber: endpoint.endpointNumber };
    }
  }
  return undefined;
}

async function withTimeout<T>(work: Promise<T>): Promise<T> {
  let timer: number | undefined;
  try {
    return await Promise.race([
      work,
      new Promise<T>((_, reject) => {
        timer = window.setTimeout(() => reject(new PrintTransportError("WRITE_TIMEOUT")), WRITE_TIMEOUT_MS);
      }),
    ]);
  } finally {
    if (timer !== undefined) window.clearTimeout(timer);
  }
}

/** The error code a failed attempt is reported to the server under. */
export function errorCodeOf(error: unknown): PrintErrorCode {
  return error instanceof PrintTransportError ? error.code : "WRITE_FAILED";
}

const PAPER_KEY = "qd.printing.paper.v1";

/** The roll width this device prints on, which the settings screen sets and every receipt path reads. */
export function readPaper(fallback: PrinterPaper = "80MM"): PrinterPaper {
  try {
    const stored = window.localStorage.getItem(PAPER_KEY);
    return stored === "58MM" || stored === "80MM" ? stored : fallback;
  } catch {
    return fallback;
  }
}

export function writePaper(paper: PrinterPaper): void {
  try {
    window.localStorage.setItem(PAPER_KEY, paper);
  } catch {
    // A full or read-only store keeps the choice for this session only, which still prints.
  }
}
