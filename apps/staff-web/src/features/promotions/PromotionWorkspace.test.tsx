import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { PromotionWorkspace } from "./PromotionWorkspace";

const PROMOTION_ID = "11111111-1111-4111-8111-111111111111";
const PRODUCT_ID = "22222222-2222-4222-8222-222222222222";
const CATEGORY_ID = "33333333-3333-4333-8333-333333333333";
const TABLE_ID = "44444444-4444-4444-8444-444444444444";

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
  usage: { redemptions: 38, discountCentavos: 745000 },
  compliance: { permitRequirement: "NOT_SURE", agency: null, permitNumber: null, validFrom: null, validUntil: null },
  currentRevision: 1,
  publishedRevision: 1,
  version: 4,
  createdAt: "2026-11-20T08:00:00Z",
  updatedAt: "2026-11-30T08:00:00Z",
} as const;

const page = (items: object[] = []) => ({ items, page: 0, size: 50, totalElements: items.length, totalPages: items.length ? 1 : 0 });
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
  imageId: null,
  imageUrl: null,
  modifierGroups: [],
}]);
const categoryPage = page([{ id: CATEGORY_ID, name: "Burgers", position: 0, available: true }]);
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

  it("offers create, edit, publish, and pause actions for the relevant lifecycle", async () => {
    const draft = { ...basePromotion, id: "55555555-5555-4555-8555-555555555555", name: "Weekend deal", lifecycle: "DRAFT", status: "DRAFT", publishedRevision: null, version: 1 };
    fetchMock.mockImplementation((input, init) => String(input).startsWith("/api/promotions/list")
      ? json(page([basePromotion, draft]))
      : defaultFetch(input, init));
    render(<PromotionWorkspace />);

    expect(await screen.findByRole("button", { name: "Create promotion" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Edit Happy Hour" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Pause Happy Hour" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Publish Weekend deal" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Edit Happy Hour" }));
    expect(await screen.findByRole("heading", { name: "Edit Happy Hour" })).toBeInTheDocument();
    expect(screen.getByLabelText("Promotion name")).toHaveValue("Happy Hour");
  });

  it("refreshes the list and explains when a stale version rejects an action", async () => {
    let listCalls = 0;
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.startsWith("/api/promotions/list")) { listCalls += 1; return json(page([basePromotion])); }
      if (url === `/api/promotions/${PROMOTION_ID}/pause` && init?.method === "POST") return json({ title: "Promotion changed" }, 409);
      return defaultFetch(input, init);
    });
    render(<PromotionWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: "Pause Happy Hour" }));
    expect(await screen.findByRole("status")).toHaveTextContent("changed since you opened it");
    await waitFor(() => expect(listCalls).toBe(2));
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
      "Offer", "Conditions", "Menu & tables", "Schedule", "Combination", "Compliance", "Review",
    ]);
    expect(screen.getByLabelText("Promotion name")).toBeInTheDocument();
    expect(screen.getByRole("radio", { name: "Percentage discount" })).toBeInTheDocument();
    expect(screen.getByRole("radio", { name: "Fixed amount discount" })).toBeInTheDocument();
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
    fireEvent.click(screen.getByRole("checkbox", { name: "Monday" }));
    fireEvent.change(screen.getByLabelText("Recurring start"), { target: { value: "14:00" } });
    fireEvent.change(screen.getByLabelText("Recurring end"), { target: { value: "17:00" } });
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
      reward: { percentageBasisPoints: 2050, fixedDiscountCentavos: null, maximumDiscountCentavos: 30025 },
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

  it("prevents overnight recurring windows and explains how to split them", async () => {
    await openBuilder();
    await fillRequiredPromotion();
    fireEvent.click(screen.getByRole("checkbox", { name: "Use recurring hours" }));
    fireEvent.click(screen.getByRole("checkbox", { name: "Monday" }));
    fireEvent.change(screen.getByLabelText("Recurring start"), { target: { value: "22:00" } });
    fireEvent.change(screen.getByLabelText("Recurring end"), { target: { value: "02:00" } });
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
        return json({ title: "Promotion could not be saved.", errors: { code: "That promo code is already in use." } }, 409);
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
