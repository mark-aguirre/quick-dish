import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { QrDownloadDialog } from "./QrDownloadDialog";

const fetchMock = vi.fn<typeof fetch>();
const tableId = "55555555-5555-4555-8555-555555555555";

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("URL", { ...URL, createObjectURL: vi.fn(() => "blob:qr"), revokeObjectURL: vi.fn() });
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

it("loads and previews the QR with print and download actions", async () => {
  const print = vi.spyOn(window, "print").mockImplementation(() => undefined);
  fetchMock.mockResolvedValueOnce(new Response("<svg/>", { headers: { "content-type": "image/svg+xml" } }));

  render(<QrDownloadDialog tableId={tableId} label="Patio / One" onClose={vi.fn()} />);

  const preview = await screen.findByRole("img", { name: "QR code for Patio / One" });
  expect(preview).toHaveAttribute("src", "blob:qr");
  expect(fetchMock).toHaveBeenCalledWith(`/api/tables/${tableId}/qr.svg`, { cache: "no-store" });

  const download = screen.getByRole("link", { name: "Download SVG" });
  expect(download).toHaveAttribute("download", "patio-one-qr.svg");
  expect(download).toHaveAttribute("href", "blob:qr");

  fireEvent.click(screen.getByRole("button", { name: "Print QR" }));
  expect(print).toHaveBeenCalledOnce();
});

it("shows an error and retries the preview request", async () => {
  fetchMock.mockResolvedValueOnce(new Response("bad", { status: 503 }));
  render(<QrDownloadDialog tableId={tableId} label="Patio / One" onClose={vi.fn()} />);

  expect(await screen.findByRole("alert")).toHaveTextContent("couldn't prepare");
  fetchMock.mockResolvedValueOnce(new Response("<svg/>", { headers: { "content-type": "image/svg+xml" } }));
  fireEvent.click(screen.getByRole("button", { name: "Try again" }));

  expect(await screen.findByRole("img", { name: "QR code for Patio / One" })).toBeInTheDocument();
});
