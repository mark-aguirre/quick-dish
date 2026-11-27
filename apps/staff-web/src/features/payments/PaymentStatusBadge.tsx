import type { components } from "@quickdish/api-client";
import { CircleCheck, CircleX, Clock3 } from "lucide-react";
import { paymentOutcome, paymentStatusLabel } from "./payment-view";

type Status = components["schemas"]["StaffPayment"]["status"];

export function PaymentStatusBadge({ status }: Readonly<{ status: Status }>) {
  const outcome = paymentOutcome(status);
  const Icon = outcome === "successful" ? CircleCheck : outcome === "pending" ? Clock3 : CircleX;
  return (
    <span className={`qp-status qp-status--${outcome}`}>
      <Icon aria-hidden="true" />
      {paymentStatusLabel(status)}
    </span>
  );
}
