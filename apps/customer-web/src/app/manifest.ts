import type { MetadataRoute } from "next";

/** Installable app identity only. There is deliberately no service worker: menus and payments are never cached offline. */
export default function manifest(): MetadataRoute.Manifest {
  return {
    name: "QuickDish",
    short_name: "QuickDish",
    description: "Scan, order and pay from your table.",
    start_url: "/",
    scope: "/",
    display: "fullscreen",
    display_override: ["fullscreen", "standalone"],
    orientation: "portrait",
    background_color: "#f7faf8",
    theme_color: "#0d4b3a",
    icons: [
      { src: "/icons/icon-192.png", sizes: "192x192", type: "image/png", purpose: "any" },
      { src: "/icons/icon-512.png", sizes: "512x512", type: "image/png", purpose: "any" },
      { src: "/icons/icon-maskable-512.png", sizes: "512x512", type: "image/png", purpose: "maskable" },
    ],
  };
}

