import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AuditWorkspace } from "./AuditWorkspace";
import type { AuditEvent, AuditEventPage } from "./audit-view";

const ACTOR = { id: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10", displayName: "Ana Reyes", roles: ["ADMIN"] as const };
const MANAGER_ID = "2d3e4f50-0000-4000-8000-00000000bcde";

function event(overrides: Partial<AuditEvent> = {}): AuditEvent {
  return {
    id: "9f8e7d6c-1111-4222-8333-444455556666",
    occurredAt: "2026-03-15T02:10:00Z",
    event: "MENU_PRICE_CHANGED",
    category: "MENU",
    source: "STAFF_CONSOLE",
    actor: { ...ACTOR, roles: [...ACTOR.roles] },
    subjectType: "PRODUCT",
    subjectId: "1a2b3c4d-5555-4666-8777-888899990000",
    subjectLabel: "Chicken adobo",
    details: { previousCentavos: 18000, newCentavos: 19500 },
    overrideApprovedBy: null,
    requestId: "req-7",
    ...overrides,
  };
}

function page(items: AuditEvent[], overrides: Partial<AuditEventPage> = {}): AuditEventPage {
  return { items, page: 0, size: 25, totalElements: items.length, totalPages: items.length === 0 ? 0 : 1, ...overrides };
}

const refund = event({
  id: "2b3c4d5e-1111-4222-8333-444455556666",
  event: "ORDER_REFUNDED",
  category: "MONEY",
  subjectType: "ORDER",
  subjectLabel: "QD-2026-0042",
  details: { reasonCode: "WRONG_ORDER", amountCentavos: 25000 },
  overrideApprovedBy: { grantId: "3c4d5e6f-1111-4222-8333-444455556666", managerId: MANAGER_ID, managerDisplayName: "Cris Lim" },
  actor: { id: "3e4f5061-0000-4000-8000-00000000cdef", displayName: "Dina Santos", roles: ["CASHIER"] },
});

const fetchMock = vi.fn<typeof fetch>();
const requestedUrls: string[] = [];
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));

function respond(auditBody: () => Promise<Response> = () => json(page([event(), refund]))) {
  fetchMock.mockImplementation((input) => {
    const url = String(input);
    requestedUrls.push(url);
    if (url.startsWith("/api/audit")) return auditBody();
    if (url.startsWith("/api/staff/members")) {
      return json({ items: [{ id: ACTOR.id, email: "owner@casa-verde.test", displayName: "Ana Reyes", roles: ["ADMIN"], status: "ACTIVE", inviteExpiresAt: null, createdAt: "2026-01-01T00:00:00Z", updatedAt: "2026-01-01T00:00:00Z" }], page: 0, size: 100, totalElements: 1, totalPages: 1 });
    }
    return json({ type: "urn:quickdish:problem:not-found", title: "Not found." }, 404);
  });
}

beforeEach(() => {
  requestedUrls.length = 0;
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.setSystemTime(new Date("2026-03-15T01:00:00Z"));
  respond();
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("AuditWorkspace", () => {
  it("asks for the last seven days and shows who did what, with the manager who approved it", async () => {
    render(<AuditWorkspace />);

    expect(await screen.findByRole("rowheader", { name: /Price changed/ })).toBeInTheDocument();
    expect(requestedUrls.some((url) => url.includes("/api/audit?from=2026-03-09&to=2026-03-15"))).toBe(true);
    const row = screen.getByRole("rowheader", { name: /Order refunded/ }).closest("tr");
    expect(within(row as HTMLElement).getByText("Dina Santos")).toBeInTheDocument();
    expect(within(row as HTMLElement).getByText("Cashier")).toBeInTheDocument();
    expect(within(row as HTMLElement).getByText("Approved by Cris Lim")).toBeInTheDocument();
    expect(within(row as HTMLElement).getByText("₱250.00")).toBeInTheDocument();
    expect(screen.getByText("Product · Chicken adobo")).toBeInTheDocument();
  });

  it("narrows the trail by area and by person", async () => {
    render(<AuditWorkspace />);
    await screen.findByRole("rowheader", { name: /Price changed/ });

    fireEvent.change(screen.getByLabelText("Area"), { target: { value: "MONEY" } });
    await waitFor(() => expect(requestedUrls.some((url) => url.includes("category=MONEY"))).toBe(true));

    await waitFor(() => expect((screen.getByLabelText("Who") as HTMLSelectElement).disabled).toBe(false));
    fireEvent.change(screen.getByLabelText("Who"), { target: { value: ACTOR.id } });

    await waitFor(() => expect(requestedUrls.some((url) => url.includes(`actorId=${ACTOR.id}`))).toBe(true));
  });

  it("changes the window with a preset and starts again on the first page", async () => {
    render(<AuditWorkspace />);
    await screen.findByRole("rowheader", { name: /Price changed/ });

    fireEvent.click(screen.getByRole("button", { name: "Today" }));

    await waitFor(() => expect(requestedUrls.some((url) => url.includes("from=2026-03-15&to=2026-03-15&page=0"))).toBe(true));
    expect(screen.getByRole("button", { name: "Today" })).toHaveAttribute("aria-pressed", "true");
  });

  it("refuses a window the API would turn down without asking it", async () => {
    render(<AuditWorkspace />);
    await screen.findByRole("rowheader", { name: /Price changed/ });
    requestedUrls.length = 0;

    fireEvent.change(screen.getByLabelText("From"), { target: { value: "2020-01-01" } });

    expect(await screen.findByRole("alert")).toHaveTextContent("92 days or fewer");
    expect(requestedUrls.filter((url) => url.startsWith("/api/audit"))).toHaveLength(0);
  });

  it("says when a window recorded nothing, naming where the trail starts", async () => {
    respond(() => json(page([])));
    render(<AuditWorkspace />);

    expect(await screen.findByText(/Nothing was recorded in this window/)).toBeInTheDocument();
    expect(screen.queryByRole("table")).toBeNull();
  });

  it("reports a refusal in the product's words and reads the trail again", async () => {
    respond(() => json({ type: "urn:quickdish:problem:staff-unavailable", title: "Unavailable." }, 503));
    render(<AuditWorkspace />);

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("The audit log could not be loaded");

    respond();
    fireEvent.click(within(alert).getByRole("button", { name: "Try again" }));

    expect(await screen.findByRole("rowheader", { name: /Price changed/ })).toBeInTheDocument();
  });

  it("pages through a trail wider than one page", async () => {
    respond(() => json(page([event()], { totalElements: 40, totalPages: 2 })));
    render(<AuditWorkspace />);
    await screen.findByRole("rowheader", { name: /Price changed/ });

    fireEvent.click(screen.getByRole("button", { name: "Next" }));

    await waitFor(() => expect(requestedUrls.some((url) => url.includes("page=1"))).toBe(true));
    expect(screen.getByText("Page 2 of 2")).toBeInTheDocument();
  });
});
