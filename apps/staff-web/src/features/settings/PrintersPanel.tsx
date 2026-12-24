"use client";

import { useCallback, useEffect, useState } from "react";
import { StatusBadge } from "@quickdish/ui";
import { testPageDocument } from "../printing/escpos";
import { availableTransports, pairPrinter, PrintTransportError, readPaper, writePaper } from "../printing/device-transport";
import type { PairedPrinter } from "../printing/device-transport";
import { listPrinters, savePrinter } from "../printing/print-api";
import { printFailureSentence } from "../printing/print-view";
import type { PrinterPaper, RegisterPrinter } from "../printing/print-view";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { useDemoControlProps } from "../shared/demo";
import { registerListSchema } from "../shift/shift-schema";
import type { Register } from "../shift/shift-view";

type LoadState = "loading" | "ready" | "error";
type Notice = { tone: "status" | "alert"; text: string };

const PAPERS: readonly PrinterPaper[] = ["58MM", "80MM"];

/** One sentence per refusal the printing routes answer with. */
function printerRefusal(code: string | undefined): string {
  const sentences: Record<string, string> = {
    "printer-slot-taken": "This register already has a printer for that work. Change that one instead.",
    "printer-station-invalid": "Only a kitchen printer takes one station's tickets.",
    "printer-label-invalid": "Give the printer a name of up to 60 characters.",
    "register-not-active": "That register is retired, so it takes no printers.",
  };
  return code ? sentences[code] ?? "The printer could not be saved. Try again." : "The printer could not be saved. Try again.";
}

/**
 * The printers each drawer prints on: pairing the device this terminal is wired to, choosing the roll it takes,
 * and proving it works with a test page.
 *
 * <p>Pairing is a browser permission, granted once per device per origin and only from a click, which is why it
 * lives on this screen rather than in a background task. Nothing the server stores names the device: it holds the
 * label typed here, the roll width and the transport, and the handle stays in this page. A register with no device
 * keeps printing through the browser's own dialog, which is what `Browser dialog` declares.
 */
export function PrintersPanel() {
  const demo = useDemoControlProps();
  const [registers, setRegisters] = useState<readonly Register[]>([]);
  const [registerId, setRegisterId] = useState<string>();
  const [printers, setPrinters] = useState<readonly RegisterPrinter[]>([]);
  const [state, setState] = useState<LoadState>("loading");
  const [attempt, setAttempt] = useState(0);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<Notice>();
  const [device, setDevice] = useState<PairedPrinter>();
  const [label, setLabel] = useState("");
  const [paper, setPaper] = useState<PrinterPaper>("80MM");

  const load = useCallback(async (signal: AbortSignal) => {
    try {
      const list = await adminRequest("/api/shifts/registers", registerListSchema, { signal });
      if (signal.aborted) return;
      const live = list.items.filter((register) => register.active);
      setRegisters(live);
      const chosen = registerId && live.some((register) => register.id === registerId)
        ? registerId
        : live[0]?.id;
      setRegisterId(chosen);
      const paired = chosen ? await listPrinters(chosen, signal) : [];
      if (signal.aborted) return;
      setPrinters(paired);
      // The roll to print on: what this register's receipt printer was paired on, or what this device last chose.
      setPaper(paired.find((printer) => printer.active && printer.role === "RECEIPT")?.paper ?? readPaper());
      setState("ready");
    } catch (error) {
      if (!(error instanceof Error && error.name === "AbortError")) setState("error");
    }
  }, [registerId]);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [attempt, load]);

  async function pair() {
    if (busy) return;
    setBusy(true);
    setNotice(undefined);
    try {
      const paired = await pairPrinter();
      setDevice(paired);
      setNotice({ tone: "status", text: "This browser may now print to that device. Give it a name and save it." });
    } catch (error) {
      const code = error instanceof PrintTransportError ? error.code : undefined;
      setNotice({ tone: "alert", text: printFailureSentence(code) });
    } finally {
      setBusy(false);
    }
  }

  async function save(body: { printerId?: string; deviceLabel: string; paper: PrinterPaper; active?: boolean }, success: string) {
    if (busy || !registerId) return;
    setBusy(true);
    setNotice(undefined);
    try {
      await savePrinter(registerId, {
        role: "RECEIPT",
        transport: device?.transport ?? "BROWSER",
        ...body,
      });
      writePaper(body.paper);
      setPaper(body.paper);
      setNotice({ tone: "status", text: success });
      setAttempt((count) => count + 1);
    } catch (error) {
      setNotice({ tone: "alert", text: printerRefusal(error instanceof AdminApiError ? error.code : undefined) });
    } finally {
      setBusy(false);
    }
  }

  async function printTestPage() {
    if (busy) return;
    setBusy(true);
    setNotice(undefined);
    try {
      if (!device) throw new PrintTransportError("DEVICE_NOT_FOUND");
      await device.send(testPageDocument(paper, label.trim() === "" ? "QuickDish" : label.trim()));
      setNotice({ tone: "status", text: "A test page was sent to the printer." });
    } catch (error) {
      const code = error instanceof PrintTransportError ? error.code : undefined;
      setNotice({ tone: "alert", text: printFailureSentence(code) });
    } finally {
      setBusy(false);
    }
  }

  const transports = availableTransports();

  return (
    <section className="qst-card" aria-labelledby="qst-printers-title">
      <div className="qst-card__head">
        <h2 id="qst-printers-title">Printers</h2>
        <button className="qst-button" type="button" disabled={busy} onClick={() => setAttempt((count) => count + 1)}>Refresh</button>
      </div>
      <p className="qst-hint">
        Each register prints its receipts on one printer. Pair the device this terminal is wired to, choose the
        roll it takes, and print a test page. A register with no device still prints through the browser&apos;s own
        print dialog.
      </p>
      <p className="qst-hint">
        This browser can reach a printer over {transports.filter((transport) => transport !== "BROWSER").join(" or ") || "no direct connection, so only the browser dialog is available"}.
      </p>

      {state === "loading" ? <p className="qst-hint" role="status">Loading the printers…</p> : null}
      {state === "error" ? (
        <p className="qst-error" role="alert">The printers could not load. Check the connection and refresh.</p>
      ) : null}
      {notice ? <p className={notice.tone === "alert" ? "qst-error" : "qst-hint"} role={notice.tone}>{notice.text}</p> : null}

      {state === "ready" && registers.length === 0 ? (
        <p className="qst-hint">Add a register first: a printer is paired to the drawer it prints for.</p>
      ) : null}

      {state === "ready" && registers.length > 0 ? (
        <>
          <div className="qst-field">
            <label htmlFor="qst-printer-register">Register</label>
            <select
              id="qst-printer-register"
              value={registerId ?? ""}
              disabled={busy}
              onChange={(event) => { setRegisterId(event.target.value); setAttempt((count) => count + 1); }}
            >
              {registers.map((register) => <option key={register.id} value={register.id}>{register.name}</option>)}
            </select>
          </div>

          <ul className="qst-list" data-testid="printers-list">
            {printers.map((printer) => (
              <li key={printer.id} className="qst-list__item">
                <span className="qst-list__text">
                  <span className="qst-list__title">{printer.deviceLabel}</span>
                  <small>
                    {printer.role === "RECEIPT" ? "Receipts" : `Kitchen tickets${printer.stationName ? ` · ${printer.stationName}` : ""}`}
                    {` · ${printer.paper} · ${printer.transport === "BROWSER" ? "Browser dialog" : printer.transport}`}
                  </small>
                </span>
                <StatusBadge tone={printer.active ? "success" : "warning"} label="Printer">
                  {printer.active ? "In use" : "Retired"}
                </StatusBadge>
                <span className="qst-list__actions">
                  {printer.active ? (
                    <button
                      className="qst-button"
                      type="button"
                      disabled={busy}
                      {...demo}
                      onClick={() => void save({ printerId: printer.id, deviceLabel: printer.deviceLabel, paper: printer.paper, active: false }, `${printer.deviceLabel} is retired.`)}
                    >
                      Retire
                    </button>
                  ) : (
                    <button
                      className="qst-button"
                      type="button"
                      disabled={busy}
                      {...demo}
                      onClick={() => void save({ printerId: printer.id, deviceLabel: printer.deviceLabel, paper: printer.paper, active: true }, `${printer.deviceLabel} is in use again.`)}
                    >
                      Put back in use
                    </button>
                  )}
                </span>
              </li>
            ))}
          </ul>

          <div className="qst-field">
            <label htmlFor="qst-printer-label">Pair a receipt printer</label>
            <input
              id="qst-printer-label"
              value={label}
              maxLength={60}
              disabled={busy}
              placeholder="Counter 1 - Epson"
              aria-describedby="qst-printer-label-hint"
              onChange={(event) => setLabel(event.target.value)}
            />
            <p className="qst-hint" id="qst-printer-label-hint">
              The name a person reads on this screen. QuickDish never stores a serial number or a device path.
            </p>
            <div className="qst-field">
              <label htmlFor="qst-printer-paper">Paper width</label>
              <select id="qst-printer-paper" value={paper} disabled={busy} onChange={(event) => setPaper(event.target.value as PrinterPaper)}>
                {PAPERS.map((width) => <option key={width} value={width}>{width === "58MM" ? "58 mm" : "80 mm"}</option>)}
              </select>
            </div>
            <div className="qst-dialog__actions">
              <button className="qst-button" type="button" disabled={busy} onClick={() => void pair()}>
                {device ? `Paired over ${device.transport}` : "Choose a device"}
              </button>
              <button className="qst-button" type="button" disabled={busy || !device} onClick={() => void printTestPage()}>Print a test page</button>
              <button
                className="qst-button qst-button--primary"
                type="button"
                disabled={busy || label.trim() === ""}
                {...demo}
                onClick={() => { const next = label.trim(); setLabel(""); void save({ deviceLabel: next, paper }, `${next} prints this register's receipts.`); }}
              >
                Save printer
              </button>
            </div>
          </div>
        </>
      ) : null}
    </section>
  );
}
