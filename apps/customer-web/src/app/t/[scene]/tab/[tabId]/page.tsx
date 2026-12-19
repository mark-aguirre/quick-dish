import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { TabScreen } from "../../../../../features/tab/TabScreen";
import { tabIdSchema } from "../../../../../features/tab/tab-schema";
import { fetchPublicMenu, sceneSchema } from "../../../../../lib/customer-api";

export const dynamic = "force-dynamic";

// The scene token is a credential-like URL segment: keep it out of search indexes and referrers.
export const metadata: Metadata = {
  title: "Your tab",
  robots: { index: false, follow: false },
  referrer: "no-referrer",
};

interface TabPageProps {
  params: Promise<{ scene: string; tabId: string }>;
}

export default async function TabPage({ params }: TabPageProps) {
  const { scene, tabId } = await params;
  if (!sceneSchema.safeParse(scene).success || !tabIdSchema.safeParse(tabId).success) notFound();
  // A share is claimed on this screen, so the notice the claimant acknowledges is read here. The tab itself
  // never depends on it: a menu this page could not read leaves the bill payable and sends the discount to the
  // counter instead of refusing it.
  const menu = await fetchPublicMenu(scene);
  return <TabScreen scene={scene} tabId={tabId.toLowerCase()} privacy={menu.kind === "menu" ? menu.menu.privacy : null} />;
}
