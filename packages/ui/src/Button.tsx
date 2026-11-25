"use client";

import type { ComponentPropsWithRef, MouseEvent } from "react";
import { cx } from "./cx";

export type ButtonVariant = "primary" | "secondary" | "danger";

export interface ButtonProps extends ComponentPropsWithRef<"button"> {
  variant?: ButtonVariant;
  /**
   * Shows a spinner and ignores activation while keeping keyboard focus, so a pending submit does not
   * drop the user's place. Use `disabled` when the action is not available at all.
   */
  loading?: boolean;
}

/** A native button with a 44x44 minimum target, a visible keyboard focus ring and a busy state. */
export function Button({ variant = "primary", loading = false, type = "button", className, onClick, children, "aria-busy": ariaBusy, "aria-disabled": ariaDisabled, ...rest }: ButtonProps) {
  function handleClick(event: MouseEvent<HTMLButtonElement>) {
    if (loading) {
      event.preventDefault();
      return;
    }
    onClick?.(event);
  }

  return (
    <button
      {...rest}
      type={type}
      className={cx("qd-button", `qd-button--${variant}`, "qd-focusable", className)}
      aria-busy={loading || ariaBusy}
      aria-disabled={loading || ariaDisabled}
      onClick={handleClick}
    >
      {loading ? <span className="qd-button__spinner" aria-hidden="true" /> : null}
      {children}
    </button>
  );
}
