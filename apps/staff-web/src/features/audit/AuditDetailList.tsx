import { formatPhp } from "../shared/format";
import { detailLabel } from "./audit-view";

/**
 * What one act recorded, key by key. `details` is free-form by contract and carries a different small set of
 * facts per event, so nothing here interprets it: a key that ends in `Centavos` is money and everything else is
 * shown as the server wrote it.
 */
function formatValue(key: string, value: unknown): string {
  if (value === null || value === undefined) return "—";
  if (Array.isArray(value)) return value.length === 0 ? "—" : value.map((item) => formatValue(key, item)).join(", ");
  if (typeof value === "number") return key.endsWith("Centavos") ? formatPhp(value) : String(value);
  if (typeof value === "boolean") return value ? "Yes" : "No";
  if (typeof value === "object") return JSON.stringify(value);
  return String(value);
}

export function AuditDetailList({ details }: Readonly<{ details: Readonly<Record<string, unknown>> }>) {
  const entries = Object.entries(details);
  if (entries.length === 0) return <p className="qau-details__none">—</p>;
  return (
    <dl className="qau-details">
      {entries.map(([key, value]) => (
        <div key={key} className="qau-details__pair">
          <dt>{detailLabel(key)}</dt>
          <dd>{formatValue(key, value)}</dd>
        </div>
      ))}
    </dl>
  );
}
