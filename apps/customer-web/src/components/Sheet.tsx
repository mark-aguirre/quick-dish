"use client";

import { useEffect, useId, useRef } from "react";
import type { ReactNode } from "react";
import { Button } from "@quickdish/ui";
import { CloseIcon } from "./icons";

interface SheetProps {
  id?: string;
  title: string;
  /** Called when the diner closes the sheet with Escape, the close button or a tap outside it. */
  onClose(): void;
  children: ReactNode;
  footer?: ReactNode;
}

/**
 * A bottom sheet on the native modal `<dialog>`: the browser traps focus, makes the page behind inert and
 * closes on Escape. Mount it to open it; it returns focus to the control that opened it when it goes away.
 */
export function Sheet({ id, title, onClose, children, footer }: SheetProps) {
  const dialogRef = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  const openerRef = useRef<HTMLElement | null>(null);

  useEffect(() => {
    const dialog = dialogRef.current;
    // Remembered once: React may run this effect twice in development, and the second run must not take the dialog itself as the opener.
    openerRef.current ??= document.activeElement instanceof HTMLElement ? document.activeElement : null;
    if (dialog && !dialog.open) dialog.showModal();
    return () => {
      // The dialog is removed with the sheet, so it is not closed here: closing would fire `close` and shut a sheet that React is only re-mounting.
      queueMicrotask(() => {
        if (dialog?.isConnected) return;
        const opener = openerRef.current;
        if (opener?.isConnected) opener.focus();
      });
    };
  }, []);

  return (
    <dialog
      ref={dialogRef}
      id={id}
      className="cm-sheet"
      aria-labelledby={titleId}
      onClose={onClose}
      onClick={(event) => {
        if (event.target === event.currentTarget) onClose();
      }}
    >
      <div className="cm-sheet__panel">
        <header className="cm-sheet__header">
          <h2 id={titleId} className="cm-sheet__title">
            {title}
          </h2>
          <Button variant="secondary" className="cm-sheet__close" aria-label={`Close ${title}`} onClick={onClose}>
            <CloseIcon width={20} height={20} />
          </Button>
        </header>
        <div className="cm-sheet__body">{children}</div>
        {footer ? <footer className="cm-sheet__footer">{footer}</footer> : null}
      </div>
    </dialog>
  );
}
