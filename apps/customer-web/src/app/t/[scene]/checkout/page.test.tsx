import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SCENE, menu } from "../../../../features/menu/menu.fixture";
import CheckoutPage from "./page";

beforeEach(() => {
  vi.stubEnv("QUICKDISH_API_BASE_URL", "http://api.test");
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("checkout page", () => {
  it("renders the summary for the table's current menu version", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(Response.json(menu, { headers: { ETag: '"7-0a1b2c3d"' } })));
    const element = (await CheckoutPage({ params: Promise.resolve({ scene: SCENE }) })) as { props: { menuVersion: number; scene: string; children: { props: Record<string, unknown> } } };
    expect(element.props).toMatchObject({ scene: SCENE, menuVersion: 7 });
    expect(element.props.children.props).toMatchObject({ restaurantName: "Mang Tomas Grill", tableLabel: "Table 12", chairLabel: "Chair 03", policy: { fakeCheckoutBase: null } });
  });

  it("gives not-found for a table link the API does not know", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response("{}", { status: 404, headers: { "Content-Type": "application/problem+json" } })));
    await expect(CheckoutPage({ params: Promise.resolve({ scene: SCENE }) })).rejects.toMatchObject({ digest: expect.stringContaining("404") });
  });

  it("reaches the error page, with no backend text, when the menu cannot load", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response("{}", { status: 500 })));
    await expect(CheckoutPage({ params: Promise.resolve({ scene: SCENE }) })).rejects.toThrow("The order could not be loaded.");
  });
});