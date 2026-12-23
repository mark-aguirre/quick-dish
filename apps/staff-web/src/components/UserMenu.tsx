"use client";

import { Button } from "@quickdish/ui";
import { Settings } from "lucide-react";
import { useRouter } from "next/navigation";
import { useEffect, useId, useRef, useState } from "react";
import type { FocusEvent, KeyboardEvent } from "react";
import { REPLAY_TOUR_EVENT } from "../features/onboarding/owner-tour";
import { STAFF_ROLE_LABELS } from "../lib/staff-access";
import type { StaffRole } from "../lib/staff-access";

export interface UserMenuProps {
  displayName: string;
  email: string;
  roles: readonly StaffRole[];
  restaurantSlug: string;
}

function initials(name: string): string {
  return name
    .split(/\s+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((part) => part.charAt(0).toUpperCase())
    .join("");
}

/** The signed-in person's name, with their email, role and restaurant code and the sign-out action on demand. */
export function UserMenu({ displayName, email, roles, restaurantSlug }: Readonly<UserMenuProps>) {
  const router = useRouter();
  const panelId = useId();
  const container = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const [open, setOpen] = useState(false);
  const [signingOut, setSigningOut] = useState(false);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    if (!open) return;
    function closeOnOutsidePointer(event: PointerEvent) {
      if (event.target instanceof Node && !container.current?.contains(event.target)) setOpen(false);
    }
    document.addEventListener("pointerdown", closeOnOutsidePointer);
    return () => document.removeEventListener("pointerdown", closeOnOutsidePointer);
  }, [open]);

  function closeOnEscape(event: KeyboardEvent) {
    if (event.key !== "Escape") return;
    setOpen(false);
    trigger.current?.focus();
  }

  function closeWhenFocusLeaves(event: FocusEvent) {
    const next = event.relatedTarget;
    if (next instanceof Node && !event.currentTarget.contains(next)) setOpen(false);
  }

  function replayTour() {
    setOpen(false);
    window.dispatchEvent(new CustomEvent(REPLAY_TOUR_EVENT));
  }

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
    <div className="qs-user" ref={container} onKeyDown={closeOnEscape} onBlur={closeWhenFocusLeaves}>
      <button ref={trigger} type="button" className="qs-user__trigger qd-focusable" aria-label={`Open settings for ${displayName}`} aria-expanded={open} aria-controls={open ? panelId : undefined} onClick={() => setOpen((value) => !value)}>
        <span className="qs-user__avatar" aria-hidden="true">
          {initials(displayName)}
        </span>
        <span className="qs-user__name">{displayName}</span>
        <Settings className="qs-user__settings-icon" aria-hidden="true" />
        <svg className="qs-user__chevron" viewBox="0 0 24 24" aria-hidden="true" focusable="false">
          <path d="m6 9 6 6 6-6" fill="none" stroke="currentColor" strokeWidth="2.4" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      </button>
      {open ? (
        <div id={panelId} role="group" aria-label="Account" className="qs-user__panel">
          <p className="qs-user__panel-name">{displayName}</p>
          <dl className="qs-user__details">
            <dt>Email</dt>
            <dd>{email}</dd>
            <dt>Role</dt>
            <dd>{roles.map((role) => STAFF_ROLE_LABELS[role]).join(", ")}</dd>
            <dt>Restaurant code</dt>
            <dd>{restaurantSlug}</dd>
          </dl>
          {failed ? (
            <p className="qs-user__error" role="alert">
              Couldn&apos;t sign out. Check your connection and try again.
            </p>
          ) : null}
          {roles.includes("ADMIN") ? (
            <Button variant="secondary" onClick={replayTour}>
              Replay tour
            </Button>
          ) : null}
          <Button variant="secondary" loading={signingOut} onClick={signOut}>
            Sign out
          </Button>
        </div>
      ) : null}
    </div>
  );
}