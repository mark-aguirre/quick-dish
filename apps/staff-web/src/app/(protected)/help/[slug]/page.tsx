import { ArrowLeft, ArrowRight, Info, ListChecks } from "lucide-react";
import type { Metadata } from "next";
import Link from "next/link";
import { forbidden, notFound } from "next/navigation";
import { HelpText } from "../../../../features/help/HelpText";
import { helpArticle } from "../../../../features/help/help-articles";
import { canReadArticle, roleBadge, routeIdForHref } from "../../../../features/help/help-content";
import type { HelpArticle } from "../../../../features/help/help-content";
import { canAccessRoute, routeLabel } from "../../../../lib/staff-access";
import { requireStaffSession } from "../../../../lib/staff-guard";

export async function generateMetadata({ params }: Readonly<{ params: Promise<{ slug: string }> }>): Promise<Metadata> {
  const { slug } = await params;
  const article = helpArticle(slug);
  return { title: article ? article.title : "Help" };
}

export default async function HelpArticlePage({ params }: Readonly<{ params: Promise<{ slug: string }> }>) {
  const session = await requireStaffSession();
  const { slug } = await params;
  const article = helpArticle(slug);
  if (!article) notFound();
  // The article exists but is written for a job this person does not hold, which is a refusal rather than a 404.
  if (!canReadArticle(article, session.profile.roles)) forbidden();

  const { roles } = session.profile;
  // "Take me there" only appears when the person may actually open the area, so the button never lands on a 403.
  const routeId = routeIdForHref(article.route);
  const destination = routeId && canAccessRoute(roles, routeId) ? { href: article.route as string, label: routeLabel(routeId) } : undefined;
  const related = article.related
    .map((relatedSlug) => helpArticle(relatedSlug))
    .filter((candidate): candidate is HelpArticle => candidate !== undefined && canReadArticle(candidate, roles));

  return (
    <div className="qs-page qh-page">
      <article className="qh-article" aria-labelledby="help-article-heading">
        <nav aria-label="Breadcrumb">
          <Link className="qh-back qd-focusable" href="/help">
            <ArrowLeft aria-hidden="true" />
            All help articles
          </Link>
        </nav>

        <header className="qh-article__header">
          <p className="qh-article__meta">
            <span className="qh-badge">{roleBadge(article.roles)}</span>
            <span className="qh-article__category">{article.category}</span>
          </p>
          <h1 id="help-article-heading" className="qd-title-accent">{article.title}</h1>
          <p className="qh-article__summary">{article.summary}</p>
        </header>

        {destination ? (
          <p className="qh-article__go">
            <Link className="qh-go qd-focusable" href={destination.href}>
              Take me there
              <ArrowRight aria-hidden="true" />
            </Link>
            <span className="qh-go__hint">Opens {destination.label}.</span>
          </p>
        ) : null}

        {article.needs.length > 0 ? (
          <section className="qh-card" aria-labelledby="help-needs-title">
            <h2 className="qh-card__title" id="help-needs-title">
              <ListChecks aria-hidden="true" />
              What you&rsquo;ll need
            </h2>
            <ul className="qh-list">
              {article.needs.map((need) => <li key={need}><HelpText>{need}</HelpText></li>)}
            </ul>
          </section>
        ) : null}

        <section className="qh-card qh-card--steps" aria-labelledby="help-steps-title">
          <h2 className="qh-card__title" id="help-steps-title">Steps</h2>
          <ol className="qh-steps">
            {/* The step's text is one grid cell beside its number, so it needs a single element of its own. */}
            {article.steps.map((step) => <li key={step}><span className="qh-steps__text"><HelpText>{step}</HelpText></span></li>)}
          </ol>
        </section>

        {article.notes.length > 0 ? (
          <section className="qh-card" aria-labelledby="help-notes-title">
            <h2 className="qh-card__title" id="help-notes-title">
              <Info aria-hidden="true" />
              Good to know
            </h2>
            <ul className="qh-list">
              {article.notes.map((note) => <li key={note}><HelpText>{note}</HelpText></li>)}
            </ul>
          </section>
        ) : null}

        {related.length > 0 ? (
          <section className="qh-card" aria-labelledby="help-related-title">
            <h2 className="qh-card__title" id="help-related-title">Related articles</h2>
            <ul className="qh-related">
              {related.map((candidate) => (
                <li key={candidate.slug}>
                  <Link className="qh-related__link qd-focusable" href={`/help/${candidate.slug}`}>
                    <span>{candidate.title}</span>
                    <ArrowRight aria-hidden="true" />
                  </Link>
                </li>
              ))}
            </ul>
          </section>
        ) : null}
      </article>
    </div>
  );
}
