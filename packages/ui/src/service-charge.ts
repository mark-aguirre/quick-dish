const MAX_RATE_BASIS_POINTS = 2000;

/**
 * A service charge rate in basis points as a percentage string, for example `1000` as `10%` and `1250` as
 * `12.5%`. The split is integer arithmetic, so no floating-point rounding can change a hundredth of a percent,
 * and a whole percentage prints without a decimal part because that is how a restaurant writes it.
 *
 * @throws RangeError for anything but an integer between 0 and 2000
 */
export function formatServiceChargeRate(basisPoints: number): string {
  if (!Number.isInteger(basisPoints) || basisPoints < 0 || basisPoints > MAX_RATE_BASIS_POINTS) {
    throw new RangeError("A service charge rate is a whole number of basis points between 0 and 2000.");
  }
  const hundredths = basisPoints % 100;
  const percent = (basisPoints - hundredths) / 100;
  if (hundredths === 0) {
    return `${percent}%`;
  }
  return `${percent}.${String(hundredths).padStart(2, "0").replace(/0$/, "")}%`;
}

/**
 * The label a service charge line carries, which names the rate so a diner can check the amount against it:
 * `Service charge (10%)`. Sentence case, because it is a label and not a title.
 */
export function serviceChargeLabel(basisPoints: number): string {
  return `Service charge (${formatServiceChargeRate(basisPoints)})`;
}
