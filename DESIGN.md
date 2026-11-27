---
name: QuickDish
description: Table-QR ordering for Philippine restaurants - bottle-green enamel, a mango order ticket, cool paper.
colors:
  bottle-green: "#0d4b3a"
  bottle-green-deep: "#083a2c"
  on-green: "#ffffff"
  mango: "#f7c948"
  mango-deep: "#e0ad2f"
  cool-paper: "#f7faf8"
  surface-white: "#ffffff"
  mint-wash: "#e8f0eb"
  ink: "#17231e"
  muted-slate: "#56635c"
  hairline: "#d9e3dd"
  control-stroke: "#6b7a72"
  chili-red: "#cb4935"
  on-danger: "#ffffff"
  neutral-bg: "#eaeeec"
  neutral-fg: "#33403a"
  info-bg: "#e1eefb"
  info-fg: "#174a7c"
  success-bg: "#e2f3e8"
  success-fg: "#14532d"
  warning-bg: "#fdf0c8"
  warning-fg: "#6b4700"
  danger-bg: "#fbe9e5"
  danger-fg: "#9b2c1b"
  disabled-bg: "#e3e8e5"
  disabled-fg: "#5e6b64"
typography:
  display:
    fontFamily: "Familjen Grotesk, Segoe UI, system-ui, sans-serif"
    fontSize: "1.75rem"
    fontWeight: 700
    lineHeight: 1.2
    letterSpacing: "-0.02em"
  headline:
    fontFamily: "Familjen Grotesk, Segoe UI, system-ui, sans-serif"
    fontSize: "21px"
    fontWeight: 700
    lineHeight: 1.15
    letterSpacing: "-0.02em"
  title:
    fontFamily: "Familjen Grotesk, Segoe UI, system-ui, sans-serif"
    fontSize: "18px"
    fontWeight: 700
    lineHeight: 1.2
    letterSpacing: "-0.015em"
  body:
    fontFamily: "Familjen Grotesk, Segoe UI, system-ui, sans-serif"
    fontSize: "15px"
    fontWeight: 400
    lineHeight: 1.4
  label:
    fontFamily: "Familjen Grotesk, Segoe UI, system-ui, sans-serif"
    fontSize: "13px"
    fontWeight: 600
    lineHeight: 1.3
rounded:
  chip: "8px"
  rail: "10px"
  control: "12px"
  card: "16px"
  sheet: "20px"
  pill: "999px"
spacing:
  hair: "2px"
  tight: "4px"
  snug: "6px"
  row: "8px"
  block: "10px"
  group: "12px"
  section: "14px"
  frame: "16px"
components:
  button-primary:
    backgroundColor: "{colors.bottle-green}"
    textColor: "{colors.on-green}"
    rounded: "{rounded.control}"
    padding: "0 16px"
    height: "44px"
  button-primary-hover:
    backgroundColor: "{colors.bottle-green-deep}"
    textColor: "{colors.on-green}"
  button-secondary:
    backgroundColor: "{colors.surface-white}"
    textColor: "{colors.bottle-green}"
    rounded: "{rounded.control}"
    padding: "0 16px"
    height: "44px"
  button-danger:
    backgroundColor: "{colors.chili-red}"
    textColor: "{colors.on-danger}"
    rounded: "{rounded.control}"
    height: "44px"
  button-disabled:
    backgroundColor: "{colors.disabled-bg}"
    textColor: "{colors.disabled-fg}"
    rounded: "{rounded.control}"
    height: "44px"
  field-input:
    backgroundColor: "{colors.surface-white}"
    textColor: "{colors.ink}"
    rounded: "{rounded.control}"
    padding: "8px 12px"
    height: "44px"
  status-badge:
    backgroundColor: "{colors.success-bg}"
    textColor: "{colors.success-fg}"
    rounded: "{rounded.pill}"
    padding: "2px 8px"
  cart-dock:
    backgroundColor: "{colors.mango}"
    textColor: "{colors.ink}"
    padding: "8px 14px"
  cart-dock-button:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.on-green}"
    rounded: "{rounded.control}"
    height: "44px"
---

# Design System: QuickDish

## Overview

**Creative North Star: "The Carinderia Ticket"**

QuickDish looks like the counter of a well-run Filipino eatery: bottle-green enamel on the fixtures, a mango-yellow ticket for the order you are actually placing, and cool paper everywhere else. Nothing is glossy and nothing floats. The surfaces are flat, separated by a single hairline, because the thing that deserves attention is the food and its price, not the container around it.

The diner holds this in one hand, at a table, under mixed indoor light, deciding among dishes. So the customer surface is dense on purpose: the header, the category rail, the dish list and the order dock all stay on screen at once, and a 390px phone shows five dishes rather than three. The staff console is the same world at desk scale - the same green chrome, the same hairlines, the same 44px controls - just given a 1.2 type scale and room to breathe.

Colour is rationed. Green is structure and commitment (chrome, primary action, focus). Mango is the diner's own order and nothing else. Every other tone is a status pair, used only when the system has something to report.

**Key Characteristics:**

- Flat paper surfaces, separated by 1px hairlines, with no resting shadows.
- Bottle green for chrome and commitment; mango for the order itself.
- One typeface, Familjen Grotesk, self-hosted, four weights.
- Phone-first density on the diner screens; a 1.2 rem scale on the staff console.
- Every interactive target is at least 44px, at every breakpoint.
- Money is always tabular, always with the peso sign, never a bare decimal.

## Colors

A cooled, slightly herbal palette: dark green and off-white greens carry the structure, and a single warm yellow carries the order.

### Primary

- **Bottle Green** (`#0d4b3a`): App chrome - the customer header, the staff sidebar and top bar, primary buttons, the focus ring on light surfaces, timeline markers for completed steps. It is also the colour of commitment: the Pay and Add to order buttons.
- **Bottle Green Deep** (`#083a2c`): The hover state of anything already green, and the divider inside the staff sidebar.

### Secondary

- **Mango** (`#f7c948`): The cart dock, the quantity badge on a dish photo, the active category marker in the rail, and the current step of the order timeline. Mango means "this is your order, in progress".
- **Mango Deep** (`#e0ad2f`): The dock's top border and the warning border, where mango needs an edge rather than a fill.

### Neutral

- **Cool Paper** (`#f7faf8`): The page behind everything, and sheet footers.
- **Surface White** (`#ffffff`): Cards, the dish list, sheets, tables, the search capsule.
- **Mint Wash** (`#e8f0eb`): The category rail, photo placeholders, the active sidebar link, count bubbles on the kitchen board.
- **Ink** (`#17231e`): All primary text, and the dock's own button.
- **Muted Slate** (`#56635c`): Dish descriptions, meta lines, timestamps, table headers, hints.
- **Hairline** (`#d9e3dd`): Every divider, card border and row separator in the system.
- **Control Stroke** (`#6b7a72`): Input and timeline-marker borders, where a hairline would be too faint to read as an affordance.

### Status

Each status is a background and foreground that ship together: **neutral** (`#eaeeec` / `#33403a`), **info** (`#e1eefb` / `#174a7c`), **success** (`#e2f3e8` / `#14532d`), **warning** (`#fdf0c8` / `#6b4700`), **danger** (`#fbe9e5` / `#9b2c1b`). **Chili Red** (`#cb4935`) is the destructive action and the cart-count badge; it is never a surface.

### Named Rules

**The Two-Job Rule.** Green is chrome and commitment. Mango is the diner's order. If a new element is neither, it is paper, ink and a hairline.

**The Paired Tone Rule.** A status colour never arrives alone. Use the matching `-bg` and `-fg` from the same family, so contrast is guaranteed by construction; every pair clears 4.5:1 and the packages/ui tests enforce it.

**The Rationed Accent Rule.** On any diner screen, mango appears on the dock and at most one in-list marker. A second mango surface means the first one stopped meaning anything.

## Typography

**Display and Body Font:** Familjen Grotesk (variable, self-hosted via `next/font`), falling back to "Segoe UI", system-ui, sans-serif.
**Label/Mono Font:** none. Numerals come from the same face with `font-variant-numeric: tabular-nums`.

**Character:** A geometric grotesque with slightly humanist proportions - plain enough for a price list, warm enough that a menu does not read like a form. Negative tracking on headings (-0.015em to -0.02em) tightens it into something that looks set rather than typed.

### Hierarchy

- **Display** (700, 1.75rem, 1.2, -0.02em): Staff page titles only.
- **Headline** (700, 21px, 1.15, -0.02em): The restaurant name in the diner header, "Review and pay", the order status headline. Clamped to two lines.
- **Title** (700, 18px/1.2 customer, 1.2rem staff): Category headings, kitchen column headings, sheet sections.
- **Subtitle** (700, 19px, -0.015em): Bottom-sheet titles.
- **Body** (400, 15px customer / 16px staff, 1.4-1.5): Descriptions, notices, paragraphs. Staff prose is capped at 65ch.
- **Dish name** (700, 16px, 1.2): The list's primary voice, and its tap target.
- **Label** (600, 13px): Hints, meta, timestamps, table headers, the rail's category names.
- **Micro** (700-800, 11-12px): Chips, counts, badges. Never used for prose.

### Named Rules

**The 16px Input Rule.** Any field a phone can focus is set at exactly 16px - search, note, staff inputs. Below that, iOS zooms the viewport and the layout breaks.

**The Primary Voice Rule.** In a dish row the name is the only 700-weight 16px element. The price matches its size but never exceeds it; the description sits at 13px muted. Three steps, no more.

## Layout

**The diner surface is a fixed shell.** `.cm-app` is `100dvh` with `overflow: hidden`, capped at 560px and centred. Inside it the header and the cart dock are `flex: none`, and only two regions scroll: the category rail and the dish list, each with `overscroll-behavior: contain`. The dish list is a two-column grid of `minmax(0, 1fr)` copy and a fixed photo column, so a long name wraps instead of pushing the photo off screen.

**Three width sets** size the rail, photo and gutter: narrow (≤359px: 80 / 76 / 10), base (88 / 84 / 12) and roomy (≥430px: 96 / 92 / 14). A fourth set answers viewport *height*: under 500px tall the header collapses to a single row, the wordmark and the "Dine-in menu" line are dropped, and the photo shrinks to 68px, because a sideways phone has about 390px to spend and the dish list must keep 200 of them.

**Density is a five-step scale** declared at the top of `customer.css`: `--cm-tight` 2px, `--cm-snug` 6px, `--cm-row` 8px, `--cm-block` 10px, `--cm-section` 14px. Tight binds a name to its description; row is the padding of any list row; block separates blocks inside a sheet; section separates fieldsets. The shared `--qd-space-1..4` (4/8/12/16) scale carries the staff console.

**The staff console is one markup, two shapes.** Under 960px the chrome is a green top bar above a horizontally scrolling nav strip; from 960px the same elements become a sticky 248px green sidebar with the page scrolling beside it. Content is capped at 1200px, with gutters stepping 16 → 24 → 40px at 640 and 960.

**Safe areas are explicit.** Every fixed edge - diner header, dock, sheet footer, pay bar, order page - pads by `env(safe-area-inset-*)` so notches and home bars never cover a control.

### Named Rules

**The Fixed Shell Rule.** On the diner surface, the header and the dock never scroll. Anything new belongs in the scrolling region, not between them.

**The No-vw Rule.** The customer stylesheet contains no viewport-width units; a `vw` value is a horizontal-overflow bug waiting for a scrollbar. This is test-enforced.

**The Shrinkable Grid Rule.** Every grid column that holds text is `minmax(0, 1fr)` and every text container gets `min-width: 0`. An implicit `auto` track sizes itself to the longest unbroken word and silently overflows - which is exactly how category names once ran underneath the dish list.

## Elevation & Depth

The system is flat. Depth comes from tone (paper behind, white cards on top, mint for recessed rails) and from a single 1px hairline, never from a shadow on a resting surface. Only three things cast one, and all three genuinely float: the staff account panel, the staff dialog, and the two diner bottom sheets - which use a dark backdrop instead of a shadow. The round add button and the quantity stepper carry a 3px white ring, which is a cutout against the dish photo, not elevation.

### Shadow Vocabulary

- **Overlay panel** (`box-shadow: 0 8px 24px rgb(23 35 30 / 0.2)`): The staff account menu.
- **Dialog** (`box-shadow: 0 16px 48px rgb(23 35 30 / 0.3)`): Modal dialogs in the staff console, paired with a 2px green border.
- **Sheet backdrop** (`rgb(23 35 30 / 0.55)`): Diner bottom sheets. The sheet itself has no shadow.
- **Control cutout** (`box-shadow: 0 0 0 3px var(--qd-surface)`): Separates a green circular control from the photo it sits on.
- **Nav underline** (`box-shadow: inset 0 -3px 0 var(--qd-green)`): The current page in the staff top bar.

### Named Rules

**The Flat Paper Rule.** Shadows belong only to things that overlay the page. A card, a row, a dock or a header gets tone and a hairline, and nothing else.

**The One Edge Rule.** Elevation is declared once: a border or a shadow, never both on the same resting surface.

## Shapes

Soft rectangles throughout, with the radius naming the element's job: 8px chips, 10px rail items, 12px controls (`--qd-radius-control`: buttons, inputs, dish photos, the search capsule), 16px cards (`--qd-radius-card`), 20px on the top corners only of a bottom sheet, and full pills (999px) for counts, badges and status. Circular is reserved for 44px single-purpose controls: the add button and the stepper's plus and minus.

Borders are 1px hairlines by default. 2px appears in exactly three places that must read as interactive or modal: the secondary button's green outline, an invalid field, and the staff dialog's green frame. Focus is always a 3px ring with a 2px offset - green on light surfaces, white on green ones.

### Named Rules

**The 44 Rule.** Every control is at least `--qd-target-min` (44px) in both axes, even when its visible mark is smaller. The dish name reaches 44px with padding and an equal negative margin, so the target's bleed matches the row padding exactly and two neighbouring targets meet at the divider instead of overlapping across it.

**The Pill-For-Small Rule.** Pills are for counts, badges and status. A pill-shaped button or card is out of world; those take 12px and 16px.

## Components

### Buttons

- **Shape:** 12px radius (`--qd-radius-control`), 44px minimum height and width, 16px horizontal padding, 700 weight, 2px transparent border so variants can colour it without shifting layout.
- **Primary:** bottle green on white text. Hover deepens to `#083a2c`. The commitment actions use it: Add to order, Pay, Resume payment.
- **Secondary:** white with a 2px green border and green text; hover fills with mint wash.
- **Danger:** chili red with white text, for destructive staff actions only.
- **Disabled:** `#e3e8e5` fill, `#5e6b64` text, `cursor: not-allowed`; `aria-busy` switches the cursor to progress and spins a 1em ring.
- **Transitions:** background and border only, 120ms ease. Reduced motion removes them and slows the spinner to 2.4s.

### Fields

- **Style:** white, 1px `#6b7a72` stroke, 12px radius, 44px minimum height, 16px text.
- **Invalid:** the stroke becomes 2px `#9b2c1b`; the message sits below in 14px 600 of the same colour.
- **Hint:** 14px muted slate under the label; the label itself is 600.
- **Disabled:** disabled fill and text, `cursor: not-allowed`.

### Cards and containers

- **Corners:** 16px. **Background:** white on cool paper. **Border:** 1px hairline. **Shadow:** none. **Padding:** 14px on the diner surface, 16px in the staff console.
- **Toned cards** (order status, notices) tint the whole surface with a status `-bg` and take a 1px border from the same family. Never a thick side border.

### The category rail

A mint-wash column that scrolls independently. Items are 10px-radius buttons, at least 52px tall, with the category name at 13px and its item count at 12px muted. The current item turns white with green 700 text and gains a 4px mango marker at its left edge - a vertical tab indicator, which is why this one stripe exists in a system that otherwise refuses side borders.

### The dish row

Copy column and fixed photo column, 8px vertical padding, a hairline underneath. The name is the row's tap target; the description clamps to two lines; the price sits at the bottom of the copy column. The photo is a 12px-radius square with the quantity badge pinned top-left in mango and a 44px green control hanging off its bottom-right corner - plus when the dish is not in the order, a stepper once it is.

### The cart dock

The mango ticket. A 40px green cart tile with a red count badge, the label and total stacked beside it (12px muted over 19px 800 tabular), and an ink-coloured button on the right. It is pinned below the dish list and padded by the bottom safe area, so it is the one thing always in thumb reach.

### Bottom sheets

Native `<dialog>`, full width to 560px, 90dvh maximum, 20px top corners, entering with a 180ms rise and fade that reduced motion removes. Header with title and a 44px close button, a scrolling body, and a `flex: none` footer on cool paper holding the commitment action.

### Order timeline

A 24px marker column, 36px rows, 2px-stroke circles. Done steps fill bottle green with a white check; the current step fills mango and pulses at 1.6s; a failed step fills chili red. Muted text for pending, ink for done, 700 for current.

### Status badge

A pill at 13px 700 with a 14px icon, using a status pair. Shared across the staff console's order tables and the kitchen board.

## Do's and Don'ts

### Do:

- **Do** give every control `--qd-target-min` (44px) in both axes, and expand small marks with padding plus an equal negative margin rather than a bigger visible box.
- **Do** build vertical rhythm from the five diner steps (2 / 6 / 8 / 10 / 14px) or the shared 4 / 8 / 12 / 16px scale. A new one-off interval is a decision someone will have to undo.
- **Do** set every phone-focusable input to 16px.
- **Do** take status colour as a `-bg` + `-fg` pair, and tint a whole surface when a card must carry state.
- **Do** render money through the shared `Money` component so it stays tabular, prefixed and centavo-exact.
- **Do** pad fixed edges with `env(safe-area-inset-*)`.
- **Do** declare `minmax(0, 1fr)` on text-bearing grid tracks and `min-width: 0` on text containers.
- **Do** keep the diner header and dock outside the scroll region.

### Don't:

- **Don't** add a shadow to a resting surface, or a border and a shadow to the same one.
- **Don't** mark state with a thick coloured side border. Tint the surface inside a 1px border of the same family.
- **Don't** use `vw` units anywhere in the customer stylesheet.
- **Don't** spend mango on anything that is not the diner's order or an active marker.
- **Don't** introduce a second typeface, a gradient, or a glass effect; this world is one grotesque on flat paper.
- **Don't** let a photo or a chip set a row's height when the copy can; the dish row is content-driven and the photo column is sized to stay under it.
- **Don't** drop the restaurant name, table label or search from the diner header at any viewport, including sideways phones.
