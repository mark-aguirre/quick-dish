"use client";
import { Maximize2, Minimize2 } from "lucide-react";
import { useEffect, useState } from "react";
/**
 * Floating full-screen toggle for touch devices. Browsers only allow fullscreen from a user gesture, so it
 * cannot start on load. It stays hidden on desktops, when the Fullscreen API is missing (iPhone Safari), and
 * when the app is already installed and running standalone or fullscreen.
 *
 * Hidden on the order-entry page at <900px because that page has its own fullscreen button in the header bar.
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
      className="qd-fullscreen-fab"
      onClick={toggle}
      aria-label={label}
      title={label}
    >
      {active ? <Minimize2 size={22} aria-hidden /> : <Maximize2 size={22} aria-hidden />}
    </button>
  );
}
