import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ProductForm } from "./ProductForm";
const fetchMock = vi.fn<typeof fetch>();
const category = { id: "11111111-1111-4111-8111-111111111111", name: "Mains", position: 1, available: true, stationId: null, stationName: null };
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); vi.stubGlobal("URL", { ...URL, createObjectURL: vi.fn(() => "blob:preview"), revokeObjectURL: vi.fn() }); });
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
});
