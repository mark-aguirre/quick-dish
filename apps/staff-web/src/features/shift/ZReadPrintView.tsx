"use client";

import { useEffect, useRef, useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { RegisterReadView } from "./RegisterReadView";
import { zReadViewSchema } from "./shift-schema";
import type { ReadPaper, ZRead } from "./shift-view";

interface ZReadPrintViewProps {
  zReadId: string;
  paper: ReadPaper;
  /** Set by the day-close panel when it opens the document to print it straight away. */
  autoPrint: boolean;
}

type LoadState = "loading" | "ready" | "missing" | "error";

/**
 * One stored Z-read as a printable page. The document is read back by its id and rendered through the same
 * component an X-read uses, so what is printed a year later is what was taken on the night.
 */
export function ZReadPrintView({ zReadId, paper, autoPrint }: Readonly<ZReadPrintViewProps>) {
  const [zRead, setZRead] = useState<ZRead>();
  const [state, setState] = useState<LoadState>("loading");
  const [attempt, setAttempt] = useState(0);
  const printed = useRef(false);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void (async () => {
      try {
        const document = await adminRequest(`/api/z-reads/${zReadId}`, zReadViewSchema, { signal: controller.signal });
        if (controller.signal.aborted) return;
        setZRead(document);
        setState("ready");
      } catch (error) {
        if (controller.signal.aborted) return;
        const status = error instanceof AdminApiError ? error.status : 500;
        setState(status === 404 || status === 403 ? "missing" : "error");
      }
    })(), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [attempt, zReadId]);

  useEffect(() => {
    if (state !== "ready" || printed.current) return;
    printed.current = true;
    if (autoPrint) window.print();
  }, [autoPrint, state]);

  return (
    <main className="qrd-page">
      {state === "loading" ? <p className="qrd-state" role="status">Opening the Z-read…</p> : null}
      {state === "missing" ? (
        <div className="qrd-state" role="alert">
          <h1>This Z-read is not available</h1>
          <p>It belongs to another restaurant, or your account cannot read a business day close.</p>
        </div>
      ) : null}
      {state === "error" ? (
        <div className="qrd-state" role="alert">
          <h1>This Z-read could not be loaded</h1>
          <p>Check the connection, then try again.</p>
          <button type="button" className="qsh-button qsh-button--primary" onClick={() => { setState("loading"); setAttempt((count) => count + 1); }}>Try again</button>
        </div>
      ) : null}

      {state === "ready" && zRead ? (
        <>
          <div className="qrd-bar">
            <a className="qsh-button qd-focusable" href="/shift">Back to the shift screen</a>
            <button type="button" className="qsh-button qsh-button--primary qd-focusable" data-testid="z-read-print" onClick={() => window.print()}>Print</button>
          </div>
          <RegisterReadView document={zRead} paper={paper} />
        </>
      ) : null}
    </main>
  );
}
