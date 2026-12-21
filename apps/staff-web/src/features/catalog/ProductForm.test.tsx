import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ProductForm } from "./ProductForm";
const fetchMock = vi.fn<typeof fetch>();
const BAR = "55555555-5555-4555-8555-555555555555";
const category = { id: "11111111-1111-4111-8111-111111111111", name: "Mains", position: 1, available: true, stationId: null, stationName: null };
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
/**
 * The form also reads the station list, which names every destination its routing control offers. It is
 * answered outside `fetchMock` so each case can keep queueing its own responses by call order.
 */
let stations: Array<{ id: string; name: string; displayPosition: number; destination: string }> = [];
beforeEach(() => {
  fetchMock.mockReset();
  stations = [];
  vi.stubGlobal("fetch", ((input: RequestInfo | URL, init?: RequestInit) => (
    String(input instanceof Request ? input.url : input).includes("/api/kitchen/stations")
      ? json({ stations })
      : fetchMock(input as Parameters<typeof fetch>[0], init)
  )) as typeof fetch);
  vi.stubGlobal("URL", { ...URL, createObjectURL: vi.fn(() => "blob:preview"), revokeObjectURL: vi.fn() });
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });
describe("ProductForm", () => {
  it("uploads an image and sends integer-centavo product and modifier payloads", async () => {
    const saved = vi.fn();
    render(<ProductForm categories={[category]} onSaved={saved} />);
    fireEvent.change(screen.getByLabelText("Product name"), { target: { value: "Adobo" } });
    fireEvent.change(screen.getByLabelText("Price in pesos"), { target: { value: "199.50" } });
    fireEvent.change(screen.getByLabelText("Product image"), { target: { files: [new File(["image"], "adobo.png", { type: "image/png" })] } });
    expect(screen.getByLabelText("Chef recommends today")).not.toBeChecked();
    expect(screen.getByLabelText("Tax treatment")).toHaveValue("VATABLE");
    expect(screen.getByLabelText("Eligible for Senior/PWD discount")).toBeChecked();
    expect(screen.getByText(/controls VAT and statutory discount calculations/i)).toBeInTheDocument();
    expect(screen.getByText(/disappears tomorrow/i)).toBeInTheDocument();
    fireEvent.click(screen.getByLabelText("Chef recommends today"));
    fireEvent.click(screen.getByRole("button", { name: "Add modifier group" }));
    fireEvent.change(screen.getByLabelText("Modifier group name"), { target: { value: "Rice" } });
    fireEvent.click(screen.getByLabelText("Required group"));
    fireEvent.change(screen.getByLabelText("Maximum selections"), { target: { value: "1" } });
    fireEvent.change(screen.getByLabelText("Option name"), { target: { value: "Garlic rice" } });
    fireEvent.change(screen.getByLabelText("Option price in pesos"), { target: { value: "25.00" } });
    fetchMock.mockImplementationOnce(() => json({ id: "33333333-3333-4333-8333-333333333333", url: "opaque", contentType: "image/png", sizeBytes: 5, width: 1, height: 1 }, 201));
    fetchMock.mockImplementationOnce((_input, init) => json({ id: "44444444-4444-4444-8444-444444444444", ...JSON.parse(String(init?.body)), currency: "PHP", lowStock: false, soldOut: false, imageUrl: "opaque", modifierGroups: [] }, 201));
    fireEvent.click(screen.getByRole("button", { name: "Save product" }));
    await waitFor(() => expect(saved).toHaveBeenCalled());
    expect(fetchMock).toHaveBeenCalledTimes(2);
    const payload = JSON.parse(String(fetchMock.mock.calls[1][1]?.body));
    expect(payload).toMatchObject({ name: "Adobo", priceCentavos: 19950, imageId: "33333333-3333-4333-8333-333333333333", chefRecommended: true, taxTreatment: "VATABLE", statutoryDiscountEligible: true });
    expect(payload.modifierGroups[0]).toMatchObject({ name: "Rice", minSelections: 1, maxSelections: 1 });
    expect(payload.modifierGroups[0].options[0]).toMatchObject({ name: "Garlic rice", priceDeltaCentavos: 2500 });
    expect(screen.getByRole("status")).toHaveTextContent("Product saved");
  });
  it("shows existing attachment state without dereferencing it and keeps input after an API error", async () => {
    render(<ProductForm categories={[category]} product={{ id: "44444444-4444-4444-8444-444444444444", categoryId: category.id, name: "Sinigang", description: null, priceCentavos: 28000, currency: "PHP", taxTreatment: "VATABLE", statutoryDiscountEligible: true, position: 1, available: true, chefRecommended: true, lowStock: false, soldOut: false, imageId: "33333333-3333-4333-8333-333333333333", imageUrl: "https://invalid.example/no-scene", stationOverride: false, stationId: null, modifierGroups: [] }} />);
    expect(screen.getByText("Image attached")).toBeInTheDocument();
    expect(screen.getByLabelText("Chef recommends today")).toBeChecked();
    expect(screen.queryByRole("img")).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText("Product name"), { target: { value: "Sinigang special" } });
    fetchMock.mockImplementationOnce(() => json({ title: "No" }, 500));
    fireEvent.click(screen.getByRole("button", { name: "Save product" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("couldn't save");
    expect(screen.getByLabelText("Product name")).toHaveValue("Sinigang special");
  });
  it("removes one existing modifier option without removing the remaining option ID", async () => {
    const product = {
      id: "44444444-4444-4444-8444-444444444444",
      categoryId: category.id,
      name: "Sinigang",
      description: null,
      priceCentavos: 28000,
      currency: "PHP" as const,
      position: 1,
      available: true,
      chefRecommended: false,
      lowStock: false,
      soldOut: false,
      taxTreatment: "VATABLE" as const,
      statutoryDiscountEligible: true,
      imageId: null,
      imageUrl: null,
      stationOverride: false,
      stationId: null,
      modifierGroups: [{
        id: "66666666-6666-4666-8666-666666666666",
        name: "Extras",
        required: false,
        minSelections: 0,
        maxSelections: 2,
        position: 0,
        options: [
          { id: "77777777-7777-4777-8777-777777777777", name: "Extra rice", priceDeltaCentavos: 2500, position: 0, available: true },
          { id: "88888888-8888-4888-8888-888888888888", name: "Extra egg", priceDeltaCentavos: 3000, position: 1, available: true },
        ],
      }],
    };
    render(<ProductForm categories={[category]} product={product} />);
    fireEvent.click(screen.getByRole("button", { name: "Remove Extra egg" }));
    fetchMock.mockImplementationOnce((_input, init) => json({ ...product, ...JSON.parse(String(init?.body)), currency: "PHP", imageUrl: null }));
    fireEvent.click(screen.getByRole("button", { name: "Save product" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    const payload = JSON.parse(String(fetchMock.mock.calls[0][1]?.body));
    expect(payload.modifierGroups[0].options).toEqual([expect.objectContaining({ id: "77777777-7777-4777-8777-777777777777", name: "Extra rice" })]);
  });

  // ------------------------------------------------------------------------------ kitchen routing

  it("hides the routing control for a restaurant with no stations and sends the inherited pair", async () => {
    render(<ProductForm categories={[category]} />);
    await waitFor(() => expect(screen.getByLabelText("Product name")).toBeInTheDocument());

    expect(screen.queryByLabelText(/Send this item somewhere else/)).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText("Product name"), { target: { value: "Adobo" } });
    fireEvent.change(screen.getByLabelText("Price in pesos"), { target: { value: "150.00" } });
    fetchMock.mockImplementationOnce((_input, init) => json({ id: "44444444-4444-4444-8444-444444444444", ...JSON.parse(String(init?.body)), currency: "PHP", lowStock: false, soldOut: false, imageUrl: null, modifierGroups: [] }, 201));
    fireEvent.click(screen.getByRole("button", { name: "Save product" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledOnce());
    expect(JSON.parse(String(fetchMock.mock.calls[0][1]?.body)))
      .toMatchObject({ stationOverride: false, stationId: null });
  });

  it("sends an override to one station, and an override with no station as the kitchen", async () => {
    stations = [
      { id: BAR, name: "Bar", displayPosition: 0, destination: "SEPARATE_BOARD" },
      { id: "66666666-6666-4666-8666-666666666667", name: "Bottles", displayPosition: 1, destination: "NO_TICKET" },
    ];
    render(<ProductForm categories={[category]} />);

    const override = await screen.findByLabelText("Send this item somewhere else than its category");
    expect(override).not.toBeChecked();
    // Unchecked, the form says which way the item is routed today, from the list it already loaded.
    expect(screen.getByText("This item follows Mains to the kitchen board.")).toBeInTheDocument();

    fireEvent.click(override);
    fireEvent.change(screen.getByLabelText("Kitchen routing"), { target: { value: BAR } });
    expect(screen.getByText("This item goes to the Bar board.")).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText("Product name"), { target: { value: "Kinilaw" } });
    fireEvent.change(screen.getByLabelText("Price in pesos"), { target: { value: "220.00" } });
    fetchMock.mockImplementationOnce((_input, init) => json({ id: "44444444-4444-4444-8444-444444444444", ...JSON.parse(String(init?.body)), currency: "PHP", lowStock: false, soldOut: false, imageUrl: null, modifierGroups: [] }, 201));
    fireEvent.click(screen.getByRole("button", { name: "Save product" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledOnce());
    expect(JSON.parse(String(fetchMock.mock.calls[0][1]?.body)))
      .toMatchObject({ stationOverride: true, stationId: BAR });

    // The milkshake case: overridden away from its category, to the kitchen rather than to a station.
    fireEvent.change(screen.getByLabelText("Kitchen routing"), { target: { value: "" } });
    expect(screen.getByText("This item goes to the kitchen board.")).toBeInTheDocument();
    fetchMock.mockImplementationOnce((_input, init) => json({ id: "44444444-4444-4444-8444-444444444444", ...JSON.parse(String(init?.body)), currency: "PHP", lowStock: false, soldOut: false, imageUrl: null, modifierGroups: [] }, 201));
    fireEvent.click(screen.getByRole("button", { name: "Save product" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
    expect(JSON.parse(String(fetchMock.mock.calls[1][1]?.body)))
      .toMatchObject({ stationOverride: true, stationId: null });
  });

  it("clears the station when the override is switched back off", async () => {
    stations = [{ id: BAR, name: "Bar", displayPosition: 0, destination: "SEPARATE_BOARD" }];
    const product = { id: "44444444-4444-4444-8444-444444444444", categoryId: category.id, name: "Kinilaw", description: null, priceCentavos: 22000, currency: "PHP" as const, taxTreatment: "VATABLE" as const, statutoryDiscountEligible: true, position: 1, available: true, chefRecommended: false, lowStock: false, soldOut: false, imageId: null, imageUrl: null, stationOverride: true, stationId: BAR, modifierGroups: [] };
    render(<ProductForm categories={[category]} product={product} />);

    const override = await screen.findByLabelText("Send this item somewhere else than its category");
    expect(override).toBeChecked();
    expect(screen.getByLabelText("Kitchen routing")).toHaveValue(BAR);

    fireEvent.click(override);
    expect(screen.queryByLabelText("Kitchen routing")).not.toBeInTheDocument();
    fetchMock.mockImplementationOnce((_input, init) => json({ ...product, ...JSON.parse(String(init?.body)), currency: "PHP", imageUrl: null }));
    fireEvent.click(screen.getByRole("button", { name: "Save product" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledOnce());
    expect(JSON.parse(String(fetchMock.mock.calls[0][1]?.body)))
      .toMatchObject({ stationOverride: false, stationId: null });
  });
});
