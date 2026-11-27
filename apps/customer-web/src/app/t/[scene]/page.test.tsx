import { render, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fetchPublicMenu } from "../../../lib/customer-api";
import OrderingCodeNotFound from "./not-found";
import TablePage from "./page";

vi.mock("../../../lib/customer-api", () => ({ fetchPublicMenu: vi.fn() }));
vi.mock("next/navigation", () => ({ notFound: vi.fn(() => { throw new Error("NEXT_NOT_FOUND"); }) }));

const fetchMenu = vi.mocked(fetchPublicMenu);
const scene = "Ab1_-".repeat(6) + "Ab";

beforeEach(() => fetchMenu.mockReset());

describe("chair QR entry page", () => {
  it("shows public table and chair context when ordering is disabled", async () => {
    fetchMenu.mockResolvedValue({ kind: "ordering-unavailable", tableLabel: "Table 01", chairLabel: "Chair 03", requestId: "req-1" });
    render(await TablePage({ params: Promise.resolve({ scene }) }));
    expect(screen.getByRole("heading", { name: "Ordering is unavailable" })).toBeInTheDocument();
    expect(screen.getByText("Ordering is unavailable for Table 01 · Chair 03. Please ask a staff member for assistance.")).toBeInTheDocument();
  });

  it("gives invalid or expired codes one generic recovery message", () => {
    render(<OrderingCodeNotFound />);
    expect(screen.getByRole("heading", { name: "This ordering code is not available" })).toBeInTheDocument();
    expect(screen.getByText("Please ask a staff member for assistance.")).toBeInTheDocument();
  });
});
