"use client";

import { Eye } from "lucide-react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";

/**
 * The strip every demo screen carries: what this session is, a way out of it, and the way to a real account.
 * It sits at the top of the main region and sticks there, so the fact that nothing can be changed is never
 * more than a glance away.
 *
 * Signing out uses the same same-origin route the account menu does. `/api/auth/logout` is public and carries
 * its token in the body, so it is not one of the writes a demo session is refused.
 */
export function DemoBanner() {
  const router = useRouter();
  const [signingOut, setSigningOut] = useState(false);
  const [failed, setFailed] = useState(false);

  async function signOut() {
    setSigningOut(true);
    setFailed(false);
    try {
      const response = await fetch("/api/auth/logout", { method: "POST", credentials: "same-origin" });
      if (!response.ok) throw new Error("sign-out refused");
      router.replace("/login");
      router.refresh();
    } catch {
      setFailed(true);
      setSigningOut(false);
    }
  }

  return (
    <div className="qs-demo-banner">
      <p className="qs-demo-banner__copy">
        <Eye className="qs-demo-banner__icon" size={18} strokeWidth={2.2} aria-hidden="true" focusable="false" />
        <span>
          <strong className="qs-demo-banner__title">Demo (read-only)</strong>
          <span className="qs-demo-banner__detail">You&apos;re exploring QuickDish with sample data. Nothing you do here is saved.</span>
        </span>
      </p>
      <div className="qs-demo-banner__actions">
        <Link className="qs-demo-banner__link qd-focusable" href="/signup">
          Create a restaurant account
        </Link>
        <button type="button" className="qs-demo-banner__signout qd-focusable" disabled={signingOut} aria-busy={signingOut} onClick={() => void signOut()}>
          {signingOut ? "Signing out" : "Sign out"}
        </button>
      </div>
      {failed ? (
        <p className="qs-demo-banner__error" role="alert">
          Couldn&apos;t sign out. Check your connection and try again.
        </p>
      ) : null}
    </div>
  );
}
