import MiniSearch from "minisearch";
import type { SearchOptions } from "minisearch";
import type { HelpDocument, HelpHit } from "./help-content";

/**
 * Words people put in a question but that no article is about. Dropping them is what lets "How do I add a
 * product?" be answered by the same index that answers "add product", while every remaining term still has to
 * match. The same function runs over the documents and over the query, which `loadJSON` requires.
 */
const STOPWORDS: ReadonlySet<string> = new Set([
  "a", "an", "and", "are", "as", "at", "be", "by", "can", "do", "does", "for", "from", "how", "i", "in", "is",
  "it", "me", "my", "of", "on", "or", "our", "the", "then", "there", "this", "to", "use", "we", "what", "when",
  "where", "which", "with", "you", "your",
]);

export function processHelpTerm(term: string): string | null {
  const normalized = term.toLowerCase();
  return STOPWORDS.has(normalized) ? null : normalized;
}

/**
 * The index's shape. It has to be identical where the index is built and where it is loaded, so both sides
 * import this one object rather than repeating the fields.
 */
export const HELP_INDEX_OPTIONS = {
  fields: ["title", "keywords", "synonyms", "summary", "body"],
  storeFields: ["slug", "title", "summary", "category", "roleBadge"],
  processTerm: processHelpTerm,
} as const;

/**
 * What a match in each field is worth.
 *
 * Synonyms outweigh even the title because that is the job they do: they hold the words a person actually types
 * for a task the title words differently, so a hit there is a stronger statement of intent than one loose word
 * matching a heading. Without this, "create item" lands on "Create and publish a promotion" — the word "create"
 * in a three-word title scores higher than two exact synonym hits, because a long synonym list is normalised
 * down for its length. A step that happens to repeat a common word is worth the least.
 */
const BOOST: Readonly<Record<string, number>> = { title: 8, keywords: 6, synonyms: 10, summary: 2, body: 1 };

/**
 * How far a term may be from a word in the index. Short words get no tolerance, because at three letters nearly
 * everything is one edit from everything else; longer words get enough to absorb a real typo.
 */
function fuzziness(term: string): number {
  if (term.length <= 3) return 0;
  return term.length <= 5 ? 0.2 : 0.34;
}

const SEARCH_OPTIONS: SearchOptions = { boost: BOOST, prefix: true, fuzzy: fuzziness };

export function buildHelpIndex(documents: readonly HelpDocument[]): MiniSearch<HelpDocument> {
  const index = new MiniSearch<HelpDocument>({ ...HELP_INDEX_OPTIONS, fields: [...HELP_INDEX_OPTIONS.fields], storeFields: [...HELP_INDEX_OPTIONS.storeFields] });
  index.addAll([...documents]);
  return index;
}

export function loadHelpIndex(serialized: string): MiniSearch<HelpDocument> {
  return MiniSearch.loadJSON<HelpDocument>(serialized, { ...HELP_INDEX_OPTIONS, fields: [...HELP_INDEX_OPTIONS.fields], storeFields: [...HELP_INDEX_OPTIONS.storeFields] });
}

/**
 * The articles that answer this question, best first.
 *
 * Every term has to match first, which is what keeps "add product" off the refund article. Only when nothing
 * matches all of them does it fall back to matching any, so a question phrased in words we did not anticipate
 * still returns the nearest articles instead of an empty page.
 */
export function searchHelp(index: MiniSearch<HelpDocument>, query: string): HelpHit[] {
  if (query.trim() === "") return [];
  const strict = index.search(query, { ...SEARCH_OPTIONS, combineWith: "AND" });
  const results = strict.length > 0 ? strict : index.search(query, { ...SEARCH_OPTIONS, combineWith: "OR" });
  return results.map((result) => ({
    slug: String(result.slug),
    title: String(result.title),
    summary: String(result.summary),
    category: String(result.category),
    roleBadge: String(result.roleBadge),
  }));
}
