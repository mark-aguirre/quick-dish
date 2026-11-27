"use client";

import { Maximize2, Minimize2 } from "lucide-react";
import { useSyncExternalStore } from "react";

type FullscreenState = "unsupported" | "windowed" | "fullscreen";

function getFullscreenState(): FullscreenState {
  const root = document.documentElement;
  if (typeof root.requestFullscreen !== "function" || typeof document.exitFullscreen !== "function") {
    return "unsupported";
  }
  return document.fullscreenElement ? "fullscreen" : "windowed";
}

function subscribeToFullscreen(onChange: () => void) {
  document.addEventListener("fullscreenchange", onChange);
  return () => document.removeEventListener("fullscreenchange", onChange);
}

/** Lets staff enter or leave browser fullscreen from the shared console shell. */
export function FullscreenToggle() {
  const state = useSyncExternalStore(subscribeToFullscreen, getFullscreenState, () => "unsupported");

  if (state === "unsupported") return null;

  const isFullscreen = state === "fullscreen";
  const label = isFullscreen ? "Exit full screen" : "Enter full screen";
  const Icon = isFullscreen ? Minimize2 : Maximize2;

  async function toggleFullscreen() {
    try {
      if (isFullscreen) await document.exitFullscreen();
      else await document.documentElement.requestFullscreen();
    } catch {
      // The browser owns fullscreen permission. Keep the current state when it refuses the request.
    }
  }

  return (
    <button
      type="button"
      className="qs-fullscreen-toggle qd-focusable"
      aria-label={label}
      title={label}
      onClick={() => void toggleFullscreen()}
    >
      <Icon size={20} strokeWidth={2} aria-hidden="true" focusable="false" />
    </button>
  );
}
