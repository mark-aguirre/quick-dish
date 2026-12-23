import type { Metadata, Viewport } from "next";
import localFont from "next/font/local";
import type { ReactNode } from "react";
import { FullscreenButton } from "../components/FullscreenButton";
import "./globals.css";

// Familjen Grotesk (SIL OFL) served from the app itself, so the font never depends on a third-party host.
const familjenGrotesk = localFont({
  src: [
    { path: "./fonts/familjen-400.ttf", weight: "400", style: "normal" },
    { path: "./fonts/familjen-500.ttf", weight: "500", style: "normal" },
    { path: "./fonts/familjen-600.ttf", weight: "600", style: "normal" },
    { path: "./fonts/familjen-700.ttf", weight: "700", style: "normal" },
  ],
  variable: "--font-familjen-grotesk",
  display: "swap",
});

export const metadata: Metadata = {
  title: { default: "QuickDish", template: "%s | QuickDish" },
  description: "Order and pay from your table.",
  applicationName: "QuickDish",
  icons: { icon: "/icons/icon-192.png", apple: "/icons/apple-touch-icon.png" },
  appleWebApp: { capable: true, title: "QuickDish", statusBarStyle: "black-translucent" },
};

export const viewport: Viewport = {
  width: "device-width",
  initialScale: 1,
  viewportFit: "cover",
  themeColor: "#0d4b3a",
};

export default function RootLayout({ children }: Readonly<{ children: ReactNode }>) {
  return (
    <html lang="en" className={familjenGrotesk.variable}>
      <body>
        {children}
        <FullscreenButton />
      </body>
    </html>
  );
}

