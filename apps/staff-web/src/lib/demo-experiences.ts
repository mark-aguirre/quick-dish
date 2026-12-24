/**
 * Which demo a visitor chose on the sign-in page. One experience is one server-configured account; the browser
 * only ever knows which of three same-origin paths to post to.
 *
 * It lives apart from `staff-demo.ts`, which resolves those accounts, because the chooser is a client component
 * and must not name a module that holds the demo passwords — not even for a type, since a type import is still
 * a specifier the bundler resolves and the server boundary check refuses.
 */
export type DemoExperience = "admin" | "cashier" | "kitchen";

/** The experiences in the order the sign-in page stacks them. */
export const DEMO_EXPERIENCES: readonly DemoExperience[] = ["admin", "cashier", "kitchen"];
