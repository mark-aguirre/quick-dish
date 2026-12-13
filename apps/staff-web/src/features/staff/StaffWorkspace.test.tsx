import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { navigation } from "../../test/next-mocks";
import { StaffWorkspace } from "./StaffWorkspace";
import type { StaffMember } from "./staff-view";

vi.mock("next/navigation", async () => (await import("../../test/next-mocks")).navigationModule());

const fetchMock = vi.fn<typeof fetch>();
const SELF = "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10";
const COOK = "1c2d3e4f-0000-4000-8000-00000000abcd";
const WAITING = "2d3e4f50-0000-4000-8000-00000000abce";
const REMOVED = "3e4f5061-0000-4000-8000-00000000abcf";
const NEW_MEMBER = "4f506172-0000-4000-8000-00000000abd0";

function member(overrides: Partial<StaffMember> = {}): StaffMember {
  return {
    id: COOK,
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

const OWNER = member({ id: SELF, email: "owner@casa-verde.test", displayName: "Ana Reyes", roles: ["ADMIN"] });
const INVITED = member({
  id: WAITING,
  email: "dee@casa-verde.test",
  displayName: "Dee Santos",
  status: "INVITED",
  inviteExpiresAt: "2099-03-21T02:00:00Z",
});
const DEACTIVATED = member({ id: REMOVED, email: "gone@casa-verde.test", displayName: "Eli Tan", status: "DEACTIVATED" });

const TEAM = [OWNER, member(), INVITED, DEACTIVATED];

const json = (body: unknown, status = 200) =>
  Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));

const problem = (code: string, status: number) =>
  Promise.resolve(new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, status }), {
    status,
    headers: { "content-type": "application/problem+json" },
  }));

function listOnly(members: StaffMember[] = TEAM) {
  fetchMock.mockImplementation((input, init) => {
    if (String(input).startsWith("/api/staff/members?") && (init?.method ?? "GET") === "GET") {
      return json({ items: members, page: 0, size: 50, totalElements: members.length, totalPages: 1 });
    }
    return json({ title: "unexpected call" }, 500);
  });
}

function respondTo(path: string, response: () => Promise<Response>, members: StaffMember[] = TEAM) {
  fetchMock.mockImplementation((input, init) => {
    const url = String(input);
    if (url.startsWith("/api/staff/members?") && (init?.method ?? "GET") === "GET") {
      return json({ items: members, page: 0, size: 50, totalElements: members.length, totalPages: 1 });
    }
    if (url === path) return response();
    return json({ title: "unexpected call" }, 500);
  });
}

async function openTeam(members: StaffMember[] = TEAM) {
  render(<StaffWorkspace signedInId={SELF} />);
  await screen.findByText("Ben Cruz");
  expect(members.length).toBeGreaterThan(0);
}

function rowOf(name: string): HTMLElement {
  const nameNode = screen.getByText(name);
  const row = nameNode.closest("li");
  if (!row) throw new Error(`No row for ${name}`);
  return row;
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  navigation.replace.mockReset();
  navigation.refresh.mockReset();
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("the staff workspace", () => {
  it("loads the team once and shows each member's roles, status and waiting line", async () => {
    listOnly();

    await openTeam();

    expect(screen.getByRole("heading", { level: 1, name: "Staff" })).toBeInTheDocument();
    expect(within(rowOf("Ana Reyes")).getByText("Administrator")).toBeInTheDocument();
    expect(within(rowOf("Ben Cruz")).getByText("Kitchen staff")).toBeInTheDocument();
    expect(within(rowOf("Ben Cruz")).getByText("Active")).toBeInTheDocument();
    expect(within(rowOf("Dee Santos")).getByText("Invited")).toBeInTheDocument();
    expect(within(rowOf("Dee Santos")).getByText(/The link expires on/)).toBeInTheDocument();
    expect(within(rowOf("Eli Tan")).getByText("Deactivated")).toBeInTheDocument();
    expect(fetchMock.mock.calls.filter(([url]) => String(url).startsWith("/api/staff/members?"))).toHaveLength(1);
  });

  it("offers each status only the actions it allows", async () => {
    listOnly();

    await openTeam();

    const cook = within(rowOf("Ben Cruz"));
    expect(cook.getByRole("button", { name: "Change roles" })).toBeEnabled();
    expect(cook.getByRole("button", { name: "Send password reset" })).toBeEnabled();
    expect(cook.getByRole("button", { name: "Deactivate" })).toBeEnabled();
    expect(cook.queryByRole("button", { name: "Resend invite" })).toBeNull();
    expect(within(rowOf("Dee Santos")).getByRole("button", { name: "Resend invite" })).toBeEnabled();
    expect(within(rowOf("Dee Santos")).queryByRole("button", { name: "Send password reset" })).toBeNull();
    const removed = within(rowOf("Eli Tan"));
    expect(removed.getByRole("button", { name: "Reactivate" })).toBeEnabled();
    expect(removed.queryByRole("button", { name: "Deactivate" })).toBeNull();
  });

  it("disables the signed-in person's own access actions and says why", async () => {
    listOnly();

    await openTeam();

    const own = within(rowOf("Ana Reyes"));
    expect(own.getByRole("button", { name: "Change roles" })).toBeDisabled();
    expect(own.getByRole("button", { name: "Deactivate" })).toBeDisabled();
    expect(own.getByRole("button", { name: "Send password reset" }))
      .toBeEnabled();
    expect(own.getByText("You can't change your own access")).toBeInTheDocument();
    expect(own.getByRole("button", { name: "Change roles" }))
      .toHaveAccessibleDescription("You can't change your own access");
  });

  it("explains the last-administrator rule on the row before it is tried", async () => {
    const soleAdmin = member({ roles: ["ADMIN"] });
    listOnly([soleAdmin]);
    render(<StaffWorkspace signedInId="someone-else" />);
    await screen.findByText("Ben Cruz");

    const row = within(rowOf("Ben Cruz"));
    expect(row.getByText("Your restaurant needs at least one active administrator")).toBeInTheDocument();
    expect(row.getByRole("button", { name: "Change roles" })).toBeDisabled();
    expect(row.getByRole("button", { name: "Deactivate" })).toBeDisabled();
  });

  it("posts exactly the document the contract describes and shows the new row", async () => {
    respondTo("/api/staff/members", () => json(member({
      id: NEW_MEMBER,
      email: "new@casa-verde.test",
      displayName: "Fia Lopez",
      status: "INVITED",
      inviteExpiresAt: "2099-03-28T02:00:00Z",
    })));
    await openTeam();

    fireEvent.click(screen.getByRole("button", { name: "Invite staff" }));
    const dialog = screen.getByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("Email"), { target: { value: "  New@Casa-Verde.test " } });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "  Fia Lopez " } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Send invite" }));

    await waitFor(() => expect(screen.getByText("Fia Lopez")).toBeInTheDocument());
    const post = fetchMock.mock.calls.find(([url, init]) => String(url) === "/api/staff/members" && init?.method === "POST");
    expect(post).toBeDefined();
    expect(JSON.parse(String(post![1]!.body)))
      .toEqual({ email: "New@Casa-Verde.test", displayName: "Fia Lopez", roles: ["KITCHEN"] });
    expect(screen.getByRole("status")).toHaveTextContent("Invite sent to new@casa-verde.test.");
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(within(rowOf("Fia Lopez")).getByText("Invited")).toBeInTheDocument();
  });

  it("catches an unusable invite in the browser and never posts it", async () => {
    listOnly();
    await openTeam();

    fireEvent.click(screen.getByRole("button", { name: "Invite staff" }));
    const dialog = screen.getByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("Email"), { target: { value: "not-an-email" } });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Fia" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Send invite" }));

    expect(within(dialog).getByRole("alert")).toHaveTextContent("Enter a valid email address.");
    expect(fetchMock.mock.calls.filter(([, init]) => init?.method === "POST")).toHaveLength(0);
  });

  it("shows the matching sentence when the email is already on the team", async () => {
    respondTo("/api/staff/members", () => problem("staff-email-taken", 409));
    await openTeam();

    fireEvent.click(screen.getByRole("button", { name: "Invite staff" }));
    const dialog = screen.getByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("Email"), { target: { value: "cook@casa-verde.test" } });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Ben Again" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Send invite" }));

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Someone with that email is already on your team.");
    expect(screen.queryByText("Ben Again")).toBeNull();
  });

  it("shows the last-administrator refusal the server sent, in the product's words", async () => {
    respondTo(`/api/staff/members/${COOK}/roles`, () => problem("staff-last-admin", 409));
    await openTeam();

    fireEvent.click(within(rowOf("Ben Cruz")).getByRole("button", { name: "Change roles" }));
    const dialog = screen.getByRole("dialog");
    fireEvent.click(within(dialog).getByRole("checkbox", { name: /Administrator/ }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Save roles" }));

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Your restaurant needs at least one active administrator.");
    expect(alert.textContent).not.toContain("urn:quickdish");
  });

  it("sends the whole role set and replaces the row with what the server stored", async () => {
    respondTo(`/api/staff/members/${COOK}/roles`, () => json(member({ roles: ["ADMIN", "KITCHEN"] })));
    await openTeam();

    fireEvent.click(within(rowOf("Ben Cruz")).getByRole("button", { name: "Change roles" }));
    const dialog = screen.getByRole("dialog");
    fireEvent.click(within(dialog).getByRole("checkbox", { name: /Administrator/ }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Save roles" }));

    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("Roles updated."));
    const put = fetchMock.mock.calls.find(([url]) => String(url) === `/api/staff/members/${COOK}/roles`);
    expect(put![1]!.method).toBe("PUT");
    expect(JSON.parse(String(put![1]!.body))).toEqual({ roles: ["KITCHEN", "ADMIN"] });
    expect(within(rowOf("Ben Cruz")).getByText("Administrator")).toBeInTheDocument();
  });

  it("confirms a deactivation and updates the badge from the answer", async () => {
    respondTo(`/api/staff/members/${COOK}/deactivate`, () => json(member({ status: "DEACTIVATED" })));
    await openTeam();

    fireEvent.click(within(rowOf("Ben Cruz")).getByRole("button", { name: "Deactivate" }));
    const dialog = screen.getByRole("dialog");
    expect(within(dialog).getByRole("heading", { level: 2 })).toHaveTextContent("Deactivate Ben Cruz?");
    fireEvent.click(within(dialog).getByRole("button", { name: "Deactivate" }));

    await waitFor(() => expect(screen.getByRole("status"))
      .toHaveTextContent("Ben Cruz can no longer sign in."));
    expect(within(rowOf("Ben Cruz")).getByText("Deactivated")).toBeInTheDocument();
    expect(within(rowOf("Ben Cruz")).getByRole("button", { name: "Reactivate" })).toBeInTheDocument();
    expect(fetchMock.mock.calls.find(([url]) => String(url) === `/api/staff/members/${COOK}/deactivate`)![1]!.method)
      .toBe("POST");
  });

  it("calls a withdrawal a withdrawal for someone who never signed in", async () => {
    respondTo(`/api/staff/members/${WAITING}/deactivate`, () => json({ ...INVITED, status: "DEACTIVATED", inviteExpiresAt: null }));
    await openTeam();

    fireEvent.click(within(rowOf("Dee Santos")).getByRole("button", { name: "Deactivate" }));
    const dialog = screen.getByRole("dialog");
    expect(within(dialog).getByRole("heading", { level: 2 })).toHaveTextContent("Withdraw Dee Santos's invite?");
    fireEvent.click(within(dialog).getByRole("button", { name: "Withdraw invite" }));

    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("Invite withdrawn."));
  });

  it("keeps access when the dialog is dismissed", async () => {
    listOnly();
    await openTeam();

    fireEvent.click(within(rowOf("Ben Cruz")).getByRole("button", { name: "Deactivate" }));
    fireEvent.click(within(screen.getByRole("dialog")).getByRole("button", { name: "Keep access" }));

    expect(screen.queryByRole("dialog")).toBeNull();
    expect(fetchMock.mock.calls.filter(([, init]) => init?.method === "POST")).toHaveLength(0);
    expect(within(rowOf("Ben Cruz")).getByText("Active")).toBeInTheDocument();
  });

  it.each([
    ["Resend invite", WAITING, "invitation", "Invite resent.", "Dee Santos"],
    ["Send password reset", COOK, "password-reset", "Reset link sent to cook@casa-verde.test.", "Ben Cruz"],
    ["Reactivate", REMOVED, "reactivate", "Eli Tan has access again.", "Eli Tan"],
  ])("runs %s on its own route and reports it", async (action, id, path, message, name) => {
    respondTo(`/api/staff/members/${id}/${path}`, () => json(TEAM.find((row) => row.id === id)!));
    await openTeam();

    fireEvent.click(within(rowOf(name)).getByRole("button", { name: action }));

    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent(message));
    expect(fetchMock.mock.calls.find(([url]) => String(url) === `/api/staff/members/${id}/${path}`)![1]!.method)
      .toBe("POST");
  });

  it("sends the browser to the sign-in page when the signed-in person's own access just changed", async () => {
    respondTo(`/api/staff/members/${COOK}/deactivate`, () => problem("session-ended", 401));
    await openTeam();

    fireEvent.click(within(rowOf("Ben Cruz")).getByRole("button", { name: "Deactivate" }));
    fireEvent.click(within(screen.getByRole("dialog")).getByRole("button", { name: "Deactivate" }));

    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/login?session=ended"));
    expect(navigation.refresh).toHaveBeenCalled();
  });

  it("sends the browser to the sign-in page when the list itself is refused", async () => {
    fetchMock.mockImplementation(() => problem("session-ended", 401));
    render(<StaffWorkspace signedInId={SELF} />);

    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/login?session=ended"));
  });

  it("says what went wrong and offers one way out when the list cannot load", async () => {
    fetchMock.mockImplementation(() => json({ title: "nope" }, 500));
    render(<StaffWorkspace signedInId={SELF} />);

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Your team could not load");
    expect(screen.queryByRole("button", { name: "Invite staff" })).toBeNull();
    listOnly();
    fireEvent.click(within(alert).getByRole("button", { name: "Try again" }));
    expect(await screen.findByText("Ben Cruz")).toBeInTheDocument();
  });

  it("announces every outcome in one live region", async () => {
    listOnly();
    await openTeam();

    const live = document.querySelector(".qsm-notice-area");
    expect(live).toHaveAttribute("aria-live", "polite");
  });
});
