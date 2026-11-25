"use client";

import { useEffect, useState } from "react";

/**
 * True once a background check finds a newer menu than the one on screen. The check runs when the page
 * becomes visible again and asks the same-origin menu route with the menu's ETag, so an unchanged menu costs a 304.
 */
export function useMenuUpdate(scene: string, etag: string): boolean {
  const [updated, setUpdated] = useState(false);

  useEffect(() => {
    const controller = new AbortController();

    async function check() {
      if (document.visibilityState !== "visible") return;
      try {
        const response = await fetch(`/api/menu/${scene}`, { headers: { "If-None-Match": etag }, cache: "no-store", signal: controller.signal });
        if (response.status === 200 && response.headers.get("ETag") !== etag) setUpdated(true);
      } catch {
        // A failed background check is not worth interrupting the diner; the next check or a reload retries.
      }
    }

    document.addEventListener("visibilitychange", check);
    return () => {
      document.removeEventListener("visibilitychange", check);
      controller.abort();
    };
  }, [scene, etag]);

  return updated;
}
