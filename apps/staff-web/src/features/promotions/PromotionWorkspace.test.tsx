import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { PromotionWorkspace } from "./PromotionWorkspace";

const PROMOTION_ID = "11111111-1111-4111-8111-111111111111";
const PRODUCT_ID = "22222222-2222-4222-8222-222222222222";
const CATEGORY_ID = "33333333-3333-4333-8333-333333333333";
const TABLE_ID = "44444444-4444-4444-8444-444444444444";
const SECOND_PRODUCT_ID = "66666666-6666-4666-8666-666666666666";
const SECOND_CATEGORY_ID = "77777777-7777-4777-8777-777777777777";
const SECOND_TABLE_ID = "88888888-8888-4888-8888-888888888888";

const basePromotion = {
  id: PROMOTION_ID,
  name: "Happy Hour",
  lifecycle: "PUBLISHED",
  status: "ACTIVE",
  type: "PERCENTAGE",
  activation: "AUTOMATIC",
  code: null,
  stacking: "EXCLUSIVE",
  priority: 10,
  startsAt: "2026-12-01T00:00:00+08:00",
  endsAt: "2026-12-31T23:59:00+08:00",
  minimumSpendCentavos: 50000,
  reward: { percentageBasisPoints: 2000, fixedDiscountCentavos: null, maximumDiscountCentavos: 30000 },
  includeAddOns: false,
  targets: [],
  schedules: [],
  usageLimits: { maximumRedemptions: null, maximumBudgetCentavos: null },
  usage: { redemptions: 38, discountCentavos: 745000, reservedRedemptions: 0, reservedDiscountCentavos: 0 },
  compliance: { permitRequirement: "NOT_SURE", agency: null, permitNumber: null, validFrom: null, validUntil: null },
  currentRevision: 1,
  publishedRevision: 1,
  version: 4,
  createdAt: "2026-11-20T08:00:00Z",
  updatedAt: "2026-11-30T08:00:00Z",
} as const;

const page = (items: object[] = [], currentPage = 0, totalPages = items.length ? 1 : 0, totalElements = items.length) => ({
  items,
  page: currentPage,
  size: 50,
  totalElements,
  totalPages,
});
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), {
  status,
  headers: { "content-type": status >= 400 ? "application/problem+json" : "application/json" },
}));
const productPage = page([{
  id: PRODUCT_ID,
  categoryId: CATEGORY_ID,
  name: "Classic Burger",
  description: null,
  priceCentavos: 19900,
  currency: "PHP",
  taxTreatment: "VATABLE",
  statutoryDiscountEligible: true,
  position: 0,
  available: true,
  chefRecommended: false,
  lowStock: false,
  soldOut: false,
  imageId: null,
  imageUrl: null,
  modifierGroups: [],
}]);
const categoryPage = page([{ id: CATEGORY_ID, name: "Burgers", position: 0, available: true, stationId: null, stationName: null }]);
const tablePage = page([{
  id: TABLE_ID,
  label: "Table 8",
  active: true,
  tokenIssuedAt: "2026-11-20T08:00:00Z",
  tokenExpiresAt: null,
  createdAt: "2026-11-20T08:00:00Z",
  chairCount: 1,
  enabledChairCount: 1,
  chairs: [],
}]);

const fetchMock = vi.fn<typeof fetch>();

function defaultFetch(input: RequestInfo | URL, init?: RequestInit) {
  const url = String(input);
  if (url.startsWith("/api/promotions/list")) return json(page([]));
  if (url.startsWith("/api/catalog/categories")) return json(categoryPage);
  if (url.startsWith("/api/catalog/products")) return json(productPage);
  if (url.startsWith("/api/tables/list")) return json(tablePage);
  if (url === "/api/promotions/create" && init?.method === "POST") return json(basePromotion, 201);
  return json({}, 404);
}

beforeEach(() => {
  fetchMock.mockReset();
  fetchMock.mockImplementation(defaultFetch);
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

async function openBuilder() {
  render(<PromotionWorkspace />);
  fireEvent.click(await screen.findByRole("button", { name: "Create promotion" }));
  await screen.findByRole("heading", { name: "Create promotion" });
}

async function fillRequiredPromotion() {
  fireEvent.change(screen.getByLabelText("Promotion name"), { target: { value: "Barkada savings" } });
  fireEvent.change(screen.getByLabelText("Starts"), { target: { value: "2026-12-01T00:00" } });
  fireEvent.change(screen.getByLabelText("Ends"), { target: { value: "2026-12-31T23:59" } });
}

describe("PromotionWorkspace dashboard", () => {
  it("shows loading, error, and empty guidance", async () => {
    let resolveRequest!: (value: Response) => void;
    fetchMock.mockReturnValueOnce(new Promise((resolve) => { resolveRequest = resolve; }));
    const view = render(<PromotionWorkspace />);
    expect(screen.getByRole("status")).toHaveTextContent("Loading promotions");
    resolveRequest(await json(page([])));
    expect(await screen.findByRole("heading", { name: "No promotions yet" })).toBeInTheDocument();

    view.unmount();
    fetchMock.mockReset();
    fetchMock.mockResolvedValue(new Response(null, { status: 503 }));
    render(<PromotionWorkspace />);
    expect(await screen.findByRole("alert")).toHaveTextContent("Promotions could not load");
    expect(screen.getByRole("button", { name: "Try again" })).toBeInTheDocument();
  });

  it("offers the five status filters and keeps Promotions separate from statutory claims", async () => {
    render(<PromotionWorkspace />);
    await screen.findByRole("heading", { name: "No promotions yet" });
    const filters = screen.getByRole("group", { name: "Filter promotions" });
    expect(within(filters).getAllByRole("button").map((button) => button.textContent)).toEqual([
      "Active", "Scheduled", "Draft", "Paused", "Ended",
    ]);
    fireEvent.click(within(filters).getByRole("button", { name: "Scheduled" }));
    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(
      "/api/promotions/list?status=SCHEDULED&page=0&size=50",
      expect.objectContaining({ cache: "no-store" }),
    ));
    expect(screen.queryByText("Discount claims")).not.toBeInTheDocument();
  });

  it("ignores an older filter response that finishes after the selected filter", async () => {
    let resolveActive!: (response: Response) => void;
    let resolveScheduled!: (response: Response) => void;
    const scheduled = { ...basePromotion, id: "55555555-5555-4555-8555-555555555555", name: "Scheduled lunch", status: "SCHEDULED" };
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.includes("status=ACTIVE")) return new Promise((resolve) => { resolveActive = resolve; });
      if (url.includes("status=SCHEDULED")) return new Promise((resolve) => { resolveScheduled = resolve; });
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);
    await waitFor(() => expect(resolveActive).toBeDefined());

    fireEvent.click(screen.getByRole("button", { name: "Scheduled" }));
    await waitFor(() => expect(resolveScheduled).toBeDefined());
    resolveScheduled(await json(page([scheduled])));
    expect(await screen.findByText("Scheduled lunch")).toBeInTheDocument();

    resolveActive(await json(page([basePromotion])));
    await waitFor(() => expect(screen.queryByText("Happy Hour")).not.toBeInTheDocument());
    expect(screen.getByRole("button", { name: "Scheduled" })).toHaveAttribute("aria-pressed", "true");
  });

  it("ignores a previous filter's late load-more response", async () => {
    let resolveLoadMore!: (response: Response) => void;
    const oldLater = { ...basePromotion, id: "55555555-5555-4555-8555-555555555555", name: "Old active page" };
    const scheduled = { ...basePromotion, id: "66666666-6666-4666-8666-666666666666", name: "Scheduled dinner", status: "SCHEDULED" };
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.includes("status=ACTIVE") && url.includes("page=0")) return json(page([basePromotion], 0, 2, 2));
      if (url.includes("status=ACTIVE") && url.includes("page=1")) return new Promise((resolve) => { resolveLoadMore = resolve; });
      if (url.includes("status=SCHEDULED")) return json(page([scheduled]));
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: "Load more promotions" }));
    await waitFor(() => expect(resolveLoadMore).toBeDefined());
    fireEvent.click(screen.getByRole("button", { name: "Scheduled" }));
    expect(await screen.findByText("Scheduled dinner")).toBeInTheDocument();

    resolveLoadMore(await json(page([oldLater], 1, 2, 2)));
    await waitFor(() => expect(screen.queryByText("Old active page")).not.toBeInTheDocument());
    expect(screen.queryByText("Happy Hour")).not.toBeInTheDocument();
  });

  it("ignores a lifecycle response that finishes after the administrator selects another filter", async () => {
    let resolvePause!: (response: Response) => void;
    const scheduled = { ...basePromotion, id: "55555555-5555-4555-8555-555555555555", name: "Scheduled brunch", status: "SCHEDULED" };
    const listCalls: string[] = [];
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.startsWith("/api/promotions/list")) {
        listCalls.push(url);
        return json(page(url.includes("status=SCHEDULED") ? [scheduled] : [basePromotion]));
      }
      if (url === `/api/promotions/${PROMOTION_ID}/pause` && init?.method === "POST") {
        return new Promise<Response>((resolve) => { resolvePause = resolve; });
      }
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);

    fireEvent.click(await screen.findByRole("button", { name: "Pause Happy Hour" }));
    await waitFor(() => expect(resolvePause).toBeDefined());

    fireEvent.click(screen.getByRole("button", { name: "Scheduled" }));
    expect(await screen.findByText("Scheduled brunch")).toBeInTheDocument();

    resolvePause(await json({ ...basePromotion, lifecycle: "PAUSED", status: "PAUSED", version: 5 }));

    await waitFor(() => expect(listCalls).toHaveLength(3));
    expect(listCalls[2]).toContain("status=SCHEDULED");
    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("Promotion paused."));
    expect(screen.getByText("Scheduled brunch")).toBeInTheDocument();
    expect(screen.queryByText("Happy Hour")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Scheduled" })).toHaveAttribute("aria-pressed", "true");
  });

  it("offers create, edit, publish, and pause actions for the relevant lifecycle", async () => {
    const draft = { ...basePromotion, id: "55555555-5555-4555-8555-555555555555", name: "Weekend deal", lifecycle: "DRAFT", status: "DRAFT", publishedRevision: null, version: 1 };
    fetchMock.mockImplementation((input, init) => String(input).startsWith("/api/promotions/list")
      ? json(page([basePromotion, draft]))
      : defaultFetch(input, init));
    render(<PromotionWorkspace />);

    expect(screen.getByRole("button", { name: "Create promotion" })).toBeInTheDocument();
    expect(await screen.findByRole("button", { name: "Edit Happy Hour" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Pause Happy Hour" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Publish Weekend deal" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Edit Happy Hour" }));
    expect(await screen.findByRole("heading", { name: "Edit Happy Hour" })).toBeInTheDocument();
    expect(screen.getByLabelText("Promotion name")).toHaveValue("Happy Hour");
  });

  it("marks an edited campaign's row as unpublished and names the revision diners still get", async () => {
    const edited = { ...basePromotion, name: "Happy Hour", currentRevision: 2, publishedRevision: 1, version: 5 };
    const pausedEdit = {
      ...basePromotion,
      id: "99999999-9999-4999-8999-999999999999",
      name: "Paused deal",
      lifecycle: "PAUSED",
      status: "PAUSED",
      currentRevision: 3,
      publishedRevision: 2,
    };
    const archived = {
      ...basePromotion,
      id: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      name: "Archived deal",
      lifecycle: "ARCHIVED",
      status: "ENDED",
      currentRevision: 4,
      publishedRevision: 3,
    };
    fetchMock.mockImplementation((input, init) => String(input).startsWith("/api/promotions/list")
      ? json(page([edited, pausedEdit, archived]))
      : defaultFetch(input, init));

    render(<PromotionWorkspace />);

    const live = (await screen.findByText("Happy Hour")).closest(".qp-promotion__name") as HTMLElement;
    expect(within(live).getByText("Unpublished")).toBeInTheDocument();
    expect(live).toHaveTextContent(/Diners keep published revision 1 until you publish changes\./);
    expect(screen.getByRole("button", { name: "Publish changes to Happy Hour" })).toBeInTheDocument();

    const paused = screen.getByText("Paused deal").closest(".qp-promotion__name") as HTMLElement;
    expect(paused).toHaveTextContent(/Revision 2 is the published version, paused for diners\./);

    const ended = screen.getByText("Archived deal").closest(".qp-promotion__name") as HTMLElement;
    expect(within(ended).queryByText("Unpublished")).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Publish changes to Archived deal" })).not.toBeInTheDocument();
  });

  it("summarizes one-time, weekday, weekend, and multiple-window schedules in Manila time", async () => {
    const weekday = {
      ...basePromotion,
      id: "55555555-5555-4555-8555-555555555555",
      name: "Weekday happy hour",
      schedules: ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY"].map((dayOfWeek) => ({ dayOfWeek, startsAt: "14:00:00", endsAt: "17:00:00" })),
    };
    const weekend = {
      ...basePromotion,
      id: "66666666-6666-4666-8666-666666666666",
      name: "Weekend deal",
      schedules: ["SATURDAY", "SUNDAY"].map((dayOfWeek) => ({ dayOfWeek, startsAt: "00:00:00", endsAt: "23:59:59" })),
    };
    const multiple = {
      ...basePromotion,
      id: "77777777-7777-4777-8777-777777777777",
      name: "Split windows",
      schedules: [
        { dayOfWeek: "MONDAY", startsAt: "14:00:00", endsAt: "17:00:00" },
        { dayOfWeek: "TUESDAY", startsAt: "11:00:00", endsAt: "13:00:00" },
      ],
    };
    const nearMidnight = {
      ...basePromotion,
      id: "99999999-9999-4999-8999-999999999999",
      name: "Near-midnight deal",
      schedules: [{ dayOfWeek: "FRIDAY", startsAt: "00:00:00", endsAt: "23:59:00" }],
    };
    fetchMock.mockImplementation((input, init) => String(input).startsWith("/api/promotions/list")
      ? json(page([basePromotion, weekday, weekend, multiple, nearMidnight]))
      : defaultFetch(input, init));
    render(<PromotionWorkspace />);

    await screen.findByText("Happy Hour");
    const schedules = [...document.querySelectorAll<HTMLElement>('[data-label="Schedule"]')];
    expect(schedules[0]).toHaveTextContent("Dec 1, 2026, 12:00 AM – Dec 31, 2026, 11:59 PM");
    expect(schedules[1]).toHaveTextContent("Mon–Fri, 2:00 PM–5:00 PM");
    expect(schedules[2]).toHaveTextContent("Weekend, 12:00 AM–11:59:59 PM");
    expect(schedules[2]).not.toHaveTextContent("All day");
    expect(schedules[3]).toHaveTextContent("Mon, 2:00 PM–5:00 PM; Tue, 11:00 AM–1:00 PM");
    expect(schedules[4]).toHaveTextContent("Fri, 12:00 AM–11:59 PM");
    expect(schedules[4]).not.toHaveTextContent("All day");
  });

  it("publishes the latest saved revision of a live campaign", async () => {
    const edited = { ...basePromotion, currentRevision: 2, publishedRevision: 1, version: 5 };
    let listCalls = 0;
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.startsWith("/api/promotions/list")) {
        listCalls += 1;
        return json(page([listCalls === 1 ? basePromotion : edited]));
      }
      if (url === `/api/promotions/${PROMOTION_ID}` && init?.method === "PUT") return json(edited);
      if (url === `/api/promotions/${PROMOTION_ID}/publish` && init?.method === "POST") return json({ ...edited, publishedRevision: 2, version: 6 });
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);

    fireEvent.click(await screen.findByRole("button", { name: "Edit Happy Hour" }));
    fireEvent.click(await screen.findByRole("button", { name: "Save changes" }));
    fireEvent.click(await screen.findByRole("button", { name: "Publish changes to Happy Hour" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(
      `/api/promotions/${PROMOTION_ID}/publish`,
      expect.objectContaining({ method: "POST", body: JSON.stringify({ expectedVersion: 5 }) }),
    ));
  });

  it("loads later campaign pages without replacing earlier results", async () => {
    const later = { ...basePromotion, id: "55555555-5555-4555-8555-555555555555", name: "Later campaign" };
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.includes("page=0")) return json(page([basePromotion], 0, 2, 2));
      if (url.includes("page=1")) return json(page([later], 1, 2, 2));
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);

    expect(await screen.findByText("Happy Hour")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Load more promotions" }));
    expect(await screen.findByText("Later campaign")).toBeInTheDocument();
    expect(screen.getByText("Happy Hour")).toBeInTheDocument();
  });

  it("keeps archived campaign history read-only", async () => {
    const archived = { ...basePromotion, lifecycle: "ARCHIVED", status: "ENDED", name: "Past campaign" };
    fetchMock.mockImplementation((input, init) => String(input).startsWith("/api/promotions/list")
      ? json(page([archived]))
      : defaultFetch(input, init));
    render(<PromotionWorkspace />);

    expect(await screen.findByText("Past campaign")).toBeInTheDocument();
    expect(screen.getByText("Archived")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Edit Past campaign" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Archive Past campaign" })).not.toBeInTheDocument();
  });

  it.each([
    ["Publish", { ...basePromotion, lifecycle: "DRAFT", status: "DRAFT", publishedRevision: null }, "publish"],
    ["Resume", { ...basePromotion, lifecycle: "PAUSED", status: "PAUSED" }, "resume"],
  ] as const)("shows an actionable promo-code conflict for %s without claiming the version is stale", async (_label, promotion, action) => {
    let listCalls = 0;
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.startsWith("/api/promotions/list")) { listCalls += 1; return json(page([promotion])); }
      if (url === `/api/promotions/${PROMOTION_ID}/${action}` && init?.method === "POST") {
        return json({
          type: "urn:quickdish:problem:promotion-code-conflict",
          title: "Promotion could not be activated.",
          status: 409,
          errors: [{ field: "code", message: "Another active promotion already uses this code." }],
        }, 409);
      }
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: new RegExp(`^${action}`, "i") }));

    expect(await screen.findByRole("status")).toHaveTextContent("Another active promotion already uses this code");
    expect(screen.getByRole("status")).not.toHaveTextContent("changed since you opened it");
    expect(listCalls).toBe(1);
  });

  it("refreshes the list and explains when a stale version rejects an action", async () => {
    let listCalls = 0;
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.startsWith("/api/promotions/list")) { listCalls += 1; return json(page([basePromotion])); }
      if (url === `/api/promotions/${PROMOTION_ID}/pause` && init?.method === "POST") return json({
        type: "urn:quickdish:problem:promotion-stale",
        title: "Promotion changed.",
        status: 409,
        errors: [{ field: "promotion", message: "The promotion changed. Refresh and try again." }],
      }, 409);
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: "Pause Happy Hour" }));
    expect(await screen.findByRole("status")).toHaveTextContent("changed since you opened it");
    await waitFor(() => expect(listCalls).toBe(2));
  });

  it("reloads the current campaign after a stale edit save", async () => {
    const latest = { ...basePromotion, name: "Happy Hour updated elsewhere", version: 5 };
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.startsWith("/api/promotions/list")) return json(page([basePromotion]));
      if (url === `/api/promotions/${PROMOTION_ID}` && init?.method === "PUT") return json({
        type: "urn:quickdish:problem:promotion-stale",
        title: "Promotion changed.",
        status: 409,
        errors: [{ field: "promotion", message: "The promotion changed. Refresh and try again." }],
      }, 409);
      if (url === `/api/promotions/${PROMOTION_ID}` && (!init?.method || init.method === "GET")) return json(latest);
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: "Edit Happy Hour" }));
    fireEvent.change(screen.getByLabelText("Promotion name"), { target: { value: "Unsaved local name" } });
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("latest version has been loaded");
    expect(screen.getByRole("alert")).toHaveTextContent("unsaved changes were not saved");
    await waitFor(() => expect(screen.getByLabelText("Promotion name")).toHaveValue("Happy Hour updated elsewhere"));
  });

  it("requires explicit confirmation before archiving", async () => {
    fetchMock.mockImplementation((input, init) => String(input).startsWith("/api/promotions/list")
      ? json(page([basePromotion]))
      : defaultFetch(input, init));
    render(<PromotionWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: "Archive Happy Hour" }));
    const dialog = screen.getByRole("dialog", { name: "Archive Happy Hour?" });
    expect(fetchMock).not.toHaveBeenCalledWith(`/api/promotions/${PROMOTION_ID}/archive`, expect.anything());
    fireEvent.click(within(dialog).getByRole("button", { name: "Archive promotion" }));
    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(
      `/api/promotions/${PROMOTION_ID}/archive`,
      expect.objectContaining({ method: "POST", body: JSON.stringify({ expectedVersion: 4 }) }),
    ));
  });
});

describe("PromotionBuilder", () => {
  it("presents the required progressive sequence with labelled controls and no deferred targeting", async () => {
    await openBuilder();
    expect(screen.getAllByRole("heading", { level: 3 }).map((heading) => heading.textContent)).toEqual([
      "Offer", "Conditions", "Menu & tables", "Schedule", "Limits", "Combination", "Compliance", "Review",
    ]);
    expect(screen.getByLabelText("Promotion name")).toBeInTheDocument();
    expect(screen.getByRole("radio", { name: /^Percentage discount/ })).toBeInTheDocument();
    expect(screen.getByRole("radio", { name: /^Fixed amount discount/ })).toBeInTheDocument();
    expect(screen.getByRole("radio", { name: "Automatic" })).toBeInTheDocument();
    expect(screen.getByRole("radio", { name: "Promo code" })).toBeInTheDocument();
    expect(screen.queryByText(/branch/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/per customer/i)).not.toBeInTheDocument();
    expect(document.querySelector("[tabindex]:not([tabindex='-1'])")).toBeNull();
  });

  it("converts peso decimals to exact centavos and submits normalized targeting and schedules", async () => {
    await openBuilder();
    await fillRequiredPromotion();
    fireEvent.change(screen.getByLabelText("Percentage off"), { target: { value: "20.5" } });
    fireEvent.change(screen.getByLabelText("Maximum discount (PHP)"), { target: { value: "300.25" } });
    fireEvent.change(screen.getByLabelText("Minimum spend (PHP)"), { target: { value: "500.50" } });
    fireEvent.click(screen.getByRole("radio", { name: "Promo code" }));
    fireEvent.change(screen.getByRole("textbox", { name: "Promo code" }), { target: { value: " quick100 " } });
    expect(screen.getByText("Customers enter QUICK100")).toBeInTheDocument();

    fireEvent.click(await screen.findByRole("checkbox", { name: "Exclude Classic Burger" }));
    fireEvent.click(screen.getByRole("checkbox", { name: "Exclude Burgers category" }));
    fireEvent.click(screen.getByRole("checkbox", { name: "Include Table 8" }));
    fireEvent.click(screen.getByRole("checkbox", { name: "Use recurring hours" }));
    fireEvent.change(screen.getByLabelText("Schedule 1 start"), { target: { value: "14:00" } });
    fireEvent.change(screen.getByLabelText("Schedule 1 end"), { target: { value: "17:00" } });
    fireEvent.click(screen.getByRole("button", { name: "Save draft" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith("/api/promotions/create", expect.objectContaining({ method: "POST" })));
    const call = fetchMock.mock.calls.find(([url, init]) => url === "/api/promotions/create" && init?.method === "POST");
    expect(call).toBeDefined();
    expect(JSON.parse(String(call?.[1]?.body))).toEqual({
      name: "Barkada savings",
      type: "PERCENTAGE",
      activation: "PROMO_CODE",
      code: "QUICK100",
      stacking: "EXCLUSIVE",
      priority: 10,
      startsAt: "2026-12-01T00:00:00+08:00",
      endsAt: "2026-12-31T23:59:00+08:00",
      minimumSpendCentavos: 50050,
      reward: { percentageBasisPoints: 2050, fixedDiscountCentavos: null, maximumDiscountCentavos: 30025, buyQuantity: null, qualifierScope: null, rewardQuantity: null, rewardProductId: null, rewardDiscountBasisPoints: null, bundlePriceCentavos: null, bundleGroups: null },
      includeAddOns: false,
      targets: [
        { purpose: "EXCLUDE", type: "PRODUCT", targetId: PRODUCT_ID },
        { purpose: "EXCLUDE", type: "CATEGORY", targetId: CATEGORY_ID },
        { purpose: "INCLUDE", type: "TABLE", targetId: TABLE_ID },
      ],
      schedules: [{ dayOfWeek: "MONDAY", startsAt: "14:00:00", endsAt: "17:00:00" }],
      usageLimits: { maximumRedemptions: null, maximumBudgetCentavos: null },
      compliance: { permitRequirement: "NOT_SURE", agency: null, permitNumber: null, validFrom: null, validUntil: null },
    });
  });

  it("preserves usage limits and valid target rules outside the core builder while editing", async () => {
    const configured = {
      ...basePromotion,
      usageLimits: { maximumRedemptions: 100, maximumBudgetCentavos: 1_000_000 },
      targets: [
        { purpose: "INCLUDE", type: "PRODUCT", targetId: SECOND_PRODUCT_ID },
        { purpose: "INCLUDE", type: "CATEGORY", targetId: SECOND_CATEGORY_ID },
        { purpose: "EXCLUDE", type: "TABLE", targetId: SECOND_TABLE_ID },
      ],
    };
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.startsWith("/api/promotions/list")) return json(page([configured]));
      if (url === `/api/promotions/${PROMOTION_ID}` && init?.method === "PUT") return json({ ...configured, version: 5 });
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: "Edit Happy Hour" }));
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(`/api/promotions/${PROMOTION_ID}`, expect.objectContaining({ method: "PUT" })));
    const call = fetchMock.mock.calls.find(([url, init]) => url === `/api/promotions/${PROMOTION_ID}` && init?.method === "PUT");
    expect(JSON.parse(String(call?.[1]?.body))).toEqual(expect.objectContaining({
      usageLimits: { maximumRedemptions: 100, maximumBudgetCentavos: 1_000_000 },
      targets: [
        { purpose: "INCLUDE", type: "PRODUCT", targetId: SECOND_PRODUCT_ID },
        { purpose: "INCLUDE", type: "CATEGORY", targetId: SECOND_CATEGORY_ID },
        { purpose: "EXCLUDE", type: "TABLE", targetId: SECOND_TABLE_ID },
      ],
    }));
  });

  it("shows unavailable included product and category targets until they are explicitly removed", async () => {
    const configured = {
      ...basePromotion,
      targets: [
        { purpose: "INCLUDE", type: "PRODUCT", targetId: SECOND_PRODUCT_ID },
        { purpose: "INCLUDE", type: "CATEGORY", targetId: SECOND_CATEGORY_ID },
        { purpose: "EXCLUDE", type: "TABLE", targetId: SECOND_TABLE_ID },
      ],
    };
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.startsWith("/api/promotions/list")) return json(page([configured]));
      if (url === `/api/promotions/${PROMOTION_ID}` && init?.method === "PUT") return json({ ...configured, targets: [], version: 5 });
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: "Edit Happy Hour" }));

    fireEvent.click(await screen.findByRole("button", { name: `Remove unavailable included product target ${SECOND_PRODUCT_ID}` }));
    fireEvent.click(screen.getByRole("button", { name: `Remove unavailable included category target ${SECOND_CATEGORY_ID}` }));
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(`/api/promotions/${PROMOTION_ID}`, expect.objectContaining({ method: "PUT" })));
    const call = fetchMock.mock.calls.find(([url, init]) => url === `/api/promotions/${PROMOTION_ID}` && init?.method === "PUT");
    expect(JSON.parse(String(call?.[1]?.body))).toEqual(expect.objectContaining({
      targets: [{ purpose: "EXCLUDE", type: "TABLE", targetId: SECOND_TABLE_ID }],
    }));
  });

  it("shows selected unavailable product and category targets until they are explicitly removed", async () => {
    const configured = {
      ...basePromotion,
      targets: [
        { purpose: "EXCLUDE", type: "PRODUCT", targetId: SECOND_PRODUCT_ID },
        { purpose: "EXCLUDE", type: "CATEGORY", targetId: SECOND_CATEGORY_ID },
      ],
    };
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.startsWith("/api/promotions/list")) return json(page([configured]));
      if (url === `/api/promotions/${PROMOTION_ID}` && init?.method === "PUT") return json({ ...configured, targets: [], version: 5 });
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: "Edit Happy Hour" }));

    fireEvent.click(await screen.findByRole("button", { name: `Remove unavailable product target ${SECOND_PRODUCT_ID}` }));
    fireEvent.click(screen.getByRole("button", { name: `Remove unavailable category target ${SECOND_CATEGORY_ID}` }));
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(`/api/promotions/${PROMOTION_ID}`, expect.objectContaining({ method: "PUT" })));
    const call = fetchMock.mock.calls.find(([url, init]) => url === `/api/promotions/${PROMOTION_ID}` && init?.method === "PUT");
    expect(JSON.parse(String(call?.[1]?.body)).targets).toEqual([]);
  });

  it("loads every target page so later choices remain reachable", async () => {
    const secondProduct = { ...productPage.items[0], id: SECOND_PRODUCT_ID, categoryId: SECOND_CATEGORY_ID, name: "Second-page noodles" };
    const secondCategory = { ...categoryPage.items[0], id: SECOND_CATEGORY_ID, name: "Noodles" };
    const secondTable = { ...tablePage.items[0], id: SECOND_TABLE_ID, label: "Table 108" };
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.startsWith("/api/catalog/categories")) return json(url.includes("page=1") ? page([secondCategory], 1, 2, 2) : page(categoryPage.items, 0, 2, 2));
      if (url.startsWith("/api/catalog/products")) return json(url.includes("page=1") ? page([secondProduct], 1, 2, 2) : page(productPage.items, 0, 2, 2));
      if (url.startsWith("/api/tables/list")) return json(url.includes("page=1") ? page([secondTable], 1, 2, 2) : page(tablePage.items, 0, 2, 2));
      return defaultFetch(input, init);
    });

    await openBuilder();
    expect(await screen.findByRole("checkbox", { name: "Exclude Second-page noodles" })).toBeInTheDocument();
    expect(screen.getByRole("checkbox", { name: "Exclude Noodles category" })).toBeInTheDocument();
    expect(screen.getByRole("checkbox", { name: "Include Table 108" })).toBeInTheDocument();
  });

  it("round-trips Manila instants and preserves seconds in different recurring windows", async () => {
    const scheduled = {
      ...basePromotion,
      startsAt: "2026-11-30T16:00:45Z",
      endsAt: "2026-12-31T15:59:30Z",
      schedules: [
        { dayOfWeek: "MONDAY", startsAt: "14:00:30", endsAt: "17:00:45" },
        { dayOfWeek: "MONDAY", startsAt: "22:00:15", endsAt: "23:59:30" },
        { dayOfWeek: "TUESDAY", startsAt: "00:00:20", endsAt: "02:00:40" },
      ],
    };
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.startsWith("/api/promotions/list")) return json(page([scheduled]));
      if (url === `/api/promotions/${PROMOTION_ID}` && init?.method === "PUT") return json({ ...scheduled, version: 5 });
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: "Edit Happy Hour" }));

    expect(screen.getByLabelText("Starts")).toHaveValue("2026-12-01T00:00:45.000");
    expect(screen.getByLabelText("Ends")).toHaveValue("2026-12-31T23:59:30.000");
    expect(screen.getByLabelText("Starts")).toHaveAttribute("step", "1");
    expect(screen.getByLabelText("Schedule 1 day")).toHaveValue("MONDAY");
    expect(screen.getByLabelText("Schedule 1 start")).toHaveValue("14:00:30");
    expect(screen.getByLabelText("Schedule 2 start")).toHaveValue("22:00:15");
    expect(screen.getByLabelText("Schedule 3 day")).toHaveValue("TUESDAY");
    expect(screen.getByLabelText("Schedule 3 end")).toHaveValue("02:00:40");
    expect(screen.getByLabelText("Schedule 1 start")).toHaveAttribute("step", "1");
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(`/api/promotions/${PROMOTION_ID}`, expect.objectContaining({ method: "PUT" })));
    const call = fetchMock.mock.calls.find(([url, init]) => url === `/api/promotions/${PROMOTION_ID}` && init?.method === "PUT");
    expect(JSON.parse(String(call?.[1]?.body))).toEqual(expect.objectContaining({
      startsAt: "2026-12-01T00:00:45+08:00",
      endsAt: "2026-12-31T23:59:30+08:00",
      schedules: scheduled.schedules,
      expectedVersion: 4,
    }));
  });

  it("adds a second same-day recurring row to split overnight hours", async () => {
    await openBuilder();
    await fillRequiredPromotion();
    fireEvent.click(screen.getByRole("checkbox", { name: "Use recurring hours" }));
    fireEvent.change(screen.getByLabelText("Schedule 1 start"), { target: { value: "22:00" } });
    fireEvent.change(screen.getByLabelText("Schedule 1 end"), { target: { value: "23:59" } });
    fireEvent.click(screen.getByRole("button", { name: "Add recurring window" }));
    fireEvent.change(screen.getByLabelText("Schedule 2 day"), { target: { value: "TUESDAY" } });
    fireEvent.change(screen.getByLabelText("Schedule 2 start"), { target: { value: "00:00" } });
    fireEvent.change(screen.getByLabelText("Schedule 2 end"), { target: { value: "02:00" } });
    fireEvent.click(screen.getByRole("button", { name: "Save draft" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith("/api/promotions/create", expect.objectContaining({ method: "POST" })));
    const call = fetchMock.mock.calls.find(([url, init]) => url === "/api/promotions/create" && init?.method === "POST");
    expect(JSON.parse(String(call?.[1]?.body)).schedules).toEqual([
      { dayOfWeek: "MONDAY", startsAt: "22:00:00", endsAt: "23:59:00" },
      { dayOfWeek: "TUESDAY", startsAt: "00:00:00", endsAt: "02:00:00" },
    ]);
  });

  it.each([
    ["Minimum spend (PHP)", "Minimum spend"],
    ["Maximum discount (PHP)", "Maximum discount"],
    ["Fixed discount (PHP)", "Fixed discount"],
  ] as const)("rejects %s above the API centavo limit", async (fieldLabel, messageLabel) => {
    await openBuilder();
    await fillRequiredPromotion();
    if (fieldLabel === "Fixed discount (PHP)") fireEvent.click(screen.getByRole("radio", { name: /^Fixed amount discount/ }));
    fireEvent.change(screen.getByLabelText(fieldLabel), { target: { value: "1000000.01" } });
    fireEvent.click(screen.getByRole("button", { name: "Save draft" }));

    expect(await screen.findByRole("alert")).toHaveTextContent(`${messageLabel} must not exceed ₱1,000,000.`);
    expect(fetchMock).not.toHaveBeenCalledWith("/api/promotions/create", expect.anything());
  });

  it("prevents overnight recurring windows and explains how to split them", async () => {
    await openBuilder();
    await fillRequiredPromotion();
    fireEvent.click(screen.getByRole("checkbox", { name: "Use recurring hours" }));
    fireEvent.change(screen.getByLabelText("Schedule 1 start"), { target: { value: "22:00" } });
    fireEvent.change(screen.getByLabelText("Schedule 1 end"), { target: { value: "02:00" } });
    fireEvent.click(screen.getByRole("button", { name: "Save draft" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Recurring hours cannot cross midnight");
    expect(screen.getByRole("alert")).toHaveTextContent(/split the hours into two schedules/i);
    expect(fetchMock).not.toHaveBeenCalledWith("/api/promotions/create", expect.anything());
  });

  it("recovers a saved server draft for continued editing", async () => {
    const draft = { ...basePromotion, name: "Recovered lunch deal", type: "FIXED_AMOUNT", lifecycle: "DRAFT", status: "DRAFT", publishedRevision: null, version: 2 };
    fetchMock.mockImplementation((input, init) => String(input).startsWith("/api/promotions/list")
      ? json(page([draft]))
      : defaultFetch(input, init));
    render(<PromotionWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: "Edit Recovered lunch deal" }));
    expect(screen.getByLabelText("Promotion name")).toHaveValue("Recovered lunch deal");
    expect(screen.getByText("Recovered your saved promotion draft.")).toHaveAttribute("role", "status");
  });

  it("shows server validation messages and the compliance reminder with official guidance", async () => {
    fetchMock.mockImplementation((input, init) => {
      if (String(input) === "/api/promotions/create" && init?.method === "POST") {
        return json({
          type: "urn:quickdish:problem:promotion-code-conflict",
          title: "Promotion could not be activated.",
          status: 409,
          errors: [{ field: "code", message: "That promo code is already in use." }],
        }, 409);
      }
      return defaultFetch(input, init);
    });
    await openBuilder();
    await fillRequiredPromotion();
    fireEvent.click(screen.getByRole("button", { name: "Save draft" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("That promo code is already in use");
    expect(screen.getByText(/Depending on the structure and scope of this promotion/)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "View official DTI sales promotion guidance" })).toHaveAttribute("href", expect.stringContaining("dti.gov.ph"));
    expect(screen.queryByText(/permit is required/i)).not.toBeInTheDocument();
  });
});
