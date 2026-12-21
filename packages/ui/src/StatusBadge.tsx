import type { ComponentPropsWithRef, ReactNode } from "react";
import { cx } from "./cx";

export type StatusTone = "neutral" | "info" | "success" | "warning" | "danger";

export interface StatusBadgeProps extends Omit<ComponentPropsWithRef<"span">, "children"> {
  tone?: StatusTone;
  /** What the status describes, read before the text by assistive technology. Defaults to "Status". */
  label?: string;
  children: ReactNode;
}

const GLYPHS: Record<StatusTone, ReactNode> = {
  neutral: <circle cx="8" cy="8" r="3" fill="currentColor" />,
  info: <path d="M8 7v5M8 4.2v.1" stroke="currentColor" strokeWidth="2" strokeLinecap="round" />,
  success: <path d="m3.5 8.5 3 3 6-7" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" fill="none" />,
  warning: <path d="M8 2.5 14 13H2L8 2.5Z" fill="currentColor" />,
  danger: <path d="m4 4 8 8M12 4l-8 8" stroke="currentColor" strokeWidth="2" strokeLinecap="round" />,
};

/** A status pill that states its meaning in text and in a tone-specific shape, never by colour alone. */
export function StatusBadge({ tone = "neutral", label = "Status", className, children, ...rest }: StatusBadgeProps) {
  return (
    <span {...rest} className={cx("qd-status", `qd-status--${tone}`, className)}>
      <svg className="qd-status__icon" viewBox="0 0 16 16" aria-hidden="true" focusable="false">
        {GLYPHS[tone]}
      </svg>
      <span className="qd-sr-only">{label}:</span> <span>{children}</span>
    </span>
  );
}
