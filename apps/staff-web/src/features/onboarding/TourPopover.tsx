"use client";

import { type ReactNode, useEffect, useRef } from "react";
import { createPortal } from "react-dom";
import { isTargetVisible, resolvePopoverPosition, type TourPlacement } from "./popover-position";

/** Marks the element a step explains. The stylesheet gives it the pale yellow fill and the teal outline. */
export const TARGET_CLASS = "qa-tour-target";

export interface TourPopoverProps {
  /** The element this step explains, or `null` when it cannot be found; the popover then sits centred. */
  anchor: HTMLElement | null;
  placement?: TourPlacement;
  labelledBy: string;
  describedBy?: string;
  onClose: () => void;
  className?: string;
  children: ReactNode;
}

/**
 * A coach mark: a small popover beside the element it explains, with an arrow pointing at it. The target
 * keeps working (no modal, no backdrop), so the reader can follow the step while it is shown. Position is
 * written straight to the node rather than kept in state, so resizing, scrolling and collapsing the sidebar
 * do not re-render the step.
 */
export function TourPopover({ anchor, placement = "right", labelledBy, describedBy, onClose, className = "", children }: Readonly<TourPopoverProps>) {
  const popover = useRef<HTMLDivElement>(null);

  // Highlight the target and bring it into view. A horizontally scrolling nav strip on a phone and a long
  // page both need this before the popover is placed.
  useEffect(() => {
    if (!anchor) return;
    anchor.classList.add(TARGET_CLASS);
    anchor.scrollIntoView?.({ block: "nearest", inline: "nearest" });
    return () => anchor.classList.remove(TARGET_CLASS);
  }, [anchor]);

  useEffect(() => {
    function place() {
      const node = popover.current;
      if (!node) return;
      const rect = anchor?.getBoundingClientRect();
      if (!rect || !isTargetVisible(rect)) {
        // Missing, not yet rendered or hidden behind a collapsed sidebar: show the step centred instead of
        // pointing at nothing. The poll in `useTourTarget` re-places it as soon as the target appears.
        node.dataset.placement = "center";
        node.style.left = "";
        node.style.top = "";
        return;
      }
      const position = resolvePopoverPosition(
        { top: rect.top, left: rect.left, width: rect.width, height: rect.height },
        { width: node.offsetWidth, height: node.offsetHeight },
        { width: window.innerWidth, height: window.innerHeight },
        placement,
      );
      node.dataset.placement = position.placement;
      node.style.left = `${position.left}px`;
      node.style.top = `${position.top}px`;
      node.style.setProperty("--qa-pop-arrow", `${position.arrow}px`);
    }

    place();
    window.addEventListener("resize", place);
    window.addEventListener("scroll", place, true);
    // The sidebar toggle changes the shell's columns without firing a resize event, and each step's text
    // changes the popover's own height.
    const observer = typeof ResizeObserver === "undefined" ? null : new ResizeObserver(place);
    if (observer) {
      if (anchor) observer.observe(anchor);
      if (popover.current) observer.observe(popover.current);
      const shell = document.querySelector(".qs-shell");
      if (shell) observer.observe(shell);
    }
    return () => {
      window.removeEventListener("resize", place);
      window.removeEventListener("scroll", place, true);
      observer?.disconnect();
    };
  }, [anchor, placement]);

  // Esc closes the tour from anywhere, including while the reader is on the highlighted target.
  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") onClose();
    }
    document.addEventListener("keydown", onKeyDown);
    return () => document.removeEventListener("keydown", onKeyDown);
  }, [onClose]);

  // Focus is handed to the popover by its owner; this returns it where it was when the tour closes.
  useEffect(() => {
    const trigger = document.activeElement instanceof HTMLElement ? document.activeElement : undefined;
    return () => trigger?.focus();
  }, []);

  if (typeof document === "undefined") return null;

  return createPortal(
    <div
      ref={popover}
      className={`qa-pop ${className}`.trim()}
      role="dialog"
      aria-modal="false"
      aria-labelledby={labelledBy}
      aria-describedby={describedBy}
      data-placement="center"
    >
      <span className="qa-pop__arrow" aria-hidden="true" />
      {children}
    </div>,
    document.body,
  );
}
