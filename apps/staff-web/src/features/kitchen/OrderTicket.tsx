import { StaffStatusBadge } from "../../components/StaffStatusBadge";
import { formatManilaDateTime, formatPhp } from "../shared/format";
import type { KitchenOrder } from "./kitchen-schema";
const actions = { NEW: ["Accept order", "ACCEPTED"], ACCEPTED: ["Start preparing", "PREPARING"], PREPARING: ["Mark ready", "READY"], READY: ["Complete order", "COMPLETED"] } as const;
export function OrderTicket({ order, busy, onAdvance }: { order: KitchenOrder; busy: boolean; onAdvance: (order: KitchenOrder, target: string) => void }) {
  const [label, target] = actions[order.status];
  return <article className="qk-ticket" aria-labelledby={`order-${order.id}`}><header><div><h3 id={`order-${order.id}`}>Order {order.orderNumber}</h3><strong>{order.tableNumber}</strong></div><StaffStatusBadge status={order.status} label="Kitchen status" /></header><p className="qk-time">Released {order.releasedAt ? formatManilaDateTime(order.releasedAt) : "time unavailable"}</p><ul>{order.items.map((item, index) => <li key={`${item.name}-${index}`}><strong>{item.quantity} × {item.name}</strong>{item.modifiers.map((modifier, modifierIndex) => <span key={`${modifier.group}-${modifierIndex}`}>{modifier.group}: {modifier.name}</span>)}{item.note && <em>Note: {item.note}</em>}</li>)}</ul><p className="qk-total">Paid total <strong>{formatPhp(order.totalCentavos)}</strong></p><button type="button" className="qk-action" disabled={busy} data-order-action={order.id} onClick={() => onAdvance(order, target)} aria-label={`${label} ${order.orderNumber}`}>{busy ? "Updating…" : label}</button></article>;
}
