// @vitest-environment node
import { describe, expect, it } from "vitest";
import { STAFF_ROUTES } from "../../lib/staff-access";
import type { StaffRole } from "../../lib/staff-access";
import { helpArticles } from "./help-articles";
import { canReadArticle, routeIdForHref, toHelpDocument, visibleArticles } from "./help-content";
import { buildHelpIndex, searchHelp } from "./help-search";

/** The index a person with these roles searches, which is the only index their device ever sees. */
function indexFor(roles: readonly StaffRole[]) {
  return buildHelpIndex(visibleArticles(helpArticles(), roles).map(toHelpDocument));
}

function slugsFor(roles: readonly StaffRole[], query: string): string[] {
  return searchHelp(indexFor(roles), query).map((hit) => hit.slug);
}

describe("help search relevance", () => {
  it("answers Jonas's question with the add-a-product article first", () => {
    expect(slugsFor(["ADMIN"], "How to add product")[0]).toBe("add-a-product");
  });

  it.each([
    ["create item", "add-a-product"],
    ["new dish", "add-a-product"],
    ["menu item", "add-a-product"],
    ["how do I give change", "take-a-cash-payment"],
    ["split the bill", "split-a-bill"],
    ["print qr codes", "add-a-table-and-qr-codes"],
    ["refund customer", "refund-or-cancel-an-order"],
    ["senior citizen discount", "add-a-senior-or-pwd-discount"],
    ["create and publish a promotion", "create-a-promotion"],
    ["set up kitchen stations", "set-up-kitchen-stations"],
    ["change price", "edit-a-product"],
    ["add a cashier", "invite-a-staff-member"],
    ["which payment methods", "choose-payment-methods"],
    ["add a menu category", "add-a-category"],
    ["two tap workflow", "work-the-kitchen-board"],
    ["station routing", "send-orders-to-a-station"],
  ])("finds the right article for %s", (query, slug) => {
    expect(slugsFor(["ADMIN"], query)[0]).toBe(slug);
  });

  it.each(["How to add prodcut", "add produt", "how to add a prodct"])("forgives the typo in %s", (query) => {
    expect(slugsFor(["ADMIN"], query)[0]).toBe("add-a-product");
  });

  it("answers an unanticipated phrasing with the nearest articles rather than nothing", () => {
    expect(slugsFor(["ADMIN"], "product refund kitchen").length).toBeGreaterThan(0);
  });

  it("returns nothing for an empty query, so the page can offer its suggestions instead", () => {
    expect(searchHelp(indexFor(["ADMIN"]), "   ")).toEqual([]);
  });
});

describe("help role filtering", () => {
  it("keeps the owner-only articles out of a cashier's index", () => {
    const readable = visibleArticles(helpArticles(), ["CASHIER"]).map((article) => article.slug);

    expect(readable).toContain("take-an-order");
    expect(readable).not.toContain("add-a-product");
    expect(readable).not.toContain("invite-a-staff-member");
    expect(slugsFor(["CASHIER"], "How to add product")).not.toContain("add-a-product");
  });

  it("gives a cook the kitchen articles only", () => {
    expect(visibleArticles(helpArticles(), ["KITCHEN"]).map((article) => article.slug))
      .toEqual(["send-orders-to-a-station", "work-the-kitchen-board"]);
  });

  it("shows an administrator and a manager every article their own roles can act on", () => {
    const all = helpArticles();

    expect(visibleArticles(all, ["ADMIN"])).toHaveLength(all.length);
    // A manager holds every article but the four the console keeps to an administrator.
    expect(visibleArticles(all, ["MANAGER"]).map((article) => article.slug)).toEqual(
      all.filter((article) => !(article.roles.length === 1 && article.roles[0] === "ADMIN")).map((article) => article.slug),
    );
  });

  it("badges an article with the least privileged role that can read it", () => {
    const badges = Object.fromEntries(helpArticles().map((article) => [article.slug, toHelpDocument(article).roleBadge]));

    expect(badges["take-an-order"]).toBe("Cashier");
    expect(badges["work-the-kitchen-board"]).toBe("Kitchen staff");
    expect(badges["add-a-product"]).toBe("Manager");
    expect(badges["invite-a-staff-member"]).toBe("Administrator");
  });
});

describe("help content", () => {
  it("ships a first batch of articles, each with steps and a summary", () => {
    const all = helpArticles();

    expect(all.length).toBeGreaterThanOrEqual(10);
    for (const article of all) {
      expect(article.steps.length, article.slug).toBeGreaterThan(0);
      expect(article.summary, article.slug).not.toBe("");
      expect(article.synonyms.length, article.slug).toBeGreaterThan(0);
    }
  });

  it("only relates articles that exist and that the same reader may open", () => {
    const bySlug = new Map(helpArticles().map((article) => [article.slug, article]));

    for (const article of helpArticles()) {
      for (const slug of article.related) {
        const target = bySlug.get(slug);
        expect(target, `${article.slug} relates to the unknown article ${slug}`).toBeDefined();
        expect(canReadArticle(target!, article.roles), `${article.slug} relates to ${slug}, which its readers cannot open`).toBe(true);
      }
    }
  });
});

describe("help deep links", () => {
  it("points every Take me there at a console route that exists", () => {
    const hrefs = new Set<string>(STAFF_ROUTES.map((route) => route.href));

    for (const article of helpArticles()) {
      expect(article.route, `${article.slug} names no route`).not.toBeNull();
      expect(hrefs.has(article.route as string), `${article.slug} points at ${article.route}, which is not a console route`).toBe(true);
      expect(routeIdForHref(article.route), article.slug).toBeDefined();
    }
  });

  it("never sends a reader to an area their role cannot open", () => {
    for (const article of helpArticles()) {
      const route = STAFF_ROUTES.find((candidate) => candidate.href === article.route);
      for (const role of article.roles) {
        expect(route?.roles.includes(role), `${article.slug} is written for ${role}, who cannot open ${article.route}`).toBe(true);
      }
    }
  });
});
