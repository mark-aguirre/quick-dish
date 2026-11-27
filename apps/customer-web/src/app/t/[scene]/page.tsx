import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { CartProvider } from "../../../features/cart/CartProvider";
import { MenuScreen } from "../../../features/menu/MenuScreen";
import { fetchPublicMenu } from "../../../lib/customer-api";

export const dynamic = "force-dynamic";

// The scene token is a credential-like URL segment: keep it out of search indexes and referrers.
export const metadata: Metadata = {
  title: "Menu",
  robots: { index: false, follow: false },
  referrer: "no-referrer",
};

interface TablePageProps {
  params: Promise<{ scene: string }>;
}

export default async function TablePage({ params }: TablePageProps) {
  const { scene } = await params;
  const result = await fetchPublicMenu(scene);
  if (result.kind === "not-found") notFound();
  if (result.kind === "ordering-unavailable") {
    return (
      <main className="cm-status cm-status--ordering-unavailable">
        <p className="cm-status__context">{result.tableLabel} · {result.chairLabel}</p>
        <h1>Ordering is unavailable</h1>
        <p>Ordering is unavailable for {result.tableLabel} · {result.chairLabel}. Please ask a staff member for assistance.</p>
      </main>
    );
  }
  if (result.kind !== "menu") throw new Error("The menu could not be loaded.");
  const { menu, etag } = result;
  return (
    <CartProvider scene={scene} menuVersion={menu.menuVersion}>
      <MenuScreen scene={scene} menu={menu} etag={etag} />
    </CartProvider>
  );
}
