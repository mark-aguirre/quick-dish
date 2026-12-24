import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DemoExperience } from "../lib/demo-experiences";
import { navigation } from "../test/next-mocks";
import { DemoChooser } from "./DemoChooser";

vi.mock("next/navigation", async () => (await import("../test/next-mocks")).navigationModule());

const fetchMock = vi.fn<typeof fetch>();

const ALL: readonly DemoExperience[] = ["admin", "cashier", "kitchen"];

/** The approved copy, in the order the page stacks it. A change here is a change to the product, not a detail. */
const COPY: ReadonlyArray<readonly [string, string, string]> = [
  ["Admin dashboard", "Explore menus, orders, reports, and settings.", "/api/auth/demo"],
  ["Cashier terminal", "Explore counter ordering and payment workflows.", "/api/auth/demo/cashier"],
  ["Kitchen display", "Explore incoming orders and food preparation.", "/api/auth/demo/kitchen"],
];

/** The choices as rendered, in document order. */
function choices(): HTMLButtonElement[] {
  return screen.getAllByRole("button") as HTMLButtonElement[];
}

const choose = (label: string) => fireEvent.click(screen.getByText(label).closest("button") as HTMLButtonElement);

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

describe("the demo chooser", () => {
  it("offers one choice per configured experience, labelled and in order", () => {
    render(<DemoChooser experiences={ALL} />);

    expect(choices()).toHaveLength(3);
    for (const [index, [label, hint]] of COPY.entries()) {
      expect(choices()[index]).toHaveTextContent(label);
      expect(choices()[index]).toHaveTextContent(hint);
    }
    expect(screen.getByText("Sign in to a sample restaurant and look around. You can read everything and change nothing.")).toBeInTheDocument();
  });

  it.each(COPY)("sends %s to its own route and nothing else", async (label, _hint, path) => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    render(<DemoChooser experiences={ALL} />);

    choose(label);

    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/"));
    expect(navigation.refresh).toHaveBeenCalledOnce();
    expect(fetchMock).toHaveBeenCalledOnce();
    const [called, init] = fetchMock.mock.calls[0]!;
    expect(called).toBe(path);
    expect(init).toMatchObject({ method: "POST", credentials: "same-origin" });
    // The credentials are the server's. A body here would mean the browser had been told one of them.
    expect(init?.body ?? null).toBeNull();
  });

  it("shows only the chosen one as busy and ignores a second click on it", async () => {
    let finish!: (response: Response) => void;
    fetchMock.mockReturnValueOnce(new Promise<Response>((resolve) => (finish = resolve)));
    render(<DemoChooser experiences={ALL} />);

    choose("Cashier terminal");

    await waitFor(() => expect(screen.getByText("Opening the demo")).toBeInTheDocument());
    expect(choices()[1]).toHaveAttribute("aria-busy", "true");
    expect(choices()[0]).not.toHaveAttribute("aria-busy");
    fireEvent.click(choices()[1]);
    expect(fetchMock).toHaveBeenCalledOnce();

    finish(new Response(null, { status: 204 }));
    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/"));
  });

  it("removes only the choice a 404 says is no longer configured", async () => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({ type: "urn:quickdish:problem:not-found" }), { status: 404 }));
    render(<DemoChooser experiences={ALL} />);

    choose("Kitchen display");

    await waitFor(() => expect(choices()).toHaveLength(2));
    expect(choices().map((choice) => choice.textContent)).toEqual([
      "Admin dashboardExplore menus, orders, reports, and settings.",
      "Cashier terminalExplore counter ordering and payment workflows.",
    ]);
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("takes the whole block away when the last choice turns out to be gone", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 404 }));
    const { container } = render(<DemoChooser experiences={["admin"]} />);

    choose("Admin dashboard");

    await waitFor(() => expect(container.querySelector(".qs-demo-start")).toBeNull());
  });

  it.each([500, 503])("says the demo is unavailable on a %i and keeps every choice", async (status) => {
    fetchMock.mockResolvedValueOnce(new Response("{}", { status, headers: { "Content-Type": "application/problem+json" } }));
    render(<DemoChooser experiences={ALL} />);

    choose("Admin dashboard");

    expect(await screen.findByRole("alert")).toHaveTextContent("The demo isn't available right now. Try again in a moment.");
    expect(choices()).toHaveLength(3);
    expect(navigation.replace).not.toHaveBeenCalled();
  });

  it("says the same about a network failure", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("Failed to fetch"));
    render(<DemoChooser experiences={ALL} />);

    choose("Admin dashboard");

    expect(await screen.findByRole("alert")).toHaveTextContent("The demo isn't available right now.");
  });

  it("renders the single choice a deployment that configured only the visitor has", () => {
    render(<DemoChooser experiences={["admin"]} />);

    expect(choices()).toHaveLength(1);
    expect(choices()[0]).toHaveTextContent("Admin dashboard");
    expect(screen.queryByText("Cashier terminal")).not.toBeInTheDocument();
    expect(screen.queryByText("Kitchen display")).not.toBeInTheDocument();
  });

  it("renders nothing at all when no experience is configured", () => {
    const { container } = render(<DemoChooser experiences={[]} />);

    expect(container).toBeEmptyDOMElement();
  });
});
