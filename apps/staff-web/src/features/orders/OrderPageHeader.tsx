import { Bell, Radio } from "lucide-react";
import type { KitchenConnection } from "../kitchen/useKitchenEvents";
import { connectionPresentation } from "./order-view";

function formatLastUpdated(value?: Date): string | undefined {
  if (!value) return undefined;
  return new Intl.DateTimeFormat("en-PH", {
    timeZone: "Asia/Manila",
    hour: "numeric",
    minute: "2-digit",
  }).format(value);
}

export function OrderPageHeader({ connection, lastUpdated }: Readonly<{
  connection: KitchenConnection;
  lastUpdated?: Date;
}>) {
  const live = connectionPresentation(connection);
  const updated = connection === "connected" ? undefined : formatLastUpdated(lastUpdated);
  return (
    <header className="qo-header">
      <div className="qo-header__titles">
        <h1 id="orders-page-title" className="qd-title-accent">Your orders</h1>
        <p className="qo-header__subtitle">Every order, from first bite to last.</p>
        <p className="qo-header__meta">Order history · Manila time (UTC+8)</p>
      </div>
      <div className="qo-header__actions">
        <span className={`qo-live qo-live--${live.tone}`} role="status" aria-label="Live order updates">
          <span className="qo-live__dot" aria-hidden="true" />
          <Radio aria-hidden="true" />
          <span>{live.label}{updated ? ` · Last updated at ${updated}` : ""}</span>
        </span>
        <span className="qo-bell" role="img" aria-label="Order notifications">
          <Bell aria-hidden="true" />
        </span>
      </div>
    </header>
  );
}
