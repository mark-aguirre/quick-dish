import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { OrderStatus } from "../../../../features/order/OrderStatus";
import { readCheckoutPolicy } from "../../../../lib/checkout-policy";
import { orderIdSchema } from "../../../../lib/customer-api";

export const dynamic = "force-dynamic";

// The order id is a capability-like URL segment: keep it out of search indexes and referrers.
export const metadata: Metadata = {
  title: "Payment status",
  robots: { index: false, follow: false },
  referrer: "no-referrer",
};

interface OrderPageProps {
  params: Promise<{ orderId: string }>;
}

/** Where the hosted checkout sends the diner back. Query parameters are never read: only the status API decides what the page says. */
export default async function OrderPage({ params }: OrderPageProps) {
  const { orderId } = await params;
  if (!orderIdSchema.safeParse(orderId).success) notFound();
  return <OrderStatus orderId={orderId.toLowerCase()} variant="return" policy={readCheckoutPolicy(process.env)} />;
}