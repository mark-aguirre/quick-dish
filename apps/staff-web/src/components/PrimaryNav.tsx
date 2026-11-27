"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useRef } from "react";
import { StaffNavIcon } from "./StaffMarks";

export interface NavItem {
  id: string;
  href: string;
  label: string;
}

/** The console's primary navigation. The server decides which items a person gets; this only marks the current one. */
export function PrimaryNav({ items }: Readonly<{ items: readonly NavItem[] }>) {
  const pathname = usePathname();
  const list = useRef<HTMLUListElement>(null);

  // On a narrow screen the strip scrolls sideways; keep the current area in view.
  useEffect(() => {
    list.current?.querySelector("[aria-current=page]")?.scrollIntoView?.({ block: "nearest", inline: "center" });
  }, [pathname]);

  return (
    <nav className="qs-nav" aria-label="Primary">
      <ul className="qs-nav__list" ref={list}>
        {items.map((item) => {
          const current = pathname === item.href || pathname.startsWith(`${item.href}/`);
          return (
            <li key={item.id}>
              <Link className="qs-nav__link qd-focusable" href={item.href} aria-current={current ? "page" : undefined}>
                <StaffNavIcon id={item.id} />
                <span>{item.label}</span>
              </Link>
            </li>
          );
        })}
      </ul>
    </nav>
  );
}