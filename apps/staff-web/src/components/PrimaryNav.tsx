"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useMemo, useRef } from "react";
import { StaffNavIcon } from "./StaffMarks";
import { useNavigationCounts } from "./useNavigationCounts";

export interface NavItem {
  id: string;
  href: string;
  label: string;
}

export interface NavGroup {
  id: string;
  label: string;
  items: readonly NavItem[];
}

/** The console's primary navigation. The server decides which items a person gets; this only marks the current one. */
export function PrimaryNav({ groups }: Readonly<{ groups: readonly NavGroup[] }>) {
  const pathname = usePathname();
  const nav = useRef<HTMLElement>(null);
  const items = useMemo(() => groups.flatMap((group) => group.items), [groups]);
  const counts = useNavigationCounts(new Set(items.map((item) => item.id)));

  // On a narrow screen the strip scrolls sideways; keep the current area in view.
  useEffect(() => {
    nav.current?.querySelector("[aria-current=page]")?.scrollIntoView?.({ block: "nearest", inline: "center" });
  }, [pathname]);

  return (
    <nav className="qs-nav" aria-label="Primary" ref={nav}>
      {groups.map((group) => {
        const headingId = `qs-nav-group-${group.id}`;
        return (
          <div className="qs-nav__group" key={group.id}>
            {/* The heading names the list for assistive technology; the rail shows it, the narrow strip hides it. */}
            <p className="qs-nav__group-title" id={headingId}>
              {group.label}
            </p>
            <ul className="qs-nav__list" aria-labelledby={headingId}>
              {group.items.map((item) => {
                const current = pathname === item.href || pathname.startsWith(`${item.href}/`);
                const count = item.id === "orders" || item.id === "discounts" || item.id === "kitchen" ? counts[item.id] : undefined;
                const countLabel = item.id === "orders"
                  ? `${count} new ${count === 1 ? "order" : "orders"}`
                  : item.id === "discounts"
                    ? `${count} pending discount ${count === 1 ? "claim" : "claims"}`
                    : `${count} kitchen ${count === 1 ? "order" : "orders"}`;
                return (
                  <li key={item.id}>
                    <Link className="qs-nav__link qd-focusable" href={item.href} aria-current={current ? "page" : undefined}>
                      <StaffNavIcon id={item.id} />
                      <span className="qs-nav__label">{item.label}</span>
                      {count !== undefined && count > 0 ? (
                        <span className="qs-nav__badge" aria-label={countLabel}>{count > 99 ? "99+" : count}</span>
                      ) : null}
                    </Link>
                  </li>
                );
              })}
            </ul>
          </div>
        );
      })}
    </nav>
  );
}
