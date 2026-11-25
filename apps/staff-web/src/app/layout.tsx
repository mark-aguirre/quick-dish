import type { Metadata, Viewport } from "next";
import localFont from "next/font/local";
import type { ReactNode } from "react";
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
  title: { default: "QuickDish Staff", template: "%s | QuickDish Staff" },
  description: "QuickDish restaurant operations",
  applicationName: "QuickDish Staff",
  robots: { index: false, follow: false },
};

export const viewport: Viewport = {
  width: "device-width",
  initialScale: 1,
  themeColor: "#0d4b3a",
};

export default function RootLayout({ children }: Readonly<{ children: ReactNode }>) {
  return (
    <html lang="en" className={familjenGrotesk.variable}>
      <body>{children}</body>
    </html>
  );
}