// Temporary design harness: wraps the dumped Categories DOM in the production stylesheets and sidebar.
import { readFileSync, writeFileSync } from "node:fs";
import { resolve } from "node:path";

const here = resolve(import.meta.dirname);

const NAV = [
  ["menu", "Menu", ""],
  ["categories", "Categories", ""],
  ["tables", "Tables &amp; QR", ""],
  ["orders", "Orders", "6"],
  ["payments", "Payments", ""],
  ["kitchen", "Kitchen", "3"],
];

const ICONS = {
  menu: '<path d="M4 5h16M5.5 9h13l-1 10h-11l-1-10Z"/><path d="M9 9a3 3 0 0 1 6 0M12 3v2"/>',
  categories: '<rect x="4" y="4" width="6" height="6" rx="1"/><rect x="14" y="4" width="6" height="6" rx="1"/><rect x="4" y="14" width="6" height="6" rx="1"/><rect x="14" y="14" width="6" height="6" rx="1"/>',
  tables: '<path d="M4 8h16M6 8v10m12-10v10M3 12h18"/><path d="M9 12v6m6-6v6"/>',
  orders: '<path d="M7 4h10v16H7zM9 4V2h6v2"/><path d="M10 9h4m-4 4h4m-4 4h3"/>',
  payments: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="M3 9h18M7 15h4"/>',
  kitchen: '<path d="M6 10a6 6 0 0 1 12 0v1H6v-1Z"/><path d="M4 11h16v3a4 4 0 0 1-4 4H8a4 4 0 0 1-4-4v-3Zm5 7v3m6-3v3"/>',
};

function sidebar() {
  const items = NAV.map(([id, label, badge]) => `
      <li>
        <a class="qs-nav__link qd-focusable" href="#"${id === "categories" ? ' aria-current="page"' : ""}>
          <span class="qs-nav__icon" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-linecap="round" stroke-linejoin="round" stroke-width="1.8">${ICONS[id]}</svg></span>
          <span class="qs-nav__label">${label}</span>
          ${badge ? `<span class="qs-nav__badge">${badge}</span>` : ""}
        </a>
      </li>`).join("");
  return `
  <header class="qs-chrome">
    <p class="qs-brand">
      <span class="qs-brand__mark"><img src="../public/assets/quickdish/brand/quickdish-mascot.webp" width="34" height="34" alt=""></span>
      <span class="qs-brand__copy"><span class="qs-brand__name">QuickDish</span><span class="qs-brand__product">Staff console</span></span>
    </p>
    <nav class="qs-nav" aria-label="Primary"><ul class="qs-nav__list">${items}</ul></nav>
    <p class="qs-sidebar-note" aria-hidden="true"><span>Good food.</span><span>Happy days.</span></p>
    <div class="qs-shell-actions">
      <div class="qs-user"><button class="qs-user__trigger" type="button"><span class="qs-user__avatar">EA</span><span class="qs-user__name">E2E Admin</span></button></div>
    </div>
  </header>`;
}

function wrap(body, { withShell }) {
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<link rel="stylesheet" href="../node_modules/@fontsource/baloo-2/800.css">
<link rel="stylesheet" href="../node_modules/@fontsource/nunito/400.css">
<link rel="stylesheet" href="../node_modules/@fontsource/nunito/600.css">
<link rel="stylesheet" href="../node_modules/@fontsource/nunito/700.css">
<link rel="stylesheet" href="../node_modules/@fontsource/nunito/800.css">
<link rel="stylesheet" href="../../../packages/ui/src/styles/tokens.css">
<link rel="stylesheet" href="../src/styles/staff.css">
<link rel="stylesheet" href="../src/styles/categories.css">
<style>
  *, ::before, ::after { box-sizing: border-box; }
  html, body { margin: 0; min-height: 100%; }
  body { background: var(--qd-paper); color: var(--qd-ink); font-family: var(--qd-font-sans); font-size: 16px; line-height: 1.5; -webkit-font-smoothing: antialiased; }
  h1, h2, h3, p, ul, ol { margin: 0; }
  ul, ol { padding: 0; list-style: none; }
  button, input, select, textarea { font: inherit; color: inherit; }
  img, svg { display: block; }
  button { background: none; border: 0; }
  dialog { position: static; display: block; margin: 0; border: 1px solid var(--color-border); border-radius: 16px; padding: 20px; background: var(--color-surface); }
</style>
</head><body>
${withShell ? `<div class="qs-shell">${sidebar()}<main id="main" class="qs-main">${body}</main></div>` : body}
</body></html>`;
}

for (const [name, withShell] of [["categories-live", true], ["categories-reorder", false], ["categories-form", false]]) {
  const dump = readFileSync(resolve(here, `${name}.html`), "utf8")
    .replaceAll('src="/assets/quickdish/', 'src="../public/assets/quickdish/');
  writeFileSync(resolve(here, `${name}.view.html`), wrap(dump, { withShell }), "utf8");
}
console.log("wrote categories harness pages");
