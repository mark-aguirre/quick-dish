import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import StaffHome from "./page";

describe("Staff home page", () => {
  it("identifies the staff application", () => {
    render(<StaffHome />);

    expect(
      screen.getByRole("heading", { level: 1, name: "QuickDish Staff" }),
    ).toBeInTheDocument();
  });
});
