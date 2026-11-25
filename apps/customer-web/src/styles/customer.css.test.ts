/** @vitest-environment node */
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

const css = readFileSync(join(import.meta.dirname, "customer.css"), "utf8");
const manifestSource = readFileSync(join(import.meta.dirname, "../app/manifest.ts"), "utf8");

/** The pixel value of a layout variable at a viewport width, following the file's media queries. */
function variableAt(name: string, width: number): number {
  let value = Number.NaN;
  const blocks = [...css.matchAll(/(?:@media \(([^)]+)\) \{\s*)?:root \{([^}]*)\}/g)];
  for (const [, condition, body] of blocks) {
    const max = condition?.match(/max-width:\s*(\d+)px/);
    const min = condition?.match(/min-width:\s*(\d+)px/);
    if (max && width > Number(max[1])) continue;
    if (min && width < Number(min[1])) continue;
    const declared = body?.match(new RegExp(`${name}:\\s*(\\d+)px`));
    if (declared) value = Number(declared[1]);
  }
  return value;
}

function rule(selector: string): string {
  const escaped = selector.replace(/[.[\]()]/g, "\\$&");
  return [...css.matchAll(new RegExp(`(?:^|\\n)${escaped}\\s*\\{([^}]*)\\}`, "g"))].map((match) => match[1]).join("\n");
}

describe.each([320, 390, 430])("menu layout at %ipx", (width) => {
  const rail = () => variableAt("--cm-rail", width);
  const photo = () => variableAt("--cm-photo", width);
  const gutter = () => variableAt("--cm-gutter", width);
  const stepperWidth = 44 + 24 + 44;
  const widestPrice = 90; // "₱12,500.00" in bold 17px
  const dishTextWidth = () => width - 1 - rail() - 2 * gutter() - 10 - photo();

  it("leaves room for dish text beside the rail and photo", () => {
    expect(dishTextWidth()).toBeGreaterThanOrEqual(width === 320 ? 110 : 140);
  });

  it("keeps the price clear of the stepper that overlaps the photo", () => {
    const overlap = Math.max(0, stepperWidth - photo());
    expect(widestPrice + overlap).toBeLessThanOrEqual(dishTextWidth());
  });

  it("fits the stepper and the photo inside the viewport", () => {
    expect(rail() + 2 * gutter() + photo() + 10).toBeLessThan(width);
  });
});

describe("menu layout rules", () => {
  it("scrolls the dish list and the rail inside a fixed-height shell", () => {
    expect(rule(".cm-app")).toMatch(/height:\s*100dvh/);
    expect(rule(".cm-app")).toMatch(/overflow:\s*hidden/);
    expect(rule(".cm-menu__list")).toMatch(/overflow-y:\s*auto/);
    expect(rule(".cm-menu__list")).toMatch(/min-height:\s*0/);
    expect(rule(".cm-rail")).toMatch(/overflow-y:\s*auto/);
  });

  it("lets grid children shrink so rows never clip horizontally", () => {
    expect(rule(".cm-content")).toMatch(/minmax\(0,\s*1fr\)/);
    expect(rule(".cm-dish")).toMatch(/minmax\(0,\s*1fr\)/);
    expect(rule(".cm-dish__copy")).toMatch(/min-width:\s*0/);
    expect(rule(".cm-dish__open")).toMatch(/overflow-wrap:\s*anywhere/);
    expect(rule(".cm-dish__description")).toMatch(/line-clamp:\s*2/);
    expect(rule(".cm-table__label")).toMatch(/text-overflow:\s*ellipsis/);
  });

  it("uses no viewport-width units that could overflow", () => {
    expect(css).not.toMatch(/\d\s*vw\b/);
  });

  it("pads the dock and sheet footer by the bottom safe area", () => {
    expect(rule(".cm-dock")).toContain("env(safe-area-inset-bottom)");
    expect(rule(".cm-sheet__footer")).toContain("env(safe-area-inset-bottom)");
  });

  it("gives every control a 44px target", () => {
    for (const selector of [".cm-round", ".cm-stepper__button", ".cm-search__clear"]) {
      expect(rule(selector)).toMatch(/width:\s*var\(--qd-target-min\)/);
      expect(rule(selector)).toMatch(/height:\s*var\(--qd-target-min\)/);
    }
    expect(rule(".cm-dish__open")).toMatch(/min-height:\s*var\(--qd-target-min\)/);
    expect(rule(".cm-rail__item")).toMatch(/min-height:\s*52px/);
    expect(rule(".cm-option")).toMatch(/min-height:\s*var\(--qd-target-min\)/);
  });

  it("keeps the search field at 16px so phones do not zoom on focus", () => {
    expect(rule(".cm-search__input")).toMatch(/font-size:\s*16px/);
    expect(rule(".cm-note__input")).toMatch(/font-size:\s*16px/);
  });

  it("shows a visible focus ring on the search capsule", () => {
    expect(rule(".cm-search:focus-within")).toMatch(/outline:\s*3px solid/);
  });

  it("switches animations off when the visitor prefers reduced motion", () => {
    const reduced = css.slice(css.indexOf("@media (prefers-reduced-motion: reduce)"));
    expect(reduced).toMatch(/animation:\s*none/);
    expect(reduced).toContain(".cm-sheet[open]");
    expect(reduced).toContain(".cm-skeleton");
  });
});

describe("installable app identity", () => {
  it("declares standalone display, theme colour and PNG icons, and registers no service worker", () => {
    expect(manifestSource).toContain('display: "standalone"');
    expect(manifestSource).toContain('theme_color: "#0d4b3a"');
    expect(manifestSource).toContain("icon-maskable-512.png");
    expect(manifestSource).not.toMatch(/serviceWorker/);
  });
});
