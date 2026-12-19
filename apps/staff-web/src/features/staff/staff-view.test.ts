// @vitest-environment node
import { describe, expect, it } from "vitest";
import {
  ROLE_OPTIONS,
  accessBlockedReason,
  actionsFor,
  inviteDetail,
  inviteError,
  isLastActiveAdmin,
  isSelf,
  refusalMessage,
  roleLabels,
} from "./staff-view";
import type { StaffMember } from "./staff-view";

const SELF = "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10";

function member(overrides: Partial<StaffMember> = {}): StaffMember {
  return {
    id: "1c2d3e4f-0000-4000-8000-00000000abcd",
    email: "cook@casa-verde.test",
    displayName: "Ben Cruz",
    roles: ["KITCHEN"],
    status: "ACTIVE",
    inviteExpiresAt: null,
    createdAt: "2027-03-01T02:00:00Z",
    updatedAt: "2027-03-01T02:00:00Z",
    ...overrides,
  };
}

describe("role labels", () => {
  it("names the two roles in the order the console offers them", () => {
    expect(ROLE_OPTIONS.map((option) => option.role)).toEqual(["ADMIN", "MANAGER", "CASHIER", "KITCHEN"]);
    expect(roleLabels(["ADMIN"])).toEqual(["Administrator"]);
    expect(roleLabels(["KITCHEN"])).toEqual(["Kitchen staff"]);
    expect(roleLabels(["KITCHEN", "ADMIN"])).toEqual(["Administrator", "Kitchen staff"]);
    expect(roleLabels([])).toEqual([]);
  });
});

describe("which actions a status allows", () => {
  it("offers a waiting person a resend, a role change and a withdrawal", () => {
    expect(actionsFor("INVITED")).toEqual(["resend", "roles", "deactivate"]);
  });

  it("offers an active person a role change, a reset link and a deactivation", () => {
    expect(actionsFor("ACTIVE")).toEqual(["roles", "reset", "deactivate"]);
  });

  it("offers a removed person only their way back", () => {
    expect(actionsFor("DEACTIVATED")).toEqual(["reactivate"]);
  });

  it("never offers a reset link to someone who has no password yet", () => {
    for (const status of ["INVITED", "DEACTIVATED"] as const) {
      expect(actionsFor(status)).not.toContain("reset");
    }
  });
});

describe("the two self-lockout rules", () => {
  it("knows the signed-in person's own row", () => {
    expect(isSelf(member({ id: SELF }), SELF)).toBe(true);
    expect(isSelf(member(), SELF)).toBe(false);
  });

  it("calls someone the last active administrator only when nobody else can sign in as one", () => {
    const sole = member({ id: SELF, roles: ["ADMIN"] });
    const cook = member();

    expect(isLastActiveAdmin(sole, [sole, cook])).toBe(true);
    expect(isLastActiveAdmin(sole, [sole, member({ id: "other", roles: ["ADMIN"] })])).toBe(false);
    expect(isLastActiveAdmin(sole, [sole, member({ id: "other", roles: ["ADMIN"], status: "INVITED" })]))
      .toBe(true);
    expect(isLastActiveAdmin(sole, [sole, member({ id: "other", roles: ["ADMIN"], status: "DEACTIVATED" })]))
      .toBe(true);
    expect(isLastActiveAdmin(member({ roles: ["ADMIN"], status: "DEACTIVATED" }), [])).toBe(false);
    expect(isLastActiveAdmin(cook, [cook])).toBe(false);
  });

  it("explains why a row's access actions are unavailable, self first", () => {
    const sole = member({ id: SELF, roles: ["ADMIN"] });
    const colleague = member({ roles: ["ADMIN"] });

    expect(accessBlockedReason(sole, [sole], SELF)).toBe("You can't change your own access");
    expect(accessBlockedReason(colleague, [colleague], SELF))
      .toBe("Your restaurant needs at least one active administrator");
    expect(accessBlockedReason(member(), [member(), colleague], SELF)).toBeUndefined();
  });
});

describe("the invited line", () => {
  const now = new Date("2027-03-14T09:00:00Z");

  it("says nothing for anyone who is not waiting", () => {
    expect(inviteDetail(member(), now)).toBeUndefined();
    expect(inviteDetail(member({ status: "DEACTIVATED" }), now)).toBeUndefined();
  });

  it("names the day the link stops working", () => {
    const invited = member({ status: "INVITED", inviteExpiresAt: "2027-03-21T09:00:00Z" });

    expect(inviteDetail(invited, now)).toBe("Invited. The link expires on March 21.");
  });

  it("reads the expiry in the restaurant's own time zone at a day boundary", () => {
    // 20 March 23:30 UTC is already the 21st in Manila, which is the date the person is told.
    const invited = member({ status: "INVITED", inviteExpiresAt: "2027-03-20T23:30:00Z" });

    expect(inviteDetail(invited, now)).toBe("Invited. The link expires on March 21.");
  });

  it("asks for a resend when the link has expired or was never there", () => {
    const expired = member({ status: "INVITED", inviteExpiresAt: "2027-03-13T09:00:00Z" });
    const none = member({ status: "INVITED", inviteExpiresAt: null });

    expect(inviteDetail(expired, now)).toBe("Invited. The invite link has expired — resend it.");
    expect(inviteDetail(none, now)).toBe("Invited. The invite link has expired — resend it.");
  });

  it("falls back to the plain word when the expiry is not a date", () => {
    const broken = member({ status: "INVITED", inviteExpiresAt: "not a date" });

    expect(inviteDetail(broken, now)).toBe("Invited.");
  });
});

describe("what an administrator reads when a change is refused", () => {
  it("maps each stable problem code to its own sentence", () => {
    expect(refusalMessage("staff-email-taken", 409)).toBe("Someone with that email is already on your team.");
    expect(refusalMessage("staff-last-admin", 409))
      .toBe("Your restaurant needs at least one active administrator.");
    expect(refusalMessage("staff-self-change", 409))
      .toBe("You can't change your own access. Ask another administrator.");
    expect(refusalMessage("staff-invite-not-pending", 409)).toBe("That person has already set their password.");
    expect(refusalMessage("staff-member-deactivated", 409))
      .toBe("Reactivate this person before you send them a reset link.");
  });

  it("falls back to the status when the code is unknown or missing", () => {
    expect(refusalMessage(undefined, 400)).toBe("Check the highlighted details and try again.");
    expect(refusalMessage("something-new-from-the-backend", 403)).toBe("Your account can't change your team.");
    expect(refusalMessage(undefined, 429))
      .toBe("You've sent several messages to this person recently. Try again later.");
    expect(refusalMessage(undefined, 500)).toBe("We couldn't save that change. Try again.");
    expect(refusalMessage("conflict", 409)).toBe("We couldn't save that change. Try again.");
  });

  it("never shows backend prose", () => {
    expect(refusalMessage("staff-email-taken", 409)).not.toMatch(/urn:quickdish/);
  });
});

describe("the browser rules for the invite form", () => {
  it("accepts a plain address, a name and at least one role", () => {
    expect(inviteError("  Dee@Casa.test ", "  Dee Santos ", ["KITCHEN"])).toBeUndefined();
  });

  it("asks for what is missing, one thing at a time", () => {
    expect(inviteError("", "Dee", ["KITCHEN"])).toBe("Enter an email address.");
    expect(inviteError("   ", "Dee", ["KITCHEN"])).toBe("Enter an email address.");
    expect(inviteError("not-an-email", "Dee", ["KITCHEN"])).toBe("Enter a valid email address.");
    expect(inviteError("dee@casa", "Dee", ["KITCHEN"])).toBe("Enter a valid email address.");
    expect(inviteError("dee with a space@casa.test", "Dee", ["KITCHEN"])).toBe("Enter a valid email address.");
    expect(inviteError(`${"d".repeat(250)}@casa.test`, "Dee", ["KITCHEN"])).toBe("Enter a valid email address.");
    expect(inviteError("dee@casa.test", "  ", ["KITCHEN"])).toBe("Enter a name.");
    expect(inviteError("dee@casa.test", "n".repeat(121), ["KITCHEN"])).toBe("Keep the name to 120 characters.");
    expect(inviteError("dee@casa.test", "Dee", [])).toBe("Choose what they can open.");
  });

  it("never quotes the value it refused", () => {
    expect(inviteError("secret-address@casa.test ", "Dee", [])).not.toContain("secret-address");
  });
});
