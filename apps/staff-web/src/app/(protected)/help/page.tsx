import type { Metadata } from "next";
import { HelpSearchPanel } from "../../../features/help/HelpSearchPanel";
import { helpArticles, helpIndexJson } from "../../../features/help/help-articles";
import { popularArticles, suggestedQuestions, toHelpHit, visibleArticles } from "../../../features/help/help-content";
import { requireStaffSession } from "../../../lib/staff-guard";

export const metadata: Metadata = { title: "Help" };

/**
 * The Help Center. Every signed-in person reaches it, but only the articles their roles are written for are in
 * the index they search, so a cashier is never shown the steps for a screen they cannot open.
 */
export default async function HelpPage() {
  const session = await requireStaffSession();
  const { roles } = session.profile;
  const readable = visibleArticles(helpArticles(), roles);

  return (
    <div className="qs-page qh-page">
      <section className="qh-workspace" aria-labelledby="help-heading">
        <header className="qh-header">
          <div>
            <h1 id="help-heading" className="qd-title-accent">How do I&hellip;?</h1>
            <p>Ask in your own words. Every answer is a short list of steps for this console.</p>
          </div>
        </header>
        <HelpSearchPanel
          indexJson={helpIndexJson(roles)}
          popular={popularArticles(readable).map(toHelpHit)}
          suggestions={suggestedQuestions(readable)}
        />
      </section>
    </div>
  );
}
