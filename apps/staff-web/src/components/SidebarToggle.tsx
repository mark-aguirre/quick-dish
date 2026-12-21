"use client";
import { useEffect, useState } from "react";
const STORAGE_KEY = "quickdish.staff.sidebar-collapsed";
/**
 * Hides or shows the sidebar from 960px up. The choice is kept in this browser and applied as a data attribute on
 * the shell, so the stylesheet decides what collapsing looks like. Below 960px the navigation is a top strip and
 * the button is not shown.
 */
export function SidebarToggle() {
  const [collapsed, setCollapsed] = useState(false);
  useEffect(() => {
    try {
      setCollapsed(window.localStorage.getItem(STORAGE_KEY) === "1");
    } catch {
      // Storage can be blocked; the sidebar then simply starts open on each visit.
    }
  }, []);
  useEffect(() => {
    document.querySelector(".qs-shell")?.toggleAttribute("data-sidebar-collapsed", collapsed);
  }, [collapsed]);
  function toggle() {
    const next = !collapsed;
    setCollapsed(next);
    try {
      window.localStorage.setItem(STORAGE_KEY, next ? "1" : "0");
    } catch {
      // Ignore blocked storage.
    }
  }
  return (
    <button
      type="button"
      className="qs-sidebar-toggle qd-focusable"
      aria-expanded={!collapsed}
      aria-controls="qs-sidebar"
      aria-label={collapsed ? "Show menu" : "Hide menu"}
      title={collapsed ? "Show menu" : "Hide menu"}
      onClick={toggle}
    >
      <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <rect x="3" y="4" width="18" height="16" rx="2" />
        <path d="M9 4v16" />
        {collapsed ? <path d="m14 9 3 3-3 3" /> : <path d="m17 9-3 3 3 3" />}
      </svg>
    </button>
  );
}
