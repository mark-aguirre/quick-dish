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

it("adds a station on the kitchen board by default and reports a name that is already taken", async () => {
  fetchMock
    .mockImplementationOnce(() => response({ stations: [] }))
    .mockImplementationOnce(() => response({ id: BAR, name: "Bar", displayPosition: 1, destination: "KITCHEN_BOARD" }));
  render(<StationsCard />);

  expect(await screen.findByText(/You have no stations yet/)).toBeInTheDocument();
  expect(screen.getByLabelText("Where its orders go")).toHaveValue("KITCHEN_BOARD");
  fireEvent.change(screen.getByLabelText("Station name"), { target: { value: "Bar" } });
  fireEvent.click(screen.getByRole("button", { name: "Add station" }));

  expect(await screen.findByText(/Bar is a station now/)).toBeInTheDocument();
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body)))
    .toEqual({ name: "Bar", displayPosition: 1, destination: "KITCHEN_BOARD" });

  fetchMock.mockImplementationOnce(() => problem("station-name-taken"));
  fireEvent.change(screen.getByLabelText("Station name"), { target: { value: "Bar" } });
  fireEvent.click(screen.getByRole("button", { name: "Add station" }));
  expect(await screen.findByRole("alert")).toHaveTextContent("Another station is already called Bar.");
});

it("adds a station with its own board, and resets the choice for the next one", async () => {
  fetchMock
    .mockImplementationOnce(() => response({ stations: [] }))
    .mockImplementationOnce(() => response({ id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" }));
  render(<StationsCard />);

  await screen.findByText(/You have no stations yet/);
  fireEvent.change(screen.getByLabelText("Station name"), { target: { value: "Bar" } });
  fireEvent.change(screen.getByLabelText("Where its orders go"), { target: { value: "SEPARATE_BOARD" } });
  fireEvent.click(screen.getByRole("button", { name: "Add station" }));

  expect(await screen.findByText(/Bar is a station now/)).toBeInTheDocument();
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body)))
    .toEqual({ name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" });
  // The row reads back what was saved, and the add form starts again from the default.
  expect(screen.getByLabelText("Where orders go for Bar")).toHaveValue("SEPARATE_BOARD");
  expect(screen.getByLabelText("Where its orders go")).toHaveValue("KITCHEN_BOARD");
  expect(screen.getAllByRole("option", { name: "Its own board" }).length).toBeGreaterThan(0);
  expect(screen.getAllByRole("option", { name: "No ticket (ready immediately)" }).length).toBeGreaterThan(0);
});

it("sends where a station's orders go with every save, and says it applies to new orders only", async () => {
  fetchMock
    .mockImplementationOnce(() => response({ stations: [{ id: BAR, name: "Bar", displayPosition: 1, destination: "KITCHEN_BOARD" }] }))
    .mockImplementationOnce(() => response({ id: BAR, name: "Bar", displayPosition: 1, destination: "NO_TICKET" }));
  render(<StationsCard />);

  const destination = await screen.findByLabelText("Where orders go for Bar");
  expect(destination).toHaveValue("KITCHEN_BOARD");
  fireEvent.change(destination, { target: { value: "NO_TICKET" } });
  fireEvent.click(screen.getByRole("button", { name: "Save station" }));

  expect(await screen.findByText(/Orders placed from now on follow it; orders already on a board stay there/))
    .toBeInTheDocument();
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body)))
    .toEqual({ name: "Bar", displayPosition: 1, destination: "NO_TICKET" });
});

it("renames a station and refuses a blank name before a request is spent", async () => {
  fetchMock
    .mockImplementationOnce(() => response({ stations: [{ id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" }] }))
    .mockImplementationOnce(() => response({ id: BAR, name: "Drinks bar", displayPosition: 2, destination: "SEPARATE_BOARD" }));
  render(<StationsCard />);

  const name = await screen.findByLabelText("Name for Bar");
  fireEvent.change(name, { target: { value: "   " } });
  fireEvent.click(screen.getByRole("button", { name: "Save station" }));
  expect(await screen.findByRole("alert")).toHaveTextContent("Enter a station name");
  expect(fetchMock).toHaveBeenCalledOnce();

  fireEvent.change(screen.getByLabelText("Name for Bar"), { target: { value: "Drinks bar" } });
  fireEvent.change(screen.getByLabelText("Display order for Bar"), { target: { value: "2" } });
  fireEvent.click(screen.getByRole("button", { name: "Save station" }));

  // Renamed and nothing else: a save that leaves the destination alone still carries it, because the API
  // replaces the whole document.
  expect(await screen.findByText("Drinks bar is saved.")).toBeInTheDocument();
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body)))
    .toEqual({ name: "Drinks bar", displayPosition: 2, destination: "SEPARATE_BOARD" });
});

it("deletes a station only after the confirmation, and says where its categories and products went", async () => {
  fetchMock
    .mockImplementationOnce(() => response({ stations: [{ id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" }] }))
    .mockImplementationOnce(() => Promise.resolve(new Response(null, { status: 204 })));
  render(<StationsCard />);

  fireEvent.click(await screen.findByRole("button", { name: "Delete station" }));
  expect(screen.getByRole("heading", { name: "Delete Bar?" })).toBeInTheDocument();
  expect(screen.getByText(/Deleting a station moves its categories and products back to the kitchen board/))
    .toBeInTheDocument();
  expect(screen.getByText(/a station with open orders cannot be deleted/)).toBeInTheDocument();
  expect(fetchMock).toHaveBeenCalledOnce();

  fireEvent.click(screen.getAllByRole("button", { name: "Delete station" }).at(-1)!);

  expect(await screen.findByText(/Its categories and products go to the kitchen board again/)).toBeInTheDocument();
  expect(fetchMock.mock.calls[1]?.[1]).toMatchObject({ method: "DELETE" });
});

it("tells the administrator to finish a board's orders when the station cannot be deleted yet", async () => {
  fetchMock
    .mockImplementationOnce(() => response({ stations: [{ id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" }] }))
    .mockImplementationOnce(() => problem("station-has-open-tickets"));
  render(<StationsCard />);

  fireEvent.click(await screen.findByRole("button", { name: "Delete station" }));
  fireEvent.click(screen.getAllByRole("button", { name: "Delete station" }).at(-1)!);

  expect(await screen.findByRole("alert"))
    .toHaveTextContent("Bar still has orders on its board. Complete them, then delete the station.");
  // The failed delete leaves the station exactly where it was, so nothing reads as removed.
  expect(screen.getByLabelText("Name for Bar")).toBeInTheDocument();
});
