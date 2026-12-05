import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { StatutoryClaimForm } from "./StatutoryClaimForm";

describe("StatutoryClaimForm", () => {
  it("stays compact until Add and then reveals one accessible set of evidence fields", () => {
    const onChange = vi.fn();
    const { rerender } = render(<StatutoryClaimForm value={null} onChange={onChange} />);
    const trigger = screen.getByRole("button", { name: /senior \/ pwd discount/i });
    expect(trigger).toHaveAttribute("aria-expanded", "false");
    expect(screen.queryByRole("radio", { name: "Senior Citizen" })).toBeNull();

    fireEvent.click(trigger);
    expect(trigger).toHaveAttribute("aria-expanded", "true");
    fireEvent.click(screen.getByRole("radio", { name: "Senior Citizen" }));
    expect(onChange).toHaveBeenLastCalledWith({ type: "SENIOR_CITIZEN", customerName: "", idType: "NCSC", idReference: "" });

    rerender(<StatutoryClaimForm value={{ type: "SENIOR_CITIZEN", customerName: "", idType: "NCSC", idReference: "" }} onChange={onChange} />);
    expect(screen.getByLabelText("Customer name")).toBeRequired();
    expect(screen.getByLabelText("ID type")).toHaveValue("NCSC");
    expect(screen.getByLabelText("ID reference")).toBeRequired();
    expect(screen.getByText(/do not upload an ID image/i)).toBeInTheDocument();
  });

  it("keeps Senior and PWD mutually exclusive and removes all claim evidence explicitly", () => {
    const onChange = vi.fn();
    const value = { type: "PWD" as const, customerName: "Maria", idType: "PWD_ID", idReference: "1234" };
    render(<StatutoryClaimForm value={value} onChange={onChange} />);
    expect(screen.getByRole("radio", { name: "PWD" })).toBeChecked();
    expect(screen.getByRole("radio", { name: "Senior Citizen" })).not.toBeChecked();
    fireEvent.click(screen.getByRole("button", { name: "Remove discount details" }));
    expect(onChange).toHaveBeenLastCalledWith(null);
  });

  it("reports changes without trimming while the diner is typing", () => {
    const onChange = vi.fn();
    const value = { type: "PWD" as const, customerName: "", idType: "PWD_ID", idReference: "" };
    render(<StatutoryClaimForm value={value} onChange={onChange} />);
    fireEvent.change(screen.getByLabelText("Customer name"), { target: { value: "  Maria  " } });
    expect(onChange).toHaveBeenLastCalledWith({ ...value, customerName: "  Maria  " });
  });
});
