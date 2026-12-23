"use client";

import { Button } from "@quickdish/ui";
import { useRouter } from "next/navigation";
import { useState } from "react";

const UNAVAILABLE = "The demo isn't available right now. Try again in a moment.";

/**
 * Starts the public read-only demo. It posts an empty body to this origin's `/api/auth/demo`, which signs in
 * with server-held values: no restaurant code, email or password is ever in the browser, and there is nothing
 * a caller could supply to choose a different account or tenant.
 *
 * The page only renders this when the server says the demo is configured. A `404` means it was turned off
 * between the render and the click, so the button removes itself rather than offering a control that cannot work.
 */
export function ExploreDemoButton() {
  const router = useRouter();
  const [starting, setStarting] = useState(false);
  const [gone, setGone] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);

  async function start() {
    if (starting) return;
    setFailure(null);
    setStarting(true);
    try {
      const response = await fetch("/api/auth/demo", { method: "POST", credentials: "same-origin" });
      if (response.status === 404) {
        setGone(true);
        return;
      }
      if (!response.ok) {
        setFailure(UNAVAILABLE);
        setStarting(false);
        return;
      }
      router.replace("/");
      router.refresh();
    } catch {
      setFailure(UNAVAILABLE);
      setStarting(false);
    }
  }

  if (gone) return null;

  return (
    <div className="qs-demo-start">
      <p className="qs-demo-start__divider" aria-hidden="true">
        <span>or</span>
      </p>
      {failure ? (
        <div className="qs-alert" role="alert">
          {failure}
        </div>
      ) : null}
      <Button variant="secondary" loading={starting} onClick={() => void start()}>
        {starting ? "Opening the demo" : "Explore demo"}
      </Button>
      <p className="qs-demo-start__note">Sign in to a sample restaurant and look around. You can read everything and change nothing.</p>
    </div>
  );
}
