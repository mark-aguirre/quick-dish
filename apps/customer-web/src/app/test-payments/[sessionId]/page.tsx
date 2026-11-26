import { notFound } from "next/navigation";

interface PageProps {
  params: Promise<{ sessionId: string }>;
}

const SESSION = /^cs_fake_[A-Za-z0-9_]{8,100}$/;

export default async function TestPaymentPage({ params }: PageProps) {
  const { sessionId } = await params;
  const profiles = (process.env.QUICKDISH_PROFILE ?? "").toLowerCase().split(/[ ,]+/).filter(Boolean);
  if (!profiles.includes("local-e2e") || profiles.includes("prod") || profiles.includes("production") || !SESSION.test(sessionId)) {
    notFound();
  }
  return (
    <main style={{ maxWidth: 480, margin: "4rem auto", padding: "1.5rem", fontFamily: "sans-serif" }}>
      <h1>Test hosted payment</h1>
      <p>This page is available only in the local end-to-end environment.</p>
      <form action={`/api/test-payments/${encodeURIComponent(sessionId)}/complete`} method="post">
        <button type="submit" style={{ minHeight: 44, padding: "0.75rem 1.25rem" }}>Complete payment</button>
      </form>
    </main>
  );
}
