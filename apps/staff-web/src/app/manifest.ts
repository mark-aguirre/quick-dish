import type { MetadataRoute } from "next";
/** Installed from the home screen, the staff console opens without browser chrome. No service worker. */
export default function manifest(): MetadataRoute.Manifest {
  return {
    name: "QuickDish Staff",
    short_name: "QuickDish",
    start_url: "/",
    scope: "/",
    display: "fullscreen",
    display_override: ["fullscreen", "standalone"],
    background_color: "#f7faf8",
    theme_color: "#07594A",
    icons: [
      { src: "/icons/icon-192.png", sizes: "192x192", type: "image/png", purpose: "any" },
      { src: "/icons/icon-512.png", sizes: "512x512", type: "image/png", purpose: "any" },
      { src: "/icons/icon-maskable-512.png", sizes: "512x512", type: "image/png", purpose: "maskable" },
    ],
  };
}
