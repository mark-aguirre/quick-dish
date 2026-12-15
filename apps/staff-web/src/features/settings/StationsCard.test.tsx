import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { StationsCard } from "./StationsCard";

const fetchMock = vi.fn<typeof fetch>();
const BAR = "aaaaaaaa-1111-4111-8111-111111111111";

function response(body: unknown, status = 200) {
  return Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
}

function problem(code: string, status = 409) {
  return Promise.resolve(new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, title: "Refused", status }), {
    status,
    headers: { "content-type": "application/json" },
  }));
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

it("adds a station and reports a name that is already taken", async () => {
  fetchMock
    .mockImplementationOnce(() => response({ stations: [] }))
    .mockImplementationOnce(() => response({ id: BAR, name: "Bar", displayPosition: 1 }));
  render(<StationsCard />);

  expect(await screen.findByText(/You have no stations yet/)).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText("Station name"), { target: { value: "Bar" } });
  fireEvent.click(screen.getByRole("button", { name: "Add station" }));

  expect(await screen.findByText("Bar is a station now.")).toBeInTheDocument();
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body))).toEqual({ name: "Bar", displayPosition: 1 });

  fetchMock.mockImplementationOnce(() => problem("station-name-taken"));
  fireEvent.change(screen.getByLabelText("Station name"), { target: { value: "Bar" } });
  fireEvent.click(screen.getByRole("button", { name: "Add station" }));
  expect(await screen.findByRole("alert")).toHaveTextContent("Another station is already called Bar.");
});

it("renames a station and refuses a blank name before a request is spent", async () => {
  fetchMock
    .mockImplementationOnce(() => response({ stations: [{ id: BAR, name: "Bar", displayPosition: 1 }] }))
    .mockImplementationOnce(() => response({ id: BAR, name: "Drinks bar", displayPosition: 2 }));
  render(<StationsCard />);

  const name = await screen.findByLabelText("Name for Bar");
  fireEvent.change(name, { target: { value: "   " } });
  fireEvent.click(screen.getByRole("button", { name: "Save station" }));
  expect(await screen.findByRole("alert")).toHaveTextContent("Enter a station name");
  expect(fetchMock).toHaveBeenCalledOnce();

  fireEvent.change(screen.getByLabelText("Name for Bar"), { target: { value: "Drinks bar" } });
  fireEvent.change(screen.getByLabelText("Display order for Bar"), { target: { value: "2" } });
  fireEvent.click(screen.getByRole("button", { name: "Save station" }));

  expect(await screen.findByText("Drinks bar is saved.")).toBeInTheDocument();
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body))).toEqual({ name: "Drinks bar", displayPosition: 2 });
});

it("deletes a station only after the confirmation, and says where its categories went", async () => {
  fetchMock
    .mockImplementationOnce(() => response({ stations: [{ id: BAR, name: "Bar", displayPosition: 1 }] }))
    .mockImplementationOnce(() => Promise.resolve(new Response(null, { status: 204 })));
  render(<StationsCard />);

  fireEvent.click(await screen.findByRole("button", { name: "Delete station" }));
  expect(screen.getByRole("heading", { name: "Delete Bar?" })).toBeInTheDocument();
  expect(screen.getByText("Deleting a station moves its categories back to the default kitchen ticket. No dish is deleted.")).toBeInTheDocument();
  expect(fetchMock).toHaveBeenCalledOnce();

  fireEvent.click(screen.getAllByRole("button", { name: "Delete station" }).at(-1)!);

  expect(await screen.findByText(/Its categories print on the default kitchen ticket again/)).toBeInTheDocument();
  expect(fetchMock.mock.calls[1]?.[1]).toMatchObject({ method: "DELETE" });
});
