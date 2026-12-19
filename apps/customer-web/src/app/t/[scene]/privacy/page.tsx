import type { Metadata } from "next";
import Link from "next/link";
import { notFound } from "next/navigation";
import { fetchPublicMenu } from "../../../../lib/customer-api";

export const dynamic = "force-dynamic";

// The scene token is a credential-like URL segment: keep it out of search indexes and referrers, exactly as the
// menu and checkout pages do.
export const metadata: Metadata = {
  title: "Privacy notice",
  robots: { index: false, follow: false },
  referrer: "no-referrer",
};

interface PrivacyPageProps {
  params: Promise<{ scene: string }>;
}

/** When the restaurant published this notice, in Philippine time. */
function publishedLabel(publishedAt: string): string {
  const value = new Date(publishedAt);
  if (Number.isNaN(value.getTime())) return publishedAt;
  return new Intl.DateTimeFormat("en-PH", { timeZone: "Asia/Manila", day: "numeric", month: "long", year: "numeric" }).format(value);
}

/**
 * The restaurant's privacy notice, as the diner reads it before giving a name and an ID number. The text is the
 * one the API renders into the menu payload, so the version shown here is the version a consent record names.
 */
export default async function PrivacyPage({ params }: PrivacyPageProps) {
  const { scene } = await params;
  const result = await fetchPublicMenu(scene);
  if (result.kind === "not-found") notFound();
  if (result.kind === "ordering-unavailable") {
    return <main className="cm-status"><h1>Privacy notice</h1><p>This notice is shown with the menu for {result.tableLabel} · {result.chairLabel}, which is unavailable right now. Please ask a staff member for a copy.</p></main>;
  }
  if (result.kind !== "menu") throw new Error("The privacy notice could not be loaded.");
  const notice = result.menu.privacy;
  return (
    <main className="cm-policy">
      <header className="cm-policy__header">
        <Link className="cm-link qd-focusable" href={`/t/${scene}/checkout`} prefetch={false}>Back to your order</Link>
        <h1>Privacy notice</h1>
        <p className="cm-policy__controller">{notice.controllerName} decides what is collected here and why. QuickDish runs the system on their behalf.</p>
        <p className="cm-policy__meta">
          Version {notice.noticeVersion}
          {notice.publishedAt ? ` · published ${publishedLabel(notice.publishedAt)}` : " · not yet published by this restaurant"}
        </p>
      </header>
      {notice.sections.map((section) => (
        <section className="cm-policy__section" key={section.heading}>
          <h2>{section.heading}</h2>
          {section.paragraphs.map((paragraph) => <p key={paragraph}>{paragraph}</p>)}
        </section>
      ))}
      <section className="cm-policy__section">
        <h2>Who to contact</h2>
        {notice.dpo ? (
          <>
            <p>{notice.dpo.name}, Data Protection Officer</p>
            <p>{notice.dpo.email}{notice.dpo.phone ? ` · ${notice.dpo.phone}` : ""}</p>
          </>
        ) : (
          <p>This restaurant has not published a Data Protection Officer contact yet. Ask our staff, and they will pass your request on.</p>
        )}
      </section>
    </main>
  );
}
