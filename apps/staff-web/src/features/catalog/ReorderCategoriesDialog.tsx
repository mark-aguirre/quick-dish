"use client";

import { Check, ChevronDown, ChevronUp, GripVertical, X } from "lucide-react";
import { type DragEvent, useEffect, useRef, useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { moveAnnouncement, moveInOrder, ReorderPartialError, type CategoryView } from "./category-view";

interface ReorderCategoriesDialogProps {
  /** The live order. It stays untouched until the drafted order is saved. */
  categories: readonly CategoryView[];
  onSave: (ordered: readonly CategoryView[]) => Promise<void>;
  onClose: () => void;
}

/**
 * Reorder mode. The drafted order lives here until it is saved, so Cancel always leaves the menu as
 * it was. Dragging is the quick way; the move buttons are the reliable one, and both do the same thing.
 */
export function ReorderCategoriesDialog({ categories, onSave, onClose }: ReorderCategoriesDialogProps) {
  const [draft, setDraft] = useState<readonly CategoryView[]>(categories);
  const [announcement, setAnnouncement] = useState("");
  const [dragging, setDragging] = useState<string>();
  const [state, setState] = useState<"idle" | "saving" | "error">("idle");
  // True when some categories were already saved before the failure, so the menu order did change.
  const [partial, setPartial] = useState(false);
  const list = useRef<HTMLOListElement>(null);
  const refocus = useRef<{ id: string; direction: "up" | "down" }>(undefined);
  const titleId = "qc-reorder-title";

  // A moved row keeps the keyboard on it; if its button just became disabled, the other one takes over.
  useEffect(() => {
    const target = refocus.current;
    if (!target) return;
    refocus.current = undefined;
    const row = list.current?.querySelector<HTMLElement>(`[data-row="${target.id}"]`);
    const button = row?.querySelector<HTMLButtonElement>(`[data-move="${target.direction}"]:not([disabled])`)
      ?? row?.querySelector<HTMLButtonElement>("[data-move]:not([disabled])");
    button?.focus();
  }, [draft]);

  function moveTo(id: string, to: number, direction?: "up" | "down") {
    const from = draft.findIndex((view) => view.id === id);
    if (from < 0 || to < 0 || to >= draft.length || to === from) return;
    const moved = draft[from];
    setDraft(moveInOrder(draft, from, to));
    setAnnouncement(moveAnnouncement(moved.name, to + 1, draft.length));
    if (direction) refocus.current = { id, direction };
  }

  function onDragOver(event: DragEvent<HTMLLIElement>, overId: string) {
    event.preventDefault();
    if (!dragging || dragging === overId) return;
    moveTo(dragging, draft.findIndex((view) => view.id === overId));
  }

  async function save() {
    if (state === "saving") return;
    setState("saving");
    try {
      await onSave(draft);
    } catch (error) {
      setPartial(error instanceof ReorderPartialError);
      setState("error");
    }
  }

  return (
    <AccessibleDialog className="qc-dialog qc-dialog--reorder" labelledBy={titleId} onClose={onClose}>
      <div className="qc-dialog__heading">
        <div>
          <h2 id={titleId}>Change menu order</h2>
          <p>Drag a category, or use the move buttons. Nothing changes for guests until you save.</p>
        </div>
        <button className="qc-dialog__close qd-focusable" type="button" aria-label="Close" onClick={onClose}>
          <X aria-hidden="true" />
        </button>
      </div>

      <p className="qa-sr-only" role="status">{announcement}</p>

      <ol className="qc-reorder" ref={list} aria-label="Menu order">
        {draft.map((view, index) => (
          <li
            className="qc-reorder__row"
            key={view.id}
            data-row={view.id}
            data-dragging={dragging === view.id ? "true" : undefined}
            draggable
            onDragStart={(event) => {
              setDragging(view.id);
              event.dataTransfer.effectAllowed = "move";
            }}
            onDragOver={(event) => onDragOver(event, view.id)}
            onDragEnd={() => setDragging(undefined)}
            onDrop={(event) => {
              event.preventDefault();
              setDragging(undefined);
            }}
          >
            <span className="qc-reorder__grip" aria-hidden="true"><GripVertical /></span>
            <span className="qc-reorder__position">{index + 1}</span>
            <span className="qc-reorder__name">{view.name}</span>
            <span className="qc-reorder__moves">
              <button
                className="qc-reorder__move qd-focusable"
                type="button"
                data-move="up"
                aria-label={`Move ${view.name} up`}
                disabled={index === 0 || state === "saving"}
                onClick={() => moveTo(view.id, index - 1, "up")}
              >
                <ChevronUp aria-hidden="true" />
              </button>
              <button
                className="qc-reorder__move qd-focusable"
                type="button"
                data-move="down"
                aria-label={`Move ${view.name} down`}
                disabled={index === draft.length - 1 || state === "saving"}
                onClick={() => moveTo(view.id, index + 1, "down")}
              >
                <ChevronDown aria-hidden="true" />
              </button>
            </span>
          </li>
        ))}
      </ol>

      {state === "error" && (
        <p className="qc-notice qc-notice--alert" role="alert">
          {partial
            ? "We saved only part of the new order before this failed, so your menu now shows a mix of the old and new order. Close this, check the order, and reorder again if you need to."
            : "We couldn't save the new order. The menu still shows the old one, so try again."}
        </p>
      )}

      <div className="qc-dialog__actions">
        <button className="qc-button qc-button--mint qd-focusable" type="button" onClick={onClose}>
          <X aria-hidden="true" />
          Cancel
        </button>
        <button
          className="qc-button qc-button--primary qd-focusable"
          type="button"
          disabled={state === "saving"}
          aria-busy={state === "saving" || undefined}
          onClick={() => void save()}
        >
          <Check aria-hidden="true" />
          {state === "saving" ? "Saving…" : "Save order"}
        </button>
      </div>
    </AccessibleDialog>
  );
}
