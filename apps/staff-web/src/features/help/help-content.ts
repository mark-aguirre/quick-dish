import { STAFF_ROLE_LABELS, STAFF_ROUTES } from "../../lib/staff-access";
import type { StaffRole, StaffRouteId } from "../../lib/staff-access";

/**
 * One help article, as parsed from its Markdown file in `content/help`. The frontmatter carries everything the
 * search index and the role filter need; the body is already split into the three sections an article page
 * renders, so no Markdown is interpreted at request time.
 */
export interface HelpArticle {
  /** The file name without its extension, which is also the `/help/[slug]` segment. */
  slug: string;
  title: string;
  summary: string;
  category: string;
  /** The roles this article is written for. A person sees it when they hold any of them. */
  roles: readonly StaffRole[];
  /** Extra words a person might type that are not in the title or the body. */
  keywords: readonly string[];
  /** The other words for the same job: "create item" has to find "Add a product". */
  synonyms: readonly string[];
  /** Slugs of articles worth reading next. */
  related: readonly string[];
  /** The console area this article is about, for "Take me there". Always one of `STAFF_ROUTES`. */
  route: string | null;
  /** Shown on the empty state, where there is nothing to rank by. */
  popular: boolean;
  needs: readonly string[];
  steps: readonly string[];
  notes: readonly string[];
}

/** The flattened record the search index is built from. MiniSearch weights these fields differently. */
export interface HelpDocument {
  id: string;
  slug: string;
  title: string;
  summary: string;
  category: string;
  roleBadge: string;
  keywords: string;
  synonyms: string;
  body: string;
}

/** What a result shows: enough to choose between articles without opening one. */
export interface HelpHit {
  slug: string;
  title: string;
  summary: string;
  category: string;
  roleBadge: string;
}

/**
 * Who an article is for, named by the least privileged role that can open it: an article a cashier can read is a
 * cashier's article even though an administrator sees it too.
 */
const BADGE_ORDER: readonly StaffRole[] = ["CASHIER", "KITCHEN", "MANAGER", "ADMIN"];

export function roleBadge(roles: readonly StaffRole[]): string {
  const narrowest = BADGE_ORDER.find((role) => roles.includes(role)) ?? "ADMIN";
  return STAFF_ROLE_LABELS[narrowest];
}

/** The articles these roles may read. An administrator or manager holds every article's role, so they see all. */
export function visibleArticles(articles: readonly HelpArticle[], roles: readonly StaffRole[]): HelpArticle[] {
  return articles.filter((article) => article.roles.some((role) => roles.includes(role)));
}

export function canReadArticle(article: HelpArticle, roles: readonly StaffRole[]): boolean {
  return article.roles.some((role) => roles.includes(role));
}

/** The console area an article's `route` names, or undefined when it names nothing real. */
export function routeIdForHref(href: string | null): StaffRouteId | undefined {
  if (!href) return undefined;
  return STAFF_ROUTES.find((route) => route.href === href)?.id;
}

export function toHelpDocument(article: HelpArticle): HelpDocument {
  return {
    id: article.slug,
    slug: article.slug,
    title: article.title,
    summary: article.summary,
    category: article.category,
    roleBadge: roleBadge(article.roles),
    keywords: article.keywords.join(" "),
    synonyms: article.synonyms.join(" "),
    body: [...article.needs, ...article.steps, ...article.notes].join(" "),
  };
}

/**
 * The questions offered before anything is typed, each tied to the article it is meant to find. Tying them to a
 * slug is what keeps a chip from being a dead end: a suggestion is only offered when the person can read the
 * article that answers it.
 */
const SUGGESTED_QUESTIONS: ReadonlyArray<{ slug: string; question: string }> = [
  { slug: "add-a-product", question: "How to add product" },
  { slug: "take-an-order", question: "Take an order" },
  { slug: "take-a-cash-payment", question: "Give change" },
  { slug: "work-the-kitchen-board", question: "Kitchen board" },
  { slug: "refund-or-cancel-an-order", question: "Refund an order" },
  { slug: "add-a-table-and-qr-codes", question: "Print QR codes" },
  { slug: "split-a-bill", question: "Split the bill" },
  { slug: "invite-a-staff-member", question: "Add a cashier" },
];

export function suggestedQuestions(articles: readonly HelpArticle[]): string[] {
  const readable = new Set(articles.map((article) => article.slug));
  return SUGGESTED_QUESTIONS.filter(({ slug }) => readable.has(slug)).map(({ question }) => question);
}

/** The articles to offer when there is nothing to rank by, falling back to the first few this person can read. */
export function popularArticles(articles: readonly HelpArticle[]): HelpArticle[] {
  const marked = articles.filter((article) => article.popular);
  return marked.length > 0 ? marked : articles.slice(0, 5);
}

export function toHelpHit(article: HelpArticle): HelpHit {
  return {
    slug: article.slug,
    title: article.title,
    summary: article.summary,
    category: article.category,
    roleBadge: roleBadge(article.roles),
  };
}
