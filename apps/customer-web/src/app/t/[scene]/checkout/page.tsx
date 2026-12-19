import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { CartProvider } from "../../../../features/cart/CartProvider";
import { CheckoutSummary } from "../../../../features/checkout/CheckoutSummary";
import { orderingNotice } from "../../../../features/menu/menu-model";
import { readCheckoutPolicy } from "../../../../lib/checkout-policy";
import { fetchPublicMenu } from "../../../../lib/customer-api";

export const dynamic = "force-dynamic";

// The scene token is a credential-like URL segment: keep it out of search indexes and referrers.
export const metadata: Metadata = {
  title: "Review and pay",
  robots: { index: false, follow: false },
  referrer: "no-referrer",
};

interface CheckoutPageProps {
  params: Promise<{ scene: string }>;
}

export default async function CheckoutPage({ params }: CheckoutPageProps) {
  const { scene } = await params;
  const result = await fetchPublicMenu(scene);
  if (result.kind === "not-found") notFound();
  if (result.kind === "ordering-unavailable") {
    return <main className="cm-status"><h1>Ordering is unavailable</h1><p>Ordering is unavailable for {result.tableLabel} · {result.chairLabel}. Please ask a staff member for assistance.</p></main>;
  }
  if (result.kind !== "menu") throw new Error("The order could not be loaded.");
  const { menu } = result;
  return (
    <CartProvider scene={scene} menuVersion={menu.menuVersion}>
      <CheckoutSummary scene={scene} menuVersion={menu.menuVersion} restaurantName={menu.restaurant.name} tableLabel={menu.table.label} chairLabel={menu.chair.label} orderingMode={menu.orderingMode} ordering={orderingNotice(menu)} privacy={menu.privacy} policy={readCheckoutPolicy(process.env)} />
    </CartProvider>
  );
}