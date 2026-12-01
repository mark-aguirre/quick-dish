import { orderProgressStatus, TIMELINE_STEPS } from "./order-model";
import type { OrderStatusName, PublicOrder } from "./order-schema";

interface OrderTimelineProps {
  status: OrderStatusName;
  timeline: PublicOrder["timeline"];
}

const MANILA_TIME = new Intl.DateTimeFormat("en-PH", { hour: "numeric", minute: "2-digit", timeZone: "Asia/Manila" });

type StepState = "done" | "current" | "failed" | "upcoming";

function formatTime(iso: string): string | undefined {
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? undefined : MANILA_TIME.format(date);
}

function latestTimelineEntry(status: OrderStatusName, timeline: PublicOrder["timeline"]) {
  for (let index = timeline.length - 1; index >= 0; index--) {
    const entry = timeline[index];
    if (entry && orderProgressStatus(entry.status) === status) return entry;
  }
  return undefined;
}

const STATE_TEXT: Record<StepState, string> = {
  done: ", done",
  current: ", current step",
  failed: ", didn’t go through",
  upcoming: ", to come",
};

/**
 * Where the order is on its way to the table. State is spoken as text and drawn as a shape, never by colour
 * alone, and exactly one step carries `aria-current`.
 */
export function OrderTimeline({ status, timeline }: OrderTimelineProps) {
  const failed = status === "PAYMENT_FAILED";
  const progressStatus = orderProgressStatus(status);
  const currentIndex = failed ? 0 : TIMELINE_STEPS.findIndex((step) => step.status === progressStatus);
  return (
    <ol className="cm-timeline" aria-label="Order progress">
      {TIMELINE_STEPS.map((step, index) => {
        const state: StepState = index < currentIndex ? "done" : index === currentIndex ? (failed ? "failed" : "current") : "upcoming";
        const entry = index === 0 ? undefined : latestTimelineEntry(step.status, timeline);
        const time = entry && state !== "upcoming" ? formatTime(entry.at) : undefined;
        return (
          <li key={step.status} className={`cm-timeline__step cm-timeline__step--${state}`} aria-current={state === "current" || state === "failed" ? "step" : undefined}>
            <span className="cm-timeline__marker" aria-hidden="true">
              {state === "done" ? "✓" : state === "failed" ? "!" : ""}
            </span>
            <span className="cm-timeline__label">{step.label}</span>
            <span className="qd-sr-only">{STATE_TEXT[state]}</span>
            {time ? (
              <time className="cm-timeline__time" dateTime={entry?.at}>
                {time}
              </time>
            ) : null}
          </li>
        );
      })}
    </ol>
  );
}
