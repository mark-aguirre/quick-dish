import type { StaffRole } from "../../lib/staff-access";
import type { HelpArticle } from "./help-content";

/**
 * The frontmatter QuickDish help articles use: `key: value` and `key: [one, two]`, nothing else. A repo-owned
 * content set does not need a YAML parser, and one fewer dependency is one fewer thing to keep current.
 */
type Frontmatter = Readonly<Record<string, string | string[]>>;

const FRONTMATTER = /^---\r?\n([\s\S]*?)\r?\n---\r?\n?/;
const ROLES: readonly StaffRole[] = ["ADMIN", "MANAGER", "CASHIER", "KITCHEN"];

function parseFrontmatter(raw: string, slug: string): { data: Frontmatter; body: string } {
  const match = FRONTMATTER.exec(raw);
  if (!match?.[1]) throw new Error(`Help article ${slug} has no frontmatter block.`);
  const data: Record<string, string | string[]> = {};
  for (const line of match[1].split(/\r?\n/)) {
    if (line.trim() === "") continue;
    const separator = line.indexOf(":");
    if (separator === -1) throw new Error(`Help article ${slug} has a frontmatter line without a key: ${line}`);
    const key = line.slice(0, separator).trim();
    const value = line.slice(separator + 1).trim();
    data[key] = value.startsWith("[") && value.endsWith("]")
      ? value.slice(1, -1).split(",").map((item) => item.trim()).filter(Boolean)
      : value;
  }
  return { data, body: raw.slice(match[0].length) };
}

function text(data: Frontmatter, key: string, slug: string): string {
  const value = data[key];
  if (typeof value !== "string" || value === "") throw new Error(`Help article ${slug} is missing ${key}.`);
  return value;
}

function list(data: Frontmatter, key: string): readonly string[] {
  const value = data[key];
  if (Array.isArray(value)) return value;
  return typeof value === "string" && value !== "" ? [value] : [];
}

function parseRoles(data: Frontmatter, slug: string): readonly StaffRole[] {
  const named = list(data, "roles");
  if (named.length === 0) throw new Error(`Help article ${slug} names no roles.`);
  for (const role of named) {
    if (!ROLES.includes(role as StaffRole)) throw new Error(`Help article ${slug} names an unknown role ${role}.`);
  }
  return named as readonly StaffRole[];
}

/**
 * The body's three sections. Only these headings are understood, so a typo in a heading is a missing section
 * rather than text that silently lands nowhere.
 */
const SECTIONS: Readonly<Record<string, "needs" | "steps" | "notes">> = {
  "What you'll need": "needs",
  "What you’ll need": "needs",
  Steps: "steps",
  "Good to know": "notes",
};

/** Strips the `- ` or `1. ` marker a list item carries, or answers undefined for a line that is not one. */
function itemText(line: string): string | undefined {
  const bullet = /^[-*]\s+(.*)$/.exec(line);
  if (bullet?.[1]) return bullet[1].trim();
  const numbered = /^\d+\.\s+(.*)$/.exec(line);
  return numbered?.[1]?.trim();
}

function parseBody(body: string, slug: string): Pick<HelpArticle, "needs" | "steps" | "notes"> {
  const sections: Record<"needs" | "steps" | "notes", string[]> = { needs: [], steps: [], notes: [] };
  let current: "needs" | "steps" | "notes" | undefined;
  for (const line of body.split(/\r?\n/)) {
    const heading = /^##\s+(.*)$/.exec(line.trim());
    if (heading?.[1]) {
      const name = heading[1].trim();
      current = SECTIONS[name];
      if (!current) throw new Error(`Help article ${slug} has an unknown section heading: ${name}`);
      continue;
    }
    const item = itemText(line.trim());
    if (item && current) sections[current].push(item);
  }
  if (sections.steps.length === 0) throw new Error(`Help article ${slug} has no numbered steps.`);
  return sections;
}

/** One Markdown file, parsed into the article the pages and the index use. */
export function parseHelpArticle(slug: string, raw: string): HelpArticle {
  const { data, body } = parseFrontmatter(raw, slug);
  const route = typeof data.route === "string" && data.route !== "" ? data.route : null;
  return {
    slug,
    title: text(data, "title", slug),
    summary: text(data, "summary", slug),
    category: text(data, "category", slug),
    roles: parseRoles(data, slug),
    keywords: list(data, "keywords"),
    synonyms: list(data, "synonyms"),
    related: list(data, "related"),
    route,
    popular: data.popular === "true",
    ...parseBody(body, slug),
  };
}
