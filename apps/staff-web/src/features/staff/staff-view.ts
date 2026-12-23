import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";
import type { components } from "@quickdish/api-client";
import { STAFF_ROLE_LABELS } from "../../lib/staff-access";
import type { StaffRole } from "../../lib/staff-access";

export type StaffMember = components["schemas"]["StaffMember"];
export type StaffMemberStatus = components["schemas"]["StaffMemberStatus"];

/** What a row offers. Which of these are available depends on the member's status and on who is signed in. */
export type StaffAction = "resend" | "roles" | "reset" | "deactivate" | "reactivate";

export const ROLE_OPTIONS: ReadonlyArray<{ role: StaffRole; label: string; hint: string }> = [
  { role: "ADMIN", label: STAFF_ROLE_LABELS.ADMIN, hint: "the whole console, including staff and settings" },
  { role: "MANAGER", label: STAFF_ROLE_LABELS.MANAGER, hint: "the floor, the menu and the reports, and approves a cashier's refunds" },
  { role: "CASHIER", label: STAFF_ROLE_LABELS.CASHIER, hint: "the counter: orders, tabs and discount claims" },
  { role: "KITCHEN", label: STAFF_ROLE_LABELS.KITCHEN, hint: "the order board only" },
];

export function roleLabels(roles: readonly StaffRole[]): string[] {
  return ROLE_OPTIONS.filter((option) => roles.includes(option.role)).map((option) => option.label);
}

/** Which actions a member's status allows at all, before the two self-lockout rules are applied. */
export function actionsFor(status: StaffMemberStatus): StaffAction[] {
  switch (status) {
    case "INVITED":
      return ["resend", "roles", "deactivate"];
    case "ACTIVE":
      return ["roles", "reset", "deactivate"];
    case "DEACTIVATED":
      return ["reactivate"];
  }
}

/** The signed-in person's own row. The server refuses a self-change, so the row says so before it is tried. */
export function isSelf(member: StaffMember, signedInId: string): boolean {
  return member.id === signedInId;
}

/** True when this member is the only administrator who can still sign in. */
export function isLastActiveAdmin(member: StaffMember, all: readonly StaffMember[]): boolean {
  if (member.status !== "ACTIVE" || !member.roles.includes("ADMIN")) return false;
  return all.filter((other) => other.status === "ACTIVE" && other.roles.includes("ADMIN")).length === 1;
}

/**
 * Why a row's access actions are unavailable, or `undefined` when they are available. The two reasons mirror the
 * rules the server enforces, so the refusal is explained before it happens and enforced regardless.
 */
export function accessBlockedReason(member: StaffMember, all: readonly StaffMember[], signedInId: string): string | undefined {
  if (isSelf(member, signedInId)) return "You can't change your own access";
  if (isLastActiveAdmin(member, all)) return "Your restaurant needs at least one active administrator";
  return undefined;
}

/** "Invited. The link expires on 14 March." Empty when nothing is pending. */
export function inviteDetail(member: StaffMember, now = new Date()): string | undefined {
  if (member.status !== "INVITED") return undefined;
  if (!member.inviteExpiresAt) return "Invited. The invite link has expired — resend it.";
  const expires = new Date(member.inviteExpiresAt);
  if (Number.isNaN(expires.getTime())) return "Invited.";
  if (expires.getTime() <= now.getTime()) return "Invited. The invite link has expired — resend it.";
  const date = expires.toLocaleDateString("en-PH", { day: "numeric", month: "long", timeZone: "Asia/Manila" });
  return `Invited. The link expires on ${date}.`;
}

/** What an administrator reads when a change is refused. Backend wording is never shown. */
export function refusalMessage(code: string | undefined, status: number): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "staff-email-taken":
      return "Someone with that email is already on your team.";
    case "staff-last-admin":
      return "Your restaurant needs at least one active administrator.";
    case "staff-self-change":
      return "You can't change your own access. Ask another administrator.";
    case "staff-invite-not-pending":
      return "That person has already set their password.";
    case "staff-member-deactivated":
      return "Reactivate this person before you send them a reset link.";
    default:
      break;
  }
  if (status === 400) return "Check the highlighted details and try again.";
  if (status === 403) return "Your account can't change your team.";
  if (status === 429) return "You've sent several messages to this person recently. Try again later.";
  return "We couldn't save that change. Try again.";
}

/** The browser rules for the invite form, matched again by the server because the API is reachable without us. */
export function inviteError(email: string, displayName: string, roles: readonly StaffRole[]): string | undefined {
  const trimmedEmail = email.trim();
  if (trimmedEmail === "") return "Enter an email address.";
  if (trimmedEmail.length > 254 || !/^[^\s@]+@[^\s@.]+(\.[^\s@.]+)+$/.test(trimmedEmail)) return "Enter a valid email address.";
  const trimmedName = displayName.trim();
  if (trimmedName === "") return "Enter a name.";
  if (trimmedName.length > 120) return "Keep the name to 120 characters.";
  if (roles.length === 0) return "Choose what they can open.";
  return undefined;
}
