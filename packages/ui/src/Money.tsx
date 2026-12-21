import type { ComponentPropsWithRef } from "react";
import { cx } from "./cx";

const PHP = new Intl.NumberFormat("en-PH", { style: "currency", currency: "PHP", minimumFractionDigits: 2, maximumFractionDigits: 2 });

/**
 * Formats whole PHP centavos as en-PH pesos with two decimals, for example `43500` as `₱435.00`.
 * The amount is split with integer arithmetic and formatted as a decimal string, so no floating-point
 * rounding can change a centavo. Throws RangeError for anything but a non-negative safe integer.
 */
export function formatPhp(centavos: number): string {
  if (!Number.isSafeInteger(centavos) || centavos < 0) {
    throw new RangeError("Amounts must be non-negative whole centavos within the safe integer range.");
  }
  const cents = centavos % 100;
  const pesos = (centavos - cents) / 100;
  return PHP.format(`${pesos}.${String(cents).padStart(2, "0")}` as `${number}`);
}

export interface MoneyProps extends Omit<ComponentPropsWithRef<"data">, "children" | "value"> {
  /** Whole PHP centavos, as the API sends them. */
  centavos: number;
}

/** A price in PHP. The element's `value` holds the exact centavo amount for machines. */
export function Money({ centavos, className, ...rest }: MoneyProps) {
  return (
    <data {...rest} value={centavos} className={cx("qd-money", className)}>
      {formatPhp(centavos)}
    </data>
  );
}
