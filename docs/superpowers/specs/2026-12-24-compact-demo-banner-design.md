# Compact demo banner design

## Intent
Reduce the demo notice’s vertical footprint so staff can focus on the workspace while the read-only state and exit paths remain visible.

## Goals
- Replace the large multi-line notice with a slim status bar.
- Keep “Demo mode” and “Read-only” visible on every demo screen.
- Keep Create account and Sign out available with accessible touch targets.
- Preserve the existing sticky behavior, sign-out flow, error state, and responsive layout.

## Non-goals
- Change demo permissions, routes, authentication, or server behavior.
- Change the demo chooser on the sign-in page.
- Make the status dismissible.

## Approach
Use the existing `DemoBanner` and placement, but reduce its content to one concise line and restyle it as a compact strip. This is safer and more consistent than moving demo status into each page header, and more visible than replacing it with a dismissible toast or floating bubble.

On normal widths the strip shows: eye icon, “Demo mode”, a small “Read-only” status, then compact Create account and Sign out links. At narrow widths the status remains visible while the actions wrap into a second compact row. Sign-out failures may expand the strip temporarily to show the existing alert.

## Constraints
- Keep controls at least 44px high.
- Retain visible keyboard focus and WCAG 2.2 AA contrast.
- Do not touch the user’s unrelated order-entry changes.
