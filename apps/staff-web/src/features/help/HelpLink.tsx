"use client";

import { CircleQuestionMark } from "lucide-react";
import Link from "next/link";
import { usePathname } from "next/navigation";

/**
 * The console's way in to the Help Center. It sits beside the account menu, which is the top bar on a narrow
 * screen and the bottom of the sidebar rail from 960px up, so one link serves both layouts.
 */
export function HelpLink() {
  const pathname = usePathname();
  const current = pathname === "/help" || pathname.startsWith("/help/");

  return (
    <Link className="qs-help qd-focusable" href="/help" aria-current={current ? "page" : undefined}>
      <CircleQuestionMark className="qs-help__icon" aria-hidden="true" />
      <span className="qs-help__label">Help</span>
      {/* The shortcut is shown to everyone but announced once, as part of the link's own name. */}
      <kbd className="qs-help__key" aria-hidden="true">?</kbd>
      <span className="qd-sr-only">Press question mark or slash to open help</span>
    </Link>
  );
}
