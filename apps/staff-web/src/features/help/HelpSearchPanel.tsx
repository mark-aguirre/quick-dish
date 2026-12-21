"use client";

import { Search, X } from "lucide-react";
import Link from "next/link";
import { useId, useMemo, useRef, useState } from "react";
import type { HelpHit } from "./help-content";
import { loadHelpIndex, searchHelp } from "./help-search";

interface HelpSearchPanelProps {
  /** The MiniSearch index for this person's roles, built on the server. */
  indexJson: string;
  /** What to offer when nothing is typed or nothing matches. */
  popular: readonly HelpHit[];
  /** Questions worth starting from, chosen for the roles this person holds. */
  suggestions: readonly string[];
}

function ResultCard({ hit }: Readonly<{ hit: HelpHit }>) {
  return (
    <li className="qh-result">
      <Link className="qh-result__link qd-focusable" href={`/help/${hit.slug}`}>
        <span className="qh-result__title">{hit.title}</span>
        <span className="qh-result__summary">{hit.summary}</span>
        <span className="qh-result__meta">
          <span className="qh-badge">{hit.roleBadge}</span>
          <span className="qh-result__category">{hit.category}</span>
        </span>
      </Link>
    </li>
  );
}

/**
 * The search box and its results. The index arrives built, so a keystroke only searches: there is nothing to
 * load and no request to wait for, which is why results appear as the person types.
 */
export function HelpSearchPanel({ indexJson, popular, suggestions }: Readonly<HelpSearchPanelProps>) {
  const index = useMemo(() => loadHelpIndex(indexJson), [indexJson]);
  const [query, setQuery] = useState("");
  const field = useRef<HTMLInputElement>(null);
  const fieldId = useId();
  const asked = query.trim() !== "";
  const results = useMemo(() => searchHelp(index, query), [index, query]);

  function ask(question: string) {
    setQuery(question);
    field.current?.focus();
  }

  return (
    <div className="qh-search">
      <div className="qh-field">
        <label className="qh-field__label" htmlFor={fieldId}>
          What do you need to do?
        </label>
        <div className="qh-field__box">
          <Search className="qh-field__icon" aria-hidden="true" />
          <input
            id={fieldId}
            ref={field}
            className="qh-field__input"
            type="search"
            autoComplete="off"
            enterKeyHint="search"
            placeholder="How do I add a product?"
            aria-describedby={`${fieldId}-hint`}
            value={query}
            onChange={(event) => setQuery(event.target.value)}
          />
          {asked ? (
            <button
              className="qh-field__clear qd-focusable"
              type="button"
              aria-label="Clear the search"
              onClick={() => {
                setQuery("");
                field.current?.focus();
              }}
            >
              <X aria-hidden="true" />
            </button>
          ) : null}
        </div>
        <p className="qh-field__hint" id={`${fieldId}-hint`}>
          Type a few words. Results appear as you type, and near-enough spelling still finds the article.
        </p>
      </div>

      <p className="qd-sr-only" role="status">
        {asked ? `${results.length} ${results.length === 1 ? "article" : "articles"} for ${query.trim()}` : ""}
      </p>

      {suggestions.length > 0 && !asked ? (
        <section className="qh-suggestions" aria-labelledby="qh-suggestions-title">
          <h2 className="qh-section-title" id="qh-suggestions-title">Suggested searches</h2>
          <ul className="qh-chips">
            {suggestions.map((question) => (
              <li key={question}>
                <button className="qh-chip qd-focusable" type="button" onClick={() => ask(question)}>
                  {question}
                </button>
              </li>
            ))}
          </ul>
        </section>
      ) : null}

      {asked && results.length > 0 ? (
        <section className="qh-results" aria-labelledby="qh-results-title">
          <h2 className="qh-section-title" id="qh-results-title">
            {results.length === 1 ? "1 article" : `${results.length} articles`}
          </h2>
          <ul className="qh-result-list">
            {results.map((hit) => <ResultCard key={hit.slug} hit={hit} />)}
          </ul>
        </section>
      ) : null}

      {asked && results.length === 0 ? (
        <section className="qh-empty" aria-labelledby="qh-empty-title">
          <h2 className="qh-section-title" id="qh-empty-title">No match, try these</h2>
          <p className="qh-empty__copy">
            Nothing here answers &ldquo;{query.trim()}&rdquo;. These are the articles staff open most.
          </p>
          <ul className="qh-result-list">
            {popular.map((hit) => <ResultCard key={hit.slug} hit={hit} />)}
          </ul>
        </section>
      ) : null}

      {!asked ? (
        <section className="qh-popular" aria-labelledby="qh-popular-title">
          <h2 className="qh-section-title" id="qh-popular-title">Popular articles</h2>
          <ul className="qh-result-list">
            {popular.map((hit) => <ResultCard key={hit.slug} hit={hit} />)}
          </ul>
        </section>
      ) : null}
    </div>
  );
}
