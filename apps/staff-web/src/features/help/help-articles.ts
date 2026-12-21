import { readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
import type { StaffRole } from "../../lib/staff-access";
import { toHelpDocument, visibleArticles } from "./help-content";
import type { HelpArticle } from "./help-content";
import { parseHelpArticle } from "./help-markdown";
import { buildHelpIndex } from "./help-search";

/** The articles live beside the app rather than in a database: they are reviewed and shipped with the UI they describe. */
const HELP_DIRECTORY = join(process.cwd(), "content", "help");

let articles: readonly HelpArticle[] | undefined;

/**
 * Every help article, read once per server process. The files cannot change without a deploy, so re-reading them
 * per request would buy nothing.
 */
export function helpArticles(): readonly HelpArticle[] {
  if (articles) return articles;
  const files = readdirSync(HELP_DIRECTORY).filter((name) => name.endsWith(".md")).sort();
  articles = files.map((name) => parseHelpArticle(name.slice(0, -3), readFileSync(join(HELP_DIRECTORY, name), "utf8")));
  return articles;
}

export function helpArticle(slug: string): HelpArticle | undefined {
  return helpArticles().find((article) => article.slug === slug);
}

const indexes = new Map<string, string>();

/**
 * The search index for these roles, serialized for the browser to load. It is built on the server and cached per
 * set of roles, so a cashier's index carries only a cashier's articles and no device spends time indexing.
 */
export function helpIndexJson(roles: readonly StaffRole[]): string {
  const key = [...roles].sort().join(",");
  const cached = indexes.get(key);
  if (cached) return cached;
  const documents = visibleArticles(helpArticles(), roles).map(toHelpDocument);
  const serialized = JSON.stringify(buildHelpIndex(documents));
  indexes.set(key, serialized);
  return serialized;
}
