"use client";

import { usePathname, useRouter } from "next/navigation";
import { useEffect } from "react";

/** Keys that open the Help Center from anywhere in the console. */
const KEYS: ReadonlySet<string> = new Set(["?", "/"]);

/** Whether this key press belongs to a field the person is typing in, where "/" is just a slash. */
function typing(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  if (target.isContentEditable) return true;
  const tag = target.tagName;
  return tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT";
}

/**
 * Opens `/help` on `?` or `/`. It renders nothing: it exists so every protected page carries the shortcut
 * without each one having to remember it.
 */
export function HelpShortcut() {
  const router = useRouter();
  const pathname = usePathname();

  useEffect(() => {
    function open(event: KeyboardEvent) {
      if (!KEYS.has(event.key) || event.ctrlKey || event.metaKey || event.altKey) return;
      if (typing(event.target)) return;
      // Already here: let "/" reach the search box rather than navigating to the page it is on.
      if (pathname === "/help" || pathname.startsWith("/help/")) return;
      event.preventDefault();
      router.push("/help");
    }
    document.addEventListener("keydown", open);
    return () => document.removeEventListener("keydown", open);
  }, [pathname, router]);

  return null;
}
