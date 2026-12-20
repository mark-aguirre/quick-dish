import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { PrivacyWorkspace } from "./PrivacyWorkspace";

const fetchMock = vi.fn<typeof fetch>();

const REQUEST_ID = "11111111-1111-4111-8111-111111111111";
const OTHER_ID = "22222222-2222-4222-8222-222222222222";
const STAFF_ID = "33333333-3333-4333-8333-333333333333";

const json = (body: unknown, status = 200) =>
  Promise.resolve(new Response(JSON.stringify(body), {
    status, headers: { "content-type": "application/json" },
  }));

const problem = (code: string, status = 409) =>
  Promise.resolve(new Response(JSON.stringify({
    type: `urn:quickdish:problem:${code}`, title: "Refused", status,
  }), { status, headers: { "content-type": "application/problem+json" } }));

function summary(overrides: Record<string, unknown> = {}) {
  return {
    id: REQUEST_ID,
    subjectKind: "DINER",
    requestKind: "ACCESS",
    channel: "IN_PERSON",
    state: "RECEIVED",
    requesterName: "Maria Santos",
    requesterContactMasked: "m•••@example.test",
    contactPurgedAt: null,
    subjectUserId: null,
    receivedBy: STAFF_ID,
    receivedAt: "2026-12-01T02:00:00Z",
    dueAt: "2026-12-16T02:00:00Z",
    closedAt: null,
    reasonCode: null,
    eligibleAt: null,
    overdue: false,
    ...overrides,
  };
}

function detail(overrides: Record<string, unknown> = {}) {
  return {
    ...summary(overrides),
    verificationMethod: null,
    verifiedBy: null,
    verifiedAt: null,
    closedBy: null,
    note: null,
    fulfilmentAction: null,
    linkedClaims: [],
    ...overrides,
  };
}

const page = (items: unknown[], totalPages = 1) => ({
  items, page: 0, size: 25, totalElements: items.length, totalPages,
});

const TEAM = { items: [{ id: STAFF_ID, email: "ana@casa.test", displayName: "Ana Cruz", roles: ["ADMIN"], status: "ACTIVE", inviteExpiresAt: null, createdAt: "2026-01-01T00:00:00Z", updatedAt: "2026-01-01T00:00:00Z" }], page: 0, size: 100, totalElements: 1, totalPages: 1 };

/** Answers the team read once and the register read with whatever the case needs. */
function serve(register: () => Promise<Response>) {
  fetchMock.mockImplementation((input) => {
    const url = String(typeof input === "string" ? input : (input as Request).url);
    if (url.includes("/api/staff/members")) return json(TEAM);
    return register();
  });
}

function pathsCalled(): string[] {
  return fetchMock.mock.calls.map((call) => String(typeof call[0] === "string" ? call[0] : (call[0] as Request).url));
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("PrivacyWorkspace", () => {
  it("lists the register with the open requests first and the overdue ones flagged", async () => {
    serve(() => json(page([
      summary({ id: OTHER_ID, state: "FULFILLED", requesterName: "Jose Rizal", closedAt: "2026-12-05T02:00:00Z" }),
      summary({ overdue: true }),
    ])));
    render(<PrivacyWorkspace />);

    await waitFor(() => expect(screen.getByText("Maria Santos")).toBeInTheDocument());
    const rows = screen.getAllByRole("row").slice(1);
    expect(rows[0]).toHaveTextContent("Maria Santos");
    expect(rows[0]).toHaveAttribute("data-overdue", "true");
    expect(rows[1]).toHaveTextContent("Jose Rizal");
    expect(rows[1]).not.toHaveAttribute("data-overdue");
    expect(screen.getByText("Overdue")).toBeInTheDocument();
  });

  it("reads the contact only as a mask, and says so when it has been deleted", async () => {
    serve(() => json(page([
      summary(),
      summary({ id: OTHER_ID, requesterName: "Jose Rizal", requesterContactMasked: null, state: "FULFILLED" }),
    ])));
    render(<PrivacyWorkspace />);

    await waitFor(() => expect(screen.getByText("Maria Santos")).toBeInTheDocument());
    const rows = screen.getAllByRole("row").slice(1);
    expect(rows.map((row) => row.textContent).join(" ")).toContain("m•••@example.test");
    expect(rows.map((row) => row.textContent).join(" ")).toContain("Contact deleted");
    expect(screen.queryByText(/maria\.santos@/)).toBeNull();
  });

  it("names the date a refused deletion's evidence goes, so the row answers the question", async () => {
    serve(() => json(page([summary({
      state: "REFUSED",
      requestKind: "DELETION",
      reasonCode: "STATUTORY_RETENTION",
      eligibleAt: "2031-01-01T16:00:00Z",
      closedAt: "2026-12-05T02:00:00Z",
    })])));
    render(<PrivacyWorkspace />);

    await waitFor(() => expect(screen.getByText("Maria Santos")).toBeInTheDocument());
    const row = screen.getAllByRole("row")[1]!;
    expect(row).toHaveTextContent("Refused");
    expect(row).toHaveTextContent("Tax law still requires the records");
    expect(row).toHaveTextContent("Evidence goes Jan 2, 2031");
  });

  it("asks the server for the filter the person chose, rather than filtering in the page", async () => {
    serve(() => json(page([summary()])));
    render(<PrivacyWorkspace />);
    await waitFor(() => expect(screen.getByText("Maria Santos")).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText("State"), { target: { value: "IDENTITY_VERIFIED" } });

    await waitFor(() => expect(pathsCalled().some((path) => path.includes("state=IDENTITY_VERIFIED"))).toBe(true));
    fireEvent.change(screen.getByLabelText("About"), { target: { value: "STAFF" } });
    await waitFor(() => expect(pathsCalled().some((path) => path.includes("subjectKind=STAFF"))).toBe(true));
    expect(pathsCalled().every((path) => !path.includes("page=1"))).toBe(true);
  });

  it("says plainly that nothing matched rather than showing an empty table", async () => {
    serve(() => json(page([])));
    render(<PrivacyWorkspace />);

    await waitFor(() => expect(screen.getByText(/No request matches this filter/)).toBeInTheDocument());
    expect(screen.queryByRole("table")).toBeNull();
  });

  it("offers a retry when the register cannot be read, and reads it again", async () => {
    let attempt = 0;
    serve(() => {
      attempt += 1;
      return attempt === 1 ? Promise.reject(new Error("offline")) : json(page([summary()]));
    });
    render(<PrivacyWorkspace />);

    await waitFor(() => expect(screen.getByRole("alert")).toHaveTextContent(/could not be loaded/));

    fireEvent.click(screen.getByRole("button", { name: "Try again" }));

    await waitFor(() => expect(screen.getByText("Maria Santos")).toBeInTheDocument());
  });

  it("opens one request and shows the identity check before anything can be answered", async () => {
    serve(() => json(page([summary()])));
    render(<PrivacyWorkspace />);
    await waitFor(() => expect(screen.getByText("Maria Santos")).toBeInTheDocument());
    fetchMock.mockImplementation((input) => {
      const url = String(typeof input === "string" ? input : (input as Request).url);
      if (url.includes("/api/staff/members")) return json(TEAM);
      if (url.endsWith(`/requests/${REQUEST_ID}`)) return json(detail());
      return json(page([summary()]));
    });

    fireEvent.click(screen.getByRole("button", { name: /Maria Santos/ }));

    await waitFor(() => expect(screen.getByRole("heading", { level: 2, name: "Maria Santos" })).toBeInTheDocument());
    // The request is RECEIVED, so the answer panel is not offered yet: verification comes first.
    expect(screen.queryByRole("heading", { name: "Answer the request" })).toBeNull();
    expect(screen.getByRole("heading", { name: "Verify who is asking" })).toBeInTheDocument();
  });

  it("offers the answer panel only once the identity has been verified", async () => {
    fetchMock.mockImplementation((input) => {
      const url = String(typeof input === "string" ? input : (input as Request).url);
      if (url.includes("/api/staff/members")) return json(TEAM);
      if (url.endsWith(`/requests/${REQUEST_ID}`)) {
        return json(detail({ state: "IDENTITY_VERIFIED", verificationMethod: "ID_PRESENTED", verifiedBy: STAFF_ID, verifiedAt: "2026-12-02T02:00:00Z" }));
      }
      return json(page([summary({ state: "IDENTITY_VERIFIED" })]));
    });
    render(<PrivacyWorkspace />);
    await waitFor(() => expect(screen.getByText("Maria Santos")).toBeInTheDocument());

    fireEvent.click(screen.getByRole("button", { name: /Maria Santos/ }));

    await waitFor(() => expect(screen.getByRole("heading", { name: "Answer the request" })).toBeInTheDocument());
  });

  it("records the identity check, which the API answers with the request alone, and then offers the answer panel", async () => {
    let verified = false;
    fetchMock.mockImplementation((input, init) => {
      const url = String(typeof input === "string" ? input : (input as Request).url);
      if (url.includes("/api/staff/members")) return json(TEAM);
      if (url.endsWith(`/requests/${REQUEST_ID}/identity`) && init?.method === "POST") {
        verified = true;
        return json(summary({ state: "IDENTITY_VERIFIED" }));
      }
      if (url.endsWith(`/requests/${REQUEST_ID}`)) {
        return json(verified
          ? detail({ state: "IDENTITY_VERIFIED", verificationMethod: "ID_PRESENTED", verifiedBy: STAFF_ID, verifiedAt: "2026-12-02T02:00:00Z" })
          : detail());
      }
      return json(page([summary({ state: verified ? "IDENTITY_VERIFIED" : "RECEIVED" })]));
    });
    render(<PrivacyWorkspace />);
    await waitFor(() => expect(screen.getByText("Maria Santos")).toBeInTheDocument());
    fireEvent.click(screen.getByRole("button", { name: /Maria Santos/ }));
    await waitFor(() => expect(screen.getByRole("heading", { name: "Verify who is asking" })).toBeInTheDocument());
    fireEvent.change(screen.getByLabelText("What you checked"), { target: { value: "Card shown" } });
    fireEvent.click(screen.getByRole("button", { name: "Record the check" }));
    await waitFor(() => expect(screen.getByRole("heading", { name: "Answer the request" })).toBeInTheDocument());
    expect(screen.getByText("The identity check is recorded.")).toBeInTheDocument();
  });
  it("explains a refusal in the restaurant's own words and never shows the problem code", async () => {
    fetchMock.mockImplementation((input) => {
      const url = String(typeof input === "string" ? input : (input as Request).url);
      if (url.includes("/api/staff/members")) return json(TEAM);
      if (url.endsWith(`/requests/${REQUEST_ID}`)) return problem("dsr-identity-unverified");
      return json(page([summary()]));
    });
    render(<PrivacyWorkspace />);
    await waitFor(() => expect(screen.getByText("Maria Santos")).toBeInTheDocument());

    fireEvent.click(screen.getByRole("button", { name: /Maria Santos/ }));

    await waitFor(() => expect(screen.getByRole("alert"))
      .toHaveTextContent("Verify who the requester is before answering the request."));
    expect(screen.queryByText(/dsr-identity-unverified/)).toBeNull();
  });

  it("records a request through the intake form and reads the register again", async () => {
    const posted: string[] = [];
    fetchMock.mockImplementation((input, init) => {
      const url = String(typeof input === "string" ? input : (input as Request).url);
      if (url.includes("/api/staff/members")) return json(TEAM);
      if ((init?.method ?? "GET") === "POST") { posted.push(String(init?.body)); return json(detail()); }
      return json(page([summary()]));
    });
    render(<PrivacyWorkspace />);
    await waitFor(() => expect(screen.getByText("Maria Santos")).toBeInTheDocument());

    fireEvent.click(screen.getByRole("button", { name: /Record a request/ }));
    fireEvent.change(screen.getByLabelText("Name they gave"), { target: { value: "Jose Rizal" } });
    fireEvent.change(screen.getByLabelText(/Where to send the answer/), { target: { value: "jose@example.test" } });
    fireEvent.click(screen.getByRole("button", { name: "Record the request" }));

    await waitFor(() => expect(posted).toHaveLength(1));
    const body = JSON.parse(posted[0]!) as Record<string, unknown>;
    expect(body).toMatchObject({ requesterName: "Jose Rizal", requesterContact: "jose@example.test" });
    expect(body.clientRequestId).toEqual(expect.any(String));
    expect(Object.keys(body)).not.toContain("state");
    expect(Object.keys(body)).not.toContain("dueAt");
  });

  it("pages only when there is more than one page", async () => {
    serve(() => json(page([summary()], 1)));
    const { unmount } = render(<PrivacyWorkspace />);
    await waitFor(() => expect(screen.getByText("Maria Santos")).toBeInTheDocument());
    expect(screen.queryByRole("navigation", { name: "Register pages" })).toBeNull();
    unmount();

    serve(() => json(page([summary()], 3)));
    render(<PrivacyWorkspace />);

    await waitFor(() => expect(screen.getByRole("navigation", { name: "Register pages" })).toBeInTheDocument());
    expect(screen.getByText("Page 1 of 3")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Previous" })).toBeDisabled();
  });
});
