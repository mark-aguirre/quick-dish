/** @vitest-environment node */
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

const css = readFileSync(join(import.meta.dirname, "customer.css"), "utf8");

function rule(selector: string): string {
  const escaped = selector.replace(/[.[\]()]/g, "\\$&");
  return [...css.matchAll(new RegExp(`(?:^|\\n)${escaped}\\s*\\{([^}]*)\\}`, "g"))].map((match) => match[1]).join("\n");
}

const checkoutCss = css.slice(css.indexOf("Checkout, payment return and order status"));

describe("checkout and order status layout", () => {
  it("keeps the pay bar and the order page inside the device safe areas", () => {
    expect(rule(".cm-co__bar")).toMatch(/safe-area-inset-bottom/);
    expect(rule(".cm-co__bar")).toMatch(/safe-area-inset-left/);
    expect(rule(".cm-co__header")).toMatch(/safe-area-inset-top/);
    expect(rule(".cm-order")).toMatch(/safe-area-inset-bottom/);
    expect(rule(".cm-order")).toMatch(/safe-area-inset-top/);
  });

  it("scrolls the checkout body inside the fixed shell and lets the order page scroll as a document", () => {
    expect(rule(".cm-co__body")).toMatch(/overflow-y:\s*auto/);
    expect(rule(".cm-co__body")).toMatch(/min-height:\s*0/);
    expect(rule(".cm-co__body")).toMatch(/grid-auto-rows:\s*max-content/);
    expect(rule(".cm-order")).toMatch(/min-height:\s*100dvh/);
    expect(rule(".cm-order")).not.toMatch(/overflow:\s*hidden/);
  });

  it("lets long text and payment rows shrink at 320px without viewport-width units", () => {
    expect(rule(".cm-co__line")).toMatch(/minmax\(0,\s*1fr\)/);
    expect(rule(".cm-co__copy")).toMatch(/min-width:\s*0/);
    expect(rule(".cm-payment__rows > div")).toMatch(/minmax\(0,\s*1fr\)/);
    expect(rule(".cm-order__card")).toMatch(/overflow-wrap:\s*anywhere/);
    expect(rule(".cm-notice-card")).toMatch(/overflow-wrap:\s*anywhere/);
    expect(rule(".cm-timeline__step")).toMatch(/minmax\(0,\s*1fr\)/);
    expect(checkoutCss).not.toMatch(/\d\s*vw\b/);
  });

  it("keeps 44px or larger targets for navigation, disclosures and payment", () => {
    expect(rule(".cm-co__back")).toMatch(/min-height:\s*var\(--qd-target-min\)/);
    expect(rule(".cm-disclosure__trigger")).toMatch(/min-height:\s*68px/);
    expect(rule(".cm-co__pay")).toMatch(/min-height:\s*48px/);
    expect(rule(".cm-co__bar")).toMatch(/grid-template-columns:\s*minmax\(min-content,\s*0\.72fr\)/);
    expect(rule(".cm-co__bar")).not.toMatch(/minmax\(88px/);
    expect(rule(".cm-link")).toMatch(/min-height:\s*var\(--qd-target-min\)/);
  });

  it("shows keyboard focus on the paper header, disclosure triggers and plain links", () => {
    expect(checkoutCss).toMatch(/\.cm-co__back:focus-visible[\s\S]*?outline:\s*3px solid var\(--qd-focus\)/);
    expect(rule(".cm-disclosure__trigger:focus-visible")).toMatch(/outline-offset:\s*-3px/);
    expect(checkoutCss).toMatch(/\.cm-link:focus-visible\s*\{[^}]*outline:\s*3px solid var\(--qd-focus\)/);
  });

  it("uses fixed checkout thumbnails and flat bordered cards without resting shadows", () => {
    expect(rule(".cm-co__image")).toMatch(/width:\s*88px/);
    expect(rule(".cm-co__image")).toMatch(/height:\s*88px/);
    expect(rule(".cm-co-card")).toMatch(/border:\s*1px solid var\(--qd-line\)/);
    expect(rule(".cm-co-card")).not.toMatch(/box-shadow/);
  });

  it("removes decorative motion and the order pulse for reduced-motion users", () => {
    expect(rule(".cm-timeline__step--current .cm-timeline__marker")).toMatch(/animation:\s*cm-pulse/);
    expect(checkoutCss).toMatch(/@media \(prefers-reduced-motion: reduce\)[\s\S]*?\.cm-disclosure__chevron\s*\{[^}]*transition:\s*none/);
    expect(checkoutCss).toMatch(/@media \(prefers-reduced-motion: reduce\)\s*\{\s*\.cm-timeline__step--current \.cm-timeline__marker\s*\{\s*animation:\s*none/);
  });

  it("compacts the checkout header, thumbnails and pay bar on short landscape screens", () => {
    expect(checkoutCss).toMatch(/@media \(max-height: 500px\)\s*\{[\s\S]*\.cm-co__image\s*\{[^}]*width:\s*68px/);
    expect(checkoutCss).toMatch(/@media \(max-height: 500px\)\s*\{[\s\S]*\.cm-co__bar\s*\{[^}]*grid-template-columns/);
  });
});
