"use client";
import { useEffect, useState } from "react";
/**
 * Floating full-screen toggle for touch devices. Browsers only allow fullscreen from a user gesture, so it
 * cannot start on load. It stays hidden on desktops, when the Fullscreen API is missing (iPhone Safari), and
 * when the app is already installed and running standalone or fullscreen.
 */
export function FullscreenButton() {
  const [visible, setVisible] = useState(false);
  const [active, setActive] = useState(false);
  useEffect(() => {
    const touch = window.matchMedia("(pointer: coarse)").matches;
    const installed = window.matchMedia("(display-mode: standalone), (display-mode: fullscreen)").matches;
    setVisible(touch && !installed && document.fullscreenEnabled === true);
    const sync = () => setActive(document.fullscreenElement !== null);
    document.addEventListener("fullscreenchange", sync);
    return () => document.removeEventListener("fullscreenchange", sync);
  }, []);
  if (!visible) return null;
  async function toggle() {
    try {
      if (document.fullscreenElement) await document.exitFullscreen();
      else await document.documentElement.requestFullscreen({ navigationUI: "hide" });
    } catch {
      // The browser refused; the button stays as it was.
    }
  }
  const label = active ? "Exit full screen" : "Enter full screen";
  return (
    <button
      type="button"
      onClick={toggle}
      aria-label={label}
      title={label}
      style={{
        position: "fixed",
        right: 12,
        bottom: 12,
        zIndex: 60,
        width: 48,
        height: 48,
        display: "grid",
        placeItems: "center",
        borderRadius: 24,
        border: "1px solid rgba(0,0,0,0.15)",
        background: "#0d4b3a",
        color: "#fff",
        boxShadow: "0 2px 8px rgba(0,0,0,0.25)",
      }}
    >
      <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        {active ? <path d="M8 3v3a2 2 0 0 1-2 2H3m18 0h-3a2 2 0 0 1-2-2V3m0 18v-3a2 2 0 0 1 2-2h3M3 16h3a2 2 0 0 1 2 2v3" /> : <path d="M8 3H5a2 2 0 0 0-2 2v3m18 0V5a2 2 0 0 0-2-2h-3m0 18h3a2 2 0 0 0 2-2v-3M3 16v3a2 2 0 0 0 2 2h3" />}
      </svg>
    </button>
  );
}

