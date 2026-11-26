import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { QrDownloadDialog } from "./QrDownloadDialog";
const fetchMock = vi.fn<typeof fetch>();
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); vi.stubGlobal("URL", { ...URL, createObjectURL: vi.fn(() => "blob:qr"), revokeObjectURL: vi.fn() }); });
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });
it("downloads a labeled SVG with a safe filename and exposes retry on failure", async () => {
  fetchMock.mockResolvedValueOnce(new Response("bad", { status: 503 }));
  render(<QrDownloadDialog tableId="55555555-5555-4555-8555-555555555555" label="Patio / One" onClose={vi.fn()} />);
  fireEvent.click(screen.getByRole("button", { name: "Prepare SVG" }));
  expect(await screen.findByRole("alert")).toHaveTextContent("couldn't prepare");
  fetchMock.mockResolvedValueOnce(new Response("<svg/>", { headers: { "content-type": "image/svg+xml" } }));
  fireEvent.click(screen.getByRole("button", { name: "Try again" }));
  const link = await screen.findByRole("link", { name: "Download Patio / One QR" });
  expect(link).toHaveAttribute("download", "patio-one-qr.svg");
  expect(link).toHaveAttribute("href", "blob:qr");
});
