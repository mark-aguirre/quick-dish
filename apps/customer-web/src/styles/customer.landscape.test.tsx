import { render, screen } from "@testing-library/react";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { CartProvider } from "../features/cart/CartProvider";
import { SCENE, menu } from "../features/menu/menu.fixture";
import { MenuScreen } from "../features/menu/MenuScreen";

const css = readFileSync(join(import.meta.dirname, "customer.css"), "utf8");

/** The body of the first `@media (<condition>) { ... }` block, with nested braces balanced. */
function mediaBlock(condition: string): string {
  const start = css.indexOf(`@media (${condition}) {`);
  if (start < 0) return "";
  let depth = 0;
  for (let index = css.indexOf("{", start); index < css.length; index += 1) {
    if (css[index] === "{") depth += 1;
    if (css[index] === "}" && --depth === 0) return css.slice(css.indexOf("{", start) + 1, index);
  }
  return "";
}

function rulesIn(block: string): Array<{ selectors: string[]; body: string }> {
  return [...block.matchAll(/([^{}]+)\{([^{}]*)\}/g)].map(([, selector, body]) => ({
    selectors: (selector ?? "").split(",").map((entry) => entry.trim()),
    body: body ?? "",
  }));
}

const compact = mediaBlock("max-height: 500px");
const compactRules = rulesIn(compact);

function px(selector: string, property: string): number {
  const declared = compactRules
    .filter((entry) => entry.selectors.includes(selector))
    .map((entry) => entry.body.match(new RegExp(`(?:^|[;\\s])${property}:\\s*(?:max\\(|calc\\()?(\\d+)px`)))
    .findLast(Boolean);
  if (!declared) throw new Error(`No ${property} in the compact rule for ${selector}`);
  return Number(declared[1]);
}

describe("short-viewport (landscape) layout", () => {
  it("declares a compact layout for viewports up to 500px tall", () => {
    expect(compact).not.toBe("");
    expect(compact).toMatch(/\.cm-header\s*\{[^}]*display:\s*grid/);
    expect(compact).toMatch(/\.cm-header__top\s*\{[^}]*display:\s*contents/);
    expect(compact).toMatch(/grid-template-areas:\s*"brand title table search"/);
  });

  it("moves the search to a second row on narrow short viewports", () => {
    const narrow = mediaBlock("max-height: 500px) and (max-width: 559px");
    expect(narrow).toMatch(/"search search search"/);
  });

  it("hides only the wordmark and the context line, never the restaurant, table or search", () => {
    const hidden = compactRules.filter((entry) => /display:\s*none/.test(entry.body)).flatMap((entry) => entry.selectors);
    expect(hidden.sort()).toEqual([".cm-brand__name", ".cm-header__context"]);
    renderMenu();
    const identity = [screen.getByRole("heading", { level: 1 }), document.querySelector(".cm-table"), screen.getByRole("searchbox", { name: "Search the menu" })];
    for (const element of identity) {
      expect(element).toBeInTheDocument();
      for (const selector of hidden) expect(element?.closest(selector)).toBeNull();
    }
    for (const selector of hidden) expect(document.querySelector(selector)).not.toBeNull();
    expect(screen.getByRole("heading", { level: 1 })).toHaveTextContent("Mang Tomas Grill");
    expect(document.querySelector(".cm-table")).toHaveTextContent("Table 12");
  });

  it("keeps highlight rows horizontally scrollable without hiding them in short viewports", () => {
    expect(css).toMatch(/\.cm-highlights__list\s*\{[^}]*overflow-x:\s*auto/);
    const hidden = compactRules.filter((entry) => /display:\s*none/.test(entry.body)).flatMap((entry) => entry.selectors);
    expect(hidden).not.toContain(".cm-highlights");
  });

  it("keeps the restaurant name on one line and the search at a 44px target", () => {
    expect(compact).toMatch(/\.cm-header__title\s*\{[^}]*line-clamp:\s*1/);
    expect(compact).toMatch(/\.cm-search\s*\{[^}]*min-height:\s*var\(--qd-target-min\)/);
    expect(compact).toMatch(/\.cm-dock__button\s*\{[^}]*min-height:\s*var\(--qd-target-min\)/);
  });

  // The declared heights of the compact header, category heading and dock, summed per viewport height.
  // The real layout of the same viewports is measured by `pnpm check:landscape`.
  describe.each([
    [844, 390, 200],
    [667, 375, 190],
    [568, 320, 150],
  ])("%ix%i", (_width, height, minimumList) => {
    it(`leaves at least ${minimumList}px for the dish list`, () => {
      const search = 44;
      const header = px(".cm-header", "padding-bottom") + 6 + search;
      const dock = px(".cm-dock", "padding-top") + px(".cm-dock", "padding-bottom") + 44;
      const heading = px(".cm-menu__title", "padding-top") + px(".cm-menu__title", "padding-bottom") + 22;
      expect(height - header - dock - heading).toBeGreaterThanOrEqual(minimumList);
    });
  });
});

function renderMenu() {
  return render(
    <CartProvider scene={SCENE} menuVersion={menu.menuVersion}>
      <MenuScreen scene={SCENE} menu={menu} etag={'"7-aaaaaaaa"'} />
    </CartProvider>,
  );
}
