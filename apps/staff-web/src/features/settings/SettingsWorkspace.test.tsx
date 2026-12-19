import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SettingsWorkspace } from "./SettingsWorkspace";
import type { RestaurantSettings } from "./settings-view";

const fetchMock = vi.fn<typeof fetch>();
const UPLOADED_LOGO = "1c8f5b63-4d2e-4a7b-8e1f-6b9d3c2a8f01";

const OPEN: RestaurantSettings = {
  name: "Casa Verde",
  slug: "casa-verde",
  orderingMode: "PAY_PER_ORDER",
  logoImageId: null,
  openingHours: [{ dayOfWeek: 1, opensAt: "11:00", closesAt: "22:00" }],
  timeZone: "Asia/Manila",
  serviceChargeRateBasisPoints: 0,
  openNow: true,
  paymentMethods: { supported: ["card", "gcash", "qrph"], selected: null, effective: ["card", "gcash", "qrph"] },
  ordering: { acceptingOrders: true, pausedAt: null, note: null, updatedAt: "2026-12-11T03:00:00Z" },
  tax: {
    vatRegistration: "VAT_REGISTERED",
    registeredName: "Casa Verde Food Corporation",
    tin: "123-456-789-000",
    businessAddress: "12 Mabini Street, Cebu City",
    branchCode: "0001",
    birPermit: null,
    invoiceSeries: null,
    birPermitNumber: null,
    birPermitIssuedOn: null,
    birPermitValidUntil: null,
    birMin: null,
    birSerialNumber: null,
    birAccreditationNumber: null,
    invoiceSeriesPrefix: null,
    invoiceSeriesStart: 1,
    invoiceSeriesEnd: null,
    invoiceSeriesLocked: false,
    invoiceSeriesExhausted: false,
    official: false,
  },
  privacy: {
    claimEvidenceRetentionDays: 1825,
    staffChangeRetentionDays: 1095,
    dsrRecordRetentionDays: 1095,
    dpo: { name: "Ana Reyes", email: "dpo@casaverde.example", phone: null },
    npcRegistrationNumber: null,
    consentRequiredFrom: "2026-12-18T03:00:00Z",
    noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0",
    noticePublishedAt: "2026-12-11T03:00:00Z",
    claimsWithoutConsentCount: 0,
    claimsWithPurgedEvidenceCount: 0,
    auditTrailRetention: "kept for ten years",
  },  updatedAt: "2026-12-11T03:00:00Z",
};

const SAVED_TAX = {
  vatRegistration: "VAT_REGISTERED",
  registeredName: "Casa Verde Food Corporation",
  tin: "123456789000",
  businessAddress: "12 Mabini Street, Cebu City",
  branchCode: "0001",
  birPermit: null,
  invoiceSeries: null,
  birPermitNumber: null,
  birPermitIssuedOn: null,
  birPermitValidUntil: null,
  birMin: null,
  birSerialNumber: null,
  birAccreditationNumber: null,
  invoiceSeriesPrefix: null,
  invoiceSeriesStart: 1,
  invoiceSeriesEnd: null,
};

const PAUSED: RestaurantSettings = {
  ...OPEN,
  ordering: {
    acceptingOrders: false,
    pausedAt: "2026-12-11T11:42:00Z",
    note: "We're catching up on orders.",
    updatedAt: "2026-12-11T11:42:00Z",
  },
};

const json = (body: unknown, status = 200) =>
  Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));

function routeFetch(settings: RestaurantSettings = OPEN) {
  fetchMock.mockImplementation((input, init) => {
    const url = String(input);
    const method = init?.method ?? "GET";
    if (url === "/api/settings/current" && method === "GET") return json(settings);
    // The stations card loads its own list; this suite is about the settings document, so it stays empty.
    if (url === "/api/kitchen/stations") return json({ stations: [] });
    if (url === "/api/settings/current" && method === "PUT") return json(settings);
    if (url === "/api/settings/ordering/pause") return json(PAUSED.ordering);
    if (url === "/api/settings/ordering/resume") return json(OPEN.ordering);
    if (url === "/api/catalog/product-images") {
      return json({ id: UPLOADED_LOGO, url: `/api/public/v1/product-images/${UPLOADED_LOGO}`, contentType: "image/png", sizeBytes: 1024, width: 64, height: 64 }, 201);
    }
    return json({ title: "unexpected" }, 500);
  });
}

function callsTo(path: string, method = "GET") {
  return fetchMock.mock.calls.filter(([input, init]) => String(input) === path && (init?.method ?? "GET") === method);
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("the settings workspace", () => {
  it("loads once and shows the profile, the hours, the methods and the switch", async () => {
    routeFetch();
    render(<SettingsWorkspace />);

    expect(await screen.findByRole("heading", { level: 1, name: "Restaurant settings" })).toBeInTheDocument();
    expect(await screen.findByLabelText("Restaurant name")).toHaveValue("Casa Verde");
    expect(screen.getByText("Your ordering code stays casa-verde, so printed QR codes keep working.")).toBeInTheDocument();
    expect(screen.getByText("You're accepting orders.")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Pause ordering" })).toBeEnabled();
    expect(screen.getByLabelText("Monday window 1 opens at")).toHaveValue("11:00");
    expect(screen.getByLabelText("Monday window 1 closes at")).toHaveValue("22:00");
    expect(within(screen.getByRole("group", { name: "Payment methods to offer at checkout" }))
      .getAllByRole("checkbox")).toHaveLength(3);
    expect(screen.getByText("Your PayMongo setup supports Card, GCash and QR Ph.")).toBeInTheDocument();
    expect(callsTo("/api/settings/current")).toHaveLength(1);
  });

  it("says what went wrong and offers one way out when the load fails", async () => {
    fetchMock.mockImplementation(() => json({ title: "nope" }, 500));
    render(<SettingsWorkspace />);

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Settings could not load");
    routeFetch();
    fireEvent.click(within(alert).getByRole("button", { name: "Try again" }));
    expect(await screen.findByLabelText("Restaurant name")).toHaveValue("Casa Verde");
  });

  it("shows a paused restaurant as paused, with its message and when it happened", async () => {
    routeFetch(PAUSED);
    render(<SettingsWorkspace />);

    expect(await screen.findByText("Ordering is paused.")).toBeInTheDocument();
    expect(screen.getByText(/Paused at 7:42\s?PM/i)).toBeInTheDocument();
    expect(screen.getByText("Diners see: We're catching up on orders.")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Resume ordering" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Pause ordering" })).not.toBeInTheDocument();
  });

  it("asks before pausing, and only then calls the pause operation", async () => {
    routeFetch();
    render(<SettingsWorkspace />);
    fireEvent.change(await screen.findByLabelText("Message for diners"), { target: { value: "  We're catching up on orders.  " } });

    fireEvent.click(screen.getByRole("button", { name: "Pause ordering" }));
    const dialog = await screen.findByRole("dialog");
    expect(dialog).toHaveTextContent("Diners can still browse your menu");
    fireEvent.click(within(dialog).getByRole("button", { name: "Keep ordering open" }));
    expect(callsTo("/api/settings/ordering/pause", "POST")).toHaveLength(0);

    fireEvent.click(screen.getByRole("button", { name: "Pause ordering" }));
    fireEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Pause ordering" }));

    await waitFor(() => expect(callsTo("/api/settings/ordering/pause", "POST")).toHaveLength(1));
    expect(JSON.parse(String(callsTo("/api/settings/ordering/pause", "POST")[0]![1]!.body)))
      .toEqual({ note: "We're catching up on orders." });
    expect(await screen.findByText("Ordering is paused.")).toBeInTheDocument();
    expect(screen.getByRole("status")).toHaveTextContent("Ordering is paused. Diners can still browse your menu.");
  });

  it("resumes in one tap and says so", async () => {
    routeFetch(PAUSED);
    render(<SettingsWorkspace />);

    fireEvent.click(await screen.findByRole("button", { name: "Resume ordering" }));

    await waitFor(() => expect(callsTo("/api/settings/ordering/resume", "POST")).toHaveLength(1));
    expect(await screen.findByText("You're accepting orders.")).toBeInTheDocument();
    expect(screen.getByRole("status")).toHaveTextContent("Ordering is open again.");
  });

  it("refuses to send a note the server would reject", async () => {
    routeFetch();
    render(<SettingsWorkspace />);

    fireEvent.change(await screen.findByLabelText("Message for diners"), { target: { value: "x".repeat(141) } });

    expect(screen.getByRole("alert")).toHaveTextContent("Keep the note to 140 characters.");
    expect(screen.getByRole("button", { name: "Pause ordering" })).toBeDisabled();
  });

  it("saves exactly the edited document and never the switch", async () => {
    routeFetch();
    render(<SettingsWorkspace />);
    fireEvent.change(await screen.findByLabelText("Restaurant name"), { target: { value: "Casa Verde Kitchen" } });
    fireEvent.change(screen.getByLabelText("Monday window 1 closes at"), { target: { value: "23:00" } });
    fireEvent.click(within(screen.getByRole("group", { name: "Payment methods to offer at checkout" }))
      .getByRole("checkbox", { name: "QR Ph" }));

    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

    await waitFor(() => expect(callsTo("/api/settings/current", "PUT")).toHaveLength(1));
    const body = JSON.parse(String(callsTo("/api/settings/current", "PUT")[0]![1]!.body));
    expect(body).toEqual({
      name: "Casa Verde Kitchen",
      logoImageId: null,
      orderingMode: "PAY_PER_ORDER",
      openingHours: [{ dayOfWeek: 1, opensAt: "11:00", closesAt: "23:00" }],
      paymentMethods: ["card", "gcash"],
      serviceChargeRateBasisPoints: 0,
      tax: SAVED_TAX,
      // The privacy program is part of the same whole-document replace, so a save always states it: an omitted
      // block would be read as "leave it", and the retention periods are the one thing that must not drift.
      privacy: {
        claimEvidenceRetentionDays: 1825,
        staffChangeRetentionDays: 1095,
        dsrRecordRetentionDays: 1095,
        dpoName: "Ana Reyes",
        dpoEmail: "dpo@casaverde.example",
        dpoPhone: null,
        npcRegistrationNumber: null,
      },
    });
    expect(await screen.findByRole("status")).toHaveTextContent("Settings saved.");
  });

  it("only offers a save once something changed, and can discard what was typed", async () => {
    routeFetch();
    render(<SettingsWorkspace />);

    expect(await screen.findByRole("button", { name: "Save changes" })).toBeDisabled();
    expect(screen.queryByRole("button", { name: "Discard changes" })).not.toBeInTheDocument();

    fireEvent.change(screen.getByLabelText("Restaurant name"), { target: { value: "Casa Azul" } });
    expect(screen.getByRole("button", { name: "Save changes" })).toBeEnabled();

    fireEvent.click(screen.getByRole("button", { name: "Discard changes" }));
    expect(screen.getByLabelText("Restaurant name")).toHaveValue("Casa Verde");
    expect(callsTo("/api/settings/current", "PUT")).toHaveLength(0);
  });

  it("never sends hours the server would refuse", async () => {
    routeFetch();
    render(<SettingsWorkspace />);
    // The day is named for a screen reader in a visually hidden span, so the accessible name is matched loosely.
    fireEvent.click(await screen.findByRole("button", { name: /Add window\s*on Monday/ }));
    const windows = screen.getAllByLabelText(/Monday window \d opens at/);
    fireEvent.change(windows[1]!, { target: { value: "20:00" } });
    fireEvent.change(screen.getByLabelText("Monday window 2 closes at"), { target: { value: "21:00" } });
    fireEvent.change(screen.getByLabelText("Monday window 1 closes at"), { target: { value: "23:00" } });

    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

    expect(screen.getAllByRole("alert").map((node) => node.textContent))
      .toContain("Opening hours for one day must not overlap.");
    expect(callsTo("/api/settings/current", "PUT")).toHaveLength(0);
  });

  it("writes a closing time of midnight as the contract spells it", async () => {
    routeFetch();
    render(<SettingsWorkspace />);
    fireEvent.click(await screen.findByLabelText("Midnight closing for Monday window 1"));

    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

    await waitFor(() => expect(callsTo("/api/settings/current", "PUT")).toHaveLength(1));
    expect(JSON.parse(String(callsTo("/api/settings/current", "PUT")[0]![1]!.body)).openingHours)
      .toEqual([{ dayOfWeek: 1, opensAt: "11:00", closesAt: "24:00" }]);
  });

  it("explains a refused save in the console's own words", async () => {
    routeFetch();
    render(<SettingsWorkspace />);
    fireEvent.change(await screen.findByLabelText("Restaurant name"), { target: { value: "Casa Azul" } });
    fetchMock.mockImplementation(() => json({ title: "Bad Request", detail: "backend wording" }, 400));

    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

    // Queried by its own words: the stations card on this page can raise an alert of its own.
    const alert = await screen.findByText("Check the highlighted details and try again.");
    expect(alert).not.toHaveTextContent("backend wording");
  });

  it("says a kitchen account cannot change these settings", async () => {
    routeFetch();
    render(<SettingsWorkspace />);
    fireEvent.change(await screen.findByLabelText("Restaurant name"), { target: { value: "Casa Azul" } });
    fetchMock.mockImplementation(() => json({ title: "Forbidden" }, 403));

    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

    expect(await screen.findByText("Your account can't change these settings.")).toBeInTheDocument();
  });

  it("uploads a chosen logo and previews it without saving anything", async () => {
    routeFetch();
    render(<SettingsWorkspace />);
    const picker = (await screen.findByText("Add logo")).closest("label")!.querySelector("input")!;

    fireEvent.change(picker, { target: { files: [new File(["png"], "logo.png", { type: "image/png" })] } });

    expect(await screen.findByAltText("Casa Verde logo"))
      .toHaveAttribute("src", `/api/catalog/product-images/${UPLOADED_LOGO}`);
    expect(callsTo("/api/catalog/product-images", "POST")).toHaveLength(1);
    // Nothing reaches the restaurant until the administrator saves.
    expect(callsTo("/api/settings/current", "PUT")).toHaveLength(0);
    expect(screen.getByRole("button", { name: "Save changes" })).toBeEnabled();
  });

  it("explains a setup that is not ready instead of offering methods to choose", async () => {
    routeFetch({ ...OPEN, paymentMethods: { supported: [], selected: null, effective: [] } });
    render(<SettingsWorkspace />);

    expect(await screen.findByText("Your PayMongo setup isn't ready yet. Ask QuickDish support to finish it."))
      .toBeInTheDocument();
    expect(screen.queryByRole("group", { name: "Payment methods to offer at checkout" })).not.toBeInTheDocument();
  });

  describe("the Tax and BIR card", () => {
    it("shows the stored tax identity and says what heads a receipt today", async () => {
      routeFetch();
      render(<SettingsWorkspace />);

      expect(await screen.findByRole("heading", { level: 2, name: "Tax and BIR" })).toBeInTheDocument();
      expect(screen.getByLabelText("Registered business name")).toHaveValue("Casa Verde Food Corporation");
      expect(screen.getByLabelText("TIN")).toHaveValue("123-456-789-000");
      expect(screen.getByLabelText("Branch code")).toHaveValue("0001");
      expect(screen.getByTestId("tax-vat-registered")).toBeChecked();
      expect(screen.getByTestId("tax-official-state")).toHaveTextContent("System-generated receipt");
      expect(screen.getByText("Enter the details exactly as they appear on your BIR Certificate of Registration (Form 2303).")).toBeInTheDocument();
    });

    it("says a receipt is official once the restaurant entered its permit", async () => {
      routeFetch({ ...OPEN, tax: { ...OPEN.tax!, birPermit: "Permit 0123-456-789", official: true } });
      render(<SettingsWorkspace />);

      expect(await screen.findByTestId("tax-official-state")).toHaveTextContent("Official receipt");
      expect(screen.getByLabelText("BIR permit")).toHaveValue("Permit 0123-456-789");
    });

    it("sends the TIN as digits, a blank field as a cleared value and the chosen registration", async () => {
      routeFetch();
      render(<SettingsWorkspace />);
      fireEvent.change(await screen.findByLabelText("TIN"), { target: { value: "987 654 321" } });
      fireEvent.change(screen.getByLabelText("Branch code"), { target: { value: "" } });
      fireEvent.change(screen.getByLabelText("BIR permit"), { target: { value: " Permit 0123-456-789 " } });
      fireEvent.click(screen.getByTestId("tax-non-vat"));

      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() => expect(callsTo("/api/settings/current", "PUT")).toHaveLength(1));
      expect(JSON.parse(String(callsTo("/api/settings/current", "PUT")[0]![1]!.body)).tax).toEqual({
        ...SAVED_TAX,
        vatRegistration: "NON_VAT",
        tin: "987654321",
        branchCode: null,
        birPermit: "Permit 0123-456-789",
      });
    });

    it.each([
      ["TIN", "12345", "Enter a 9-digit TIN, or 12 with the branch suffix."],
      ["TIN", "12345678A", "Enter the TIN as digits, with or without dashes."],
      ["Branch code", "12", "Enter the branch code as 3 to 5 digits."],
      ["Registered business name", "   ", "Enter the registered business name."],
    ])("refuses a %s the server would reject, without calling it", async (field, value, message) => {
      routeFetch();
      render(<SettingsWorkspace />);
      fireEvent.change(await screen.findByLabelText(field), { target: { value } });

      expect(screen.getByTestId("tax-error")).toHaveTextContent(message);
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
      expect(callsTo("/api/settings/current", "PUT")).toHaveLength(0);
    });

    it("shows the registered name the settings document carries", async () => {
      // A restaurant that entered none reads back its display name: the fallback is the API's, so the card
      // renders whatever the document states rather than substituting one of its own.
      routeFetch({ ...OPEN, tax: { ...OPEN.tax!, registeredName: "Casa Verde" } });
      render(<SettingsWorkspace />);

      expect(await screen.findByLabelText("Registered business name")).toHaveValue("Casa Verde");
    });
  });

  it("says whether the published hours mean the restaurant is open right now", async () => {
    routeFetch({ ...OPEN, openNow: false });
    render(<SettingsWorkspace />);

    expect(await screen.findByText("Your hours say you are closed right now.")).toBeInTheDocument();
    expect(screen.getByText("Diners see these hours. Ordering stops only when you pause it.")).toBeInTheDocument();
  });
});
