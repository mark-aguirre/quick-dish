import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { Receipt } from "../../../../features/receipt/Receipt";
import { orderIdSchema } from "../../../../lib/customer-api";

export const dynamic = "force-dynamic";

// The order id is a capability-like URL segment: keep it out of search indexes and referrers.
export const metadata: Metadata = {
  title: "Your receipt",
  robots: { index: false, follow: false },
  referrer: "no-referrer",
};

interface ReceiptPageProps {
  params: Promise<{ orderId: string }>;
}

/** The receipt of one order. It reads nothing from the URL except the order id. */
export default async function ReceiptPage({ params }: ReceiptPageProps) {
  const { orderId } = await params;
  if (!orderIdSchema.safeParse(orderId).success) notFound();
  return <Receipt orderId={orderId.toLowerCase()} />;
}
