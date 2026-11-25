import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import CustomerHome from "./page";

describe("Customer home page", () => {
  it("identifies the customer application", () => {
    render(<CustomerHome />);

    expect(
      screen.getByRole("heading", { level: 1, name: "QuickDish Customer" }),
    ).toBeInTheDocument();
  });
});
