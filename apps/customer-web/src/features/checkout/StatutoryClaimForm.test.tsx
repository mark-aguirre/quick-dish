import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { StatutoryClaimForm } from "./StatutoryClaimForm";

describe("StatutoryClaimForm", () => {
  it("starts with no claim and reveals one accessible set of evidence fields", () => {
    const onChange = vi.fn();
    const { rerender } = render(<StatutoryClaimForm value={null} onChange={onChange} />);
    expect(screen.getByRole("radio", { name: "No statutory discount" })).toBeChecked();
    expect(screen.queryByLabelText("Customer name")).toBeNull();

    fireEvent.click(screen.getByRole("radio", { name: "Senior Citizen" }));
    expect(onChange).toHaveBeenLastCalledWith({ type: "SENIOR_CITIZEN", customerName: "", idType: "NCSC", idReference: "" });
    rerender(<StatutoryClaimForm value={{ type: "SENIOR_CITIZEN", customerName: "", idType: "NCSC", idReference: "" }} onChange={onChange} />);
    expect(screen.getByLabelText("Customer name")).toBeRequired();
    expect(screen.getByLabelText("ID type")).toHaveValue("NCSC");
    expect(screen.getByLabelText("ID reference")).toBeRequired();
    expect(screen.getByText(/do not upload an ID image/i)).toBeInTheDocument();
  });

  it("keeps Senior and PWD mutually exclusive and clears evidence when None is selected", () => {
    const onChange = vi.fn();
    const value = { type: "PWD" as const, customerName: "Maria", idType: "PWD_ID", idReference: "1234" };
    render(<StatutoryClaimForm value={value} onChange={onChange} />);
    expect(screen.getByRole("radio", { name: "PWD" })).toBeChecked();
    expect(screen.getByRole("radio", { name: "Senior Citizen" })).not.toBeChecked();
    fireEvent.click(screen.getByRole("radio", { name: "No statutory discount" }));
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
