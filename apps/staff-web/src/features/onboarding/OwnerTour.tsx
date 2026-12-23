"use client";

import { Button } from "@quickdish/ui";
import { useEffect, useId, useRef, useState, useSyncExternalStore } from "react";
import type { StaffRole } from "../../lib/staff-access";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { OWNER_TOUR_STEPS, REPLAY_TOUR_EVENT, isOwner, markTourSeen, readTourSeen, subscribeTour } from "./owner-tour";

/** The first-login tour for restaurant owners. Renders nothing for any other role. */
export function OwnerTour({ userId, roles }: Readonly<{ userId: string; roles: readonly StaffRole[] }>) {
  const owner = isOwner(roles);
  const titleId = useId();
  const title = useRef<HTMLHeadingElement>(null);
  const seen = useSyncExternalStore(subscribeTour, () => readTourSeen(userId), () => true);
  const [replaying, setReplaying] = useState(false);
  const [step, setStep] = useState(0);
  const open = owner && (!seen || replaying);

  useEffect(() => {
    if (!owner) return;
    function replay() {
      setStep(0);
      setReplaying(true);
    }
    window.addEventListener(REPLAY_TOUR_EVENT, replay);
    return () => window.removeEventListener(REPLAY_TOUR_EVENT, replay);
  }, [owner]);

  useEffect(() => {
    if (open) title.current?.focus();
  }, [open, step]);

  if (!open) return null;

  const last = step === OWNER_TOUR_STEPS.length - 1;
  const current = OWNER_TOUR_STEPS[step];

  function finish() {
    markTourSeen(userId);
    setReplaying(false);
    setStep(0);
  }

  return (
    <AccessibleDialog labelledBy={titleId} onClose={finish} className="qa-tour">
      <div className="qa-tour__step" aria-live="polite">
        <p className="qa-tour__progress">
          Step {step + 1} of {OWNER_TOUR_STEPS.length}
        </p>
        <h2 id={titleId} ref={title} tabIndex={-1} data-dialog-initial-focus className="qa-tour__title">
          {current.title}
        </h2>
        <p className="qa-tour__body">{current.body}</p>
      </div>
      <div className="qa-tour__actions">
        {last ? null : (
          <button type="button" className="qa-tour__skip qd-focusable" onClick={finish}>
            Skip tour
          </button>
        )}
        <Button variant="secondary" disabled={step === 0} onClick={() => setStep(step - 1)}>
          Back
        </Button>
        {last ? <Button onClick={finish}>Done</Button> : <Button onClick={() => setStep(step + 1)}>Next</Button>}
      </div>
    </AccessibleDialog>
  );
}
