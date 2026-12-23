import { useId } from "react";
import type { ComponentPropsWithRef, ReactNode } from "react";
import { cx } from "./cx";

export interface FieldProps extends ComponentPropsWithRef<"input"> {
  label: ReactNode;
  /** Help shown under the input and read as part of its description. */
  hint?: ReactNode;
  /** Validation message. Marks the input invalid and is announced when it appears. */
  error?: ReactNode;
}

/**
 * A labelled text input whose hint and error are programmatically tied to the control.
 *
 * Layout contract: the label, input, hint and error stay direct children of `.qd-field`. Callers place
 * adornments (such as the staff sign-in password reveal) by making `.qd-field` take part in their own grid,
 * so wrapping the input in another element would break their positioning.
 */
export function Field({ label, hint, error, id, className, required, "aria-describedby": describedBy, "aria-invalid": ariaInvalid, ...rest }: FieldProps) {
  const generatedId = useId();
  const inputId = id ?? generatedId;
  const hintId = hint ? `${inputId}-hint` : undefined;
  const errorId = error ? `${inputId}-error` : undefined;
  const description = [describedBy, hintId, errorId].filter(Boolean).join(" ") || undefined;

  return (
    <div className="qd-field">
      <label className="qd-field__label" htmlFor={inputId}>
        {label}
        {required ? <span aria-hidden="true"> *</span> : null}
      </label>
      <input
        {...rest}
        id={inputId}
        required={required}
        className={cx("qd-field__input", "qd-focusable", className)}
        aria-invalid={error ? true : ariaInvalid}
        aria-describedby={description}
      />
      {hint ? (
        <p className="qd-field__hint" id={hintId}>
          {hint}
        </p>
      ) : null}
      {error ? (
        <p className="qd-field__error" id={errorId} role="alert">
          <span className="qd-sr-only">Error:</span> {error}
        </p>
      ) : null}
    </div>
  );
}
