"use client";

import { useRouter } from "next/navigation";
import { useEffect, useId, useRef, useState } from "react";
import type { FocusEvent, KeyboardEvent } from "react";
import { STAFF_ROLE_LABELS } from "../../lib/staff-access";
import type { StaffRole } from "../../lib/staff-access";
import { TileIcon } from "./TileIcon";

/**
 * The role button in the launcher's top bar: the role it is signed in as, with the person, restaurant code and
 * the sign-out action on demand. The console's account menu does the same job in the sidebar the launcher leaves out.
 */
export function RoleMenu({ role, displayName, email, restaurantSlug }: Readonly<{ role: StaffRole; displayName: string; email: string; restaurantSlug: string }>) {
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
    <div className="qh-role" ref={container} onKeyDown={closeOnEscape} onBlur={closeWhenFocusLeaves}>
      <button ref={trigger} type="button" className="qh-role__trigger qd-focusable" aria-label={`${STAFF_ROLE_LABELS[role]} menu for ${displayName}`} aria-expanded={open} aria-controls={open ? panelId : undefined} onClick={() => setOpen((value) => !value)}>
        <TileIcon name="cashier" size={24} />
        <span>{STAFF_ROLE_LABELS[role]}</span>
        <svg className="qh-role__chevron" viewBox="0 0 24 24" aria-hidden="true" focusable="false">
          <path d="m6 9 6 6 6-6" fill="none" stroke="currentColor" strokeWidth="2.4" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      </button>
      {open ? (
        <div id={panelId} role="group" aria-label="Account" className="qh-role__panel">
          <p className="qh-role__name">{displayName}</p>
          <dl className="qh-role__details">
            <dt>Email</dt>
            <dd>{email}</dd>
            <dt>Restaurant code</dt>
            <dd>{restaurantSlug}</dd>
          </dl>
          {failed ? (
            <p className="qh-lock__error" role="alert">
              Couldn&apos;t sign out. Check your connection and try again.
            </p>
          ) : null}
          <button type="button" className="qh-lock__button qd-focusable" disabled={signingOut} aria-busy={signingOut} onClick={() => void signOut()}>
            {signingOut ? "Signing out" : "Sign out"}
          </button>
        </div>
      ) : null}
    </div>
  );
}
