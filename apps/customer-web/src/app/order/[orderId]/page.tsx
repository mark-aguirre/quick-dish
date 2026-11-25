import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { OrderStatus } from "../../../features/order/OrderStatus";
import { readCheckoutPolicy } from "../../../lib/checkout-policy";
import { orderIdSchema } from "../../../lib/customer-api";

export const dynamic = "force-dynamic";

// The order id is a capability-like URL segment: keep it out of search indexes and referrers.
export const metadata: Metadata = {
  title: "Your order",
  robots: { index: false, follow: false },
  referrer: "no-referrer",
};

interface OrderPageProps {
  params: Promise<{ orderId: string }>;
}

/** The order status page. It reads nothing from the URL except the order id. */
export default async function OrderPage({ params }: OrderPageProps) {
  const { orderId } = await params;
  if (!orderIdSchema.safeParse(orderId).success) notFound();
  return <OrderStatus orderId={orderId.toLowerCase()} variant="status" policy={readCheckoutPolicy(process.env)} />;
}