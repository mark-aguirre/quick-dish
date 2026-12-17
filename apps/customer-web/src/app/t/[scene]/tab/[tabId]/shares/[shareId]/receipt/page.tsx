import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { ShareReceipt } from "../../../../../../../../features/tab/ShareReceipt";
import { tabIdSchema } from "../../../../../../../../features/tab/tab-schema";
import { sceneSchema } from "../../../../../../../../lib/customer-api";

export const dynamic = "force-dynamic";

export const metadata: Metadata = {
  title: "Your receipt",
  robots: { index: false, follow: false },
  referrer: "no-referrer",
};

interface ShareReceiptPageProps {
  params: Promise<{ scene: string; tabId: string; shareId: string }>;
}

export default async function ShareReceiptPage({ params }: ShareReceiptPageProps) {
  const { scene, tabId, shareId } = await params;
  if (!sceneSchema.safeParse(scene).success || !tabIdSchema.safeParse(tabId).success || !tabIdSchema.safeParse(shareId).success) notFound();
  return <ShareReceipt scene={scene} tabId={tabId.toLowerCase()} shareId={shareId.toLowerCase()} />;
}
