"use client";

import { createContext, useContext } from "react";
import type { ReactNode } from "react";
import { DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";

export { DEMO_READ_ONLY_MESSAGE };

/** The short reason on a control a demo session cannot use, shown as its tooltip and read by `aria-describedby`. */
export const DEMO_CONTROL_TITLE = "Not available in the demo";

const DemoContext = createContext(false);

/**
 * Marks the tree as a read-only demo session. The protected layout reads the role from the verified session
 * cookie and wraps everything in it, so the many client components that render a write control can ask
 * {@link useIsDemo} instead of each feature prop-drilling a flag from its page.
 *
 * This is presentation only. A demo session is refused every write by the API, by HTTP method and before
 * authorization, and again by the BFF proxy; nothing here is a security boundary.
 */
export function DemoProvider({ isDemo, children }: Readonly<{ isDemo: boolean; children: ReactNode }>) {
  return <DemoContext value={isDemo}>{children}</DemoContext>;
}

/** True inside a read-only demo session. False everywhere else, including outside a provider. */
export function useIsDemo(): boolean {
  return useContext(DemoContext);
}

/**
 * The props a write control carries in a demo session: disabled, with the reason as its tooltip. Controls stay
 * visible rather than disappearing — a visitor asked to see every feature should see that "Add product" exists
 * and why it is out of reach. Returns nothing outside the demo, so a call site reads
 * `<Button {...demoControlProps(isDemo)}>` and keeps its own `disabled` logic.
 */
export function demoControlProps(isDemo: boolean): { disabled: true; title: string } | Record<string, never> {
  return isDemo ? { disabled: true, title: DEMO_CONTROL_TITLE } : {};
}

/** The same, for a control a feature disables through a hook rather than spreading props. */
export function useDemoControlProps(): { disabled: true; title: string } | Record<string, never> {
  return demoControlProps(useIsDemo());
}
