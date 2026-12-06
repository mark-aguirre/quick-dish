import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { StatutoryClaimForm } from "./StatutoryClaimForm";

describe("StatutoryClaimForm", () => {
  it("opens a chair-specific discount sheet with the required evidence fields", () => {
    const onChange = vi.fn();
    render(<StatutoryClaimForm chairLabel="Chair 01" value={null} onChange={onChange} />);

    const trigger = screen.getByRole("button", { name: /senior \/ pwd discount/i });
    expect(trigger).toHaveAttribute("aria-expanded", "false");
    expect(screen.queryByRole("dialog")).toBeNull();

    fireEvent.click(trigger);
    expect(trigger).toHaveAttribute("aria-expanded", "true");
    const dialog = screen.getByRole("dialog", { name: "Add Senior / PWD discount" });
    expect(dialog).toBeInTheDocument();
    expect(trigger).toHaveAttribute("aria-controls", dialog.getAttribute("id"));
    expect(screen.getByText("For the guest ordering from Chair 01.")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Add discount" })).toBeDisabled();

    fireEvent.click(screen.getByRole("radio", { name: "Senior Citizen" }));
    expect(screen.getByLabelText("Full name on ID")).toBeRequired();
    expect(screen.getByLabelText("Senior Citizen ID number")).toBeRequired();
    expect(screen.getByText(/do not upload an id image/i)).toBeInTheDocument();
  });

  it("keeps Senior and PWD mutually exclusive and saves only complete evidence", () => {
    const onChange = vi.fn();
    render(<StatutoryClaimForm chairLabel="Chair 01" value={null} onChange={onChange} />);

    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    fireEvent.click(screen.getByRole("radio", { name: "PWD" }));
    expect(screen.getByRole("radio", { name: "PWD" })).toBeChecked();
    expect(screen.getByRole("radio", { name: "Senior Citizen" })).not.toBeChecked();

    fireEvent.change(screen.getByLabelText("Full name on ID"), { target: { value: "  Maria Santos  " } });
    fireEvent.change(screen.getByLabelText("PWD ID number"), { target: { value: " PWD-12345678 " } });
    fireEvent.click(screen.getByRole("button", { name: "Add discount" }));

    expect(onChange).toHaveBeenLastCalledWith({ type: "PWD", preference: "BEST", customerName: "  Maria Santos  ", idType: "PWD_ID", idReference: " PWD-12345678 " });
  });

  it("discards an unfinished claim when the diner cancels", () => {
    const onChange = vi.fn();
    render(<StatutoryClaimForm chairLabel="Chair 01" value={null} onChange={onChange} />);

    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    fireEvent.click(screen.getByRole("radio", { name: "PWD" }));
    fireEvent.change(screen.getByLabelText("Full name on ID"), { target: { value: "Maria" } });
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

    expect(screen.queryByRole("dialog")).toBeNull();
    expect(onChange).not.toHaveBeenCalled();
  });

  it("opens an existing claim for editing and removes it explicitly", () => {
    const onChange = vi.fn();
    const value = { type: "PWD" as const, preference: "BEST" as const, customerName: "Maria", idType: "PWD_ID", idReference: "1234" };
    render(<StatutoryClaimForm chairLabel="Chair 01" value={value} onChange={onChange} />);

    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    expect(screen.getByRole("radio", { name: "PWD" })).toBeChecked();
    fireEvent.click(screen.getByRole("button", { name: "Remove discount" }));
    expect(onChange).toHaveBeenLastCalledWith(null);
  });
});
