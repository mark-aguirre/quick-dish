import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import Forbidden from "./forbidden";

afterEach(cleanup);

describe("terminal forbidden page", () => {
  it("explains the refusal and links back to the start page, without any console navigation", () => {
    render(<Forbidden />);
    expect(screen.getByRole("heading", { level: 1, name: "You don't have access to this page" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Back to your start page" })).toHaveAttribute("href", "/");
    expect(screen.queryByRole("navigation")).not.toBeInTheDocument();
  });
});
