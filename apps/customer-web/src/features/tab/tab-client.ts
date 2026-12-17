"use client";

import { z } from "zod";
import { ORDERING_PAUSED_TYPE, safePauseMessage } from "../../lib/ordering-paused";
import type { CheckoutRequest } from "../checkout/checkout-request";
import { tabRoundSchema, tabSchema, tabShareCheckoutStartSchema, tabSplitSchema } from "./tab-schema";
import type { Tab, TabRound, TabShareCheckoutStart, TabSplit } from "./tab-schema";
import type { CreateSplitRequest } from "./tab-request";

const sessionSchema = z.object({ tab: tabSchema });
const roundSchema = z.object({ round: tabRoundSchema, replayed: z.boolean() });

/**
 * Why a tab request was refused, in the words this app decides. `conflict` carries the problem slug, because
 * a settling tab, a closed tab and a sold-out dish each ask the diner for something different.
 */
export type TabFailureCode =
  | { failure: "conflict"; code: string }
  | { failure: "ordering-paused"; pausedMessage?: string }
  | { failure: "invalid" | "not-found" | "unprocessable" | "rate-limited" | "busy" | "unavailable" | "network" };

export type TabOutcome<T> = ({ ok: true } & T) | ({ ok: false } & TabFailureCode);

const PROBLEM_PREFIX = "urn:quickdish:problem:";

async function refusal(response: Response): Promise<TabFailureCode> {
  let type = "";
  let detail: string | null = null;
  try {
    const problem = (await response.json()) as { type?: unknown; detail?: unknown };
    if (typeof problem.type === "string") type = problem.type;
    if (typeof problem.detail === "string") detail = problem.detail;
  } catch {
    /* A refusal with no readable body still has its status. */
  }
  if (response.status === 423 && type === ORDERING_PAUSED_TYPE) {
    const pausedMessage = safePauseMessage(detail);
    return { failure: "ordering-paused", ...(pausedMessage === null ? {} : { pausedMessage }) };
  }
  if (response.status === 409) return { failure: "conflict", code: type.startsWith(PROBLEM_PREFIX) ? type.slice(PROBLEM_PREFIX.length) : "tab-conflict" };
  if (response.status === 400) return { failure: "invalid" };
  if (response.status === 404) return { failure: "not-found" };
  if (response.status === 422) return { failure: "unprocessable" };
  if (response.status === 429) return { failure: "rate-limited" };
  if (response.status === 503) return { failure: "busy" };
  return { failure: "unavailable" };
}

async function send<T>(path: string, init: RequestInit, schema: z.ZodType<T>, accepted: readonly number[]): Promise<TabOutcome<{ data: T }>> {
  let response: Response;
  try {
    response = await fetch(path, { ...init, cache: "no-store", credentials: "same-origin", headers: { Accept: "application/json", ...init.headers } });
  } catch {
    return { ok: false, failure: "network" };
  }
  if (!accepted.includes(response.status)) return { ok: false, ...(await refusal(response)) };
  try {
    const parsed = schema.safeParse(await response.json());
    if (parsed.success) return { ok: true, data: parsed.data };
  } catch {
    /* fixed unavailable result below */
  }
  return { ok: false, failure: "unavailable" };
}

const CONFLICT_MESSAGES: Readonly<Record<string, string>> = {
  "tab-settling": "Your table is settling the bill. Pay the shares, or cancel the split to order again.",
  "tab-closed": "This tab is closed. Scan the QR code again to start a new one.",
  "tab-not-open": "This tab is no longer open.",
  "tab-split-exists": "This bill is already split. Cancel the split to change it.",
  "tab-split-paid": "Someone already paid a share, so the split can't be changed.",
  "tab-share-not-payable": "This share can't be paid. Refresh to see where the tab stands.",
  "tab-overpayment": "This tab is already paid in full.",
  "product-sold-out": "One of these dishes just sold out. Change your round and send it again.",
};

/** The one sentence a diner reads for each refusal. Sentence case, active voice, no backend prose. */
export function tabFailureMessage(outcome: TabFailureCode): string {
  switch (outcome.failure) {
    case "conflict":
      return CONFLICT_MESSAGES[outcome.code] ?? "Your tab has changed. Refresh to see where it stands.";
    case "ordering-paused":
      return outcome.pausedMessage ?? "The restaurant has paused new orders. Ask a staff member for help.";
    case "invalid":
      return "Check your order and try again.";
    case "not-found":
      return "This tab was not found. Scan the QR code on your table again.";
    case "unprocessable":
      return "This split can't be priced as asked. Choose another way to split the bill.";
    case "rate-limited":
      return "Too many attempts. Try again shortly.";
    case "busy":
      return "Payment is busy. Try again shortly.";
    case "network":
      return "Check your connection and try again.";
    case "unavailable":
      return "Your tab is unavailable right now. Try again shortly.";
  }
}

const jsonBody = (body: unknown): RequestInit => ({ method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });

/** Opens this table's tab or joins the one already open. The token stays in an HttpOnly cookie. */
export async function joinTab(scene: string): Promise<TabOutcome<{ tab: Tab }>> {
  const outcome = await send(`/api/tab/${encodeURIComponent(scene)}`, { method: "POST" }, sessionSchema, [200]);
  return outcome.ok ? { ok: true, tab: outcome.data.tab } : outcome;
}

/** Sends one round to the kitchen. Nothing is paid here: the bill is settled as shares at the end. */
export async function sendRound(scene: string, tabId: string, order: CheckoutRequest): Promise<TabOutcome<{ round: TabRound }>> {
  const outcome = await send(`/api/tab/${encodeURIComponent(scene)}/rounds`, jsonBody({ tabId, order }), roundSchema, [200, 201]);
  return outcome.ok ? { ok: true, round: outcome.data.round } : outcome;
}

export async function readTab(tabId: string, signal?: AbortSignal): Promise<TabOutcome<{ tab: Tab }>> {
  const outcome = await send(`/api/tabs/${encodeURIComponent(tabId)}`, signal ? { signal } : {}, tabSchema, [200]);
  return outcome.ok ? { ok: true, tab: outcome.data } : outcome;
}

/** Splits the bill. The shares that come back are the server's own arithmetic, echoed to the diners. */
export async function requestSplit(tabId: string, body: CreateSplitRequest): Promise<TabOutcome<{ split: TabSplit }>> {
  const outcome = await send(`/api/tabs/${encodeURIComponent(tabId)}/splits`, jsonBody(body), tabSplitSchema, [200, 201]);
  return outcome.ok ? { ok: true, split: outcome.data } : outcome;
}

/** Cancels the plan so the table can order again. Refused once anybody has started paying. */
export async function requestCancelSplit(tabId: string, splitId: string): Promise<TabOutcome<{ cancelled?: true }>> {
  let response: Response;
  try {
    response = await fetch(`/api/tabs/${encodeURIComponent(tabId)}/splits/${encodeURIComponent(splitId)}/cancel`, {
      method: "POST", cache: "no-store", credentials: "same-origin", headers: { Accept: "application/json" },
    });
  } catch {
    return { ok: false, failure: "network" };
  }
  return response.status === 204 ? { ok: true } : { ok: false, ...(await refusal(response)) };
}

/** Opens the hosted checkout for one share. */
export async function startShare(tabId: string, shareId: string): Promise<TabOutcome<{ checkout: TabShareCheckoutStart }>> {
  const outcome = await send(`/api/tabs/${encodeURIComponent(tabId)}/shares/${encodeURIComponent(shareId)}/payment`, { method: "POST" }, tabShareCheckoutStartSchema, [200]);
  return outcome.ok ? { ok: true, checkout: outcome.data } : outcome;
}
