"use client";

import { Button } from "@quickdish/ui";
import { useRouter } from "next/navigation";
import { useState } from "react";
import type { DemoExperience } from "../lib/demo-experiences";

const UNAVAILABLE = "The demo isn't available right now. Try again in a moment.";

interface Choice {
  path: string;
  label: string;
  hint: string;
}

/** One entry per experience: its own route, its own label. The browser knows the path and nothing else. */
const CHOICES: Readonly<Record<DemoExperience, Choice>> = {
  admin: { path: "/api/auth/demo", label: "Admin dashboard", hint: "Explore menus, orders, reports, and settings." },
  cashier: { path: "/api/auth/demo/cashier", label: "Cashier terminal", hint: "Explore counter ordering and payment workflows." },
  kitchen: { path: "/api/auth/demo/kitchen", label: "Kitchen display", hint: "Explore incoming orders and food preparation." },
};

/**
 * Lets a visitor pick which read-only demo to open. Each choice posts an empty body to its own same-origin
 * route, which signs in with server-held values: no restaurant code, email or password is ever in the
 * browser, and there is nothing a caller could supply to choose a different account or tenant.
 *
 * The page only renders the experiences the server says are configured. A `404` means one was turned off
 * between the render and the click, so that choice removes itself — and the whole block goes when it was the
 * last one — rather than offering a control that cannot work.
 */
export function DemoChooser({ experiences }: Readonly<{ experiences: readonly DemoExperience[] }>) {
  const router = useRouter();
  const [offered, setOffered] = useState<readonly DemoExperience[]>(experiences);
  const [starting, setStarting] = useState<DemoExperience | null>(null);
  const [failure, setFailure] = useState<string | null>(null);

  async function start(experience: DemoExperience) {
    if (starting) return;
    setFailure(null);
    setStarting(experience);
    try {
      const response = await fetch(CHOICES[experience].path, { method: "POST", credentials: "same-origin" });
      if (response.status === 404) {
        setOffered((current) => current.filter((candidate) => candidate !== experience));
        setStarting(null);
        return;
      }
      if (!response.ok) {
        setFailure(UNAVAILABLE);
        setStarting(null);
        return;
      }
      router.replace("/");
      router.refresh();
    } catch {
      setFailure(UNAVAILABLE);
      setStarting(null);
    }
  }

  if (offered.length === 0) return null;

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
      {offered.map((experience) => {
        const choice = CHOICES[experience];
        return (
          <Button key={experience} className="qs-demo-start__choice" variant="secondary" loading={starting === experience} onClick={() => void start(experience)}>
            <span className="qs-demo-start__choice-label">{starting === experience ? "Opening the demo" : choice.label}</span>
            <span className="qs-demo-start__choice-hint">{choice.hint}</span>
          </Button>
        );
      })}
      <p className="qs-demo-start__note">Sign in to a sample restaurant and look around. You can read everything and change nothing.</p>
    </div>
  );
}
