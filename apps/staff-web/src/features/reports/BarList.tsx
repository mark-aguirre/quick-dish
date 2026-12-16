import { formatPhp } from "../shared/format";

export interface Bar {
  label: string;
  value: number;
  /** What the row says beside its label, when the amount is not the whole story. */
  caption?: string;
}

/**
 * A horizontal bar chart made of list rows and CSS widths.
 *
 * <p>No SVG and no chart dependency: a screen reader reads the label and the amount, which is the whole content,
 * and the bar itself is decoration. The widest bar is the largest value in the set, so a quiet day is still
 * readable beside a busy one.
 */
export function BarList({ title, bars, emptyMessage }: Readonly<{ title: string; bars: readonly Bar[]; emptyMessage: string }>) {
  const widest = bars.reduce((largest, bar) => Math.max(largest, bar.value), 0);
  if (bars.length === 0 || widest <= 0) {
    return (
      <div className="qr-bars">
        <h3>{title}</h3>
        <p className="qr-bars__empty">{emptyMessage}</p>
      </div>
    );
  }
  return (
    <div className="qr-bars">
      <h3>{title}</h3>
      <ul className="qr-bars__list">
        {bars.map((bar) => (
          <li key={bar.label}>
            <span className="qr-bars__label">{bar.label}</span>
            <span className="qr-bars__track" aria-hidden="true">
              <span className="qr-bars__fill" style={{ inlineSize: `${Math.max(2, Math.round((bar.value / widest) * 100))}%` }} />
            </span>
            <span className="qr-bars__value">{formatPhp(bar.value)}{bar.caption ? <small>{bar.caption}</small> : null}</span>
          </li>
        ))}
      </ul>
    </div>
  );
}
