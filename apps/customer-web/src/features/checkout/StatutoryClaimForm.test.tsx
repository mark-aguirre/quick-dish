import { fireEvent, render, screen, within } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { SCENE, privacyNotice } from "../menu/menu.fixture";
import { comparisonFixture } from "./checkout.fixture";
import { StatutoryClaimForm } from "./StatutoryClaimForm";

/** The release-2 choice between the two lawful options, which the sheet only shows once it is priced. */
const choiceGroup = () => screen.queryByRole("radiogroup", { name: "Which discount to use" });

describe("StatutoryClaimForm", () => {
  it("opens a chair-specific discount sheet with the required evidence fields", () => {
    const onChange = vi.fn();
    render(<StatutoryClaimForm chairLabel="Chair 01" scene={SCENE} privacy={privacyNotice} value={null} onChange={onChange} />);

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
    render(<StatutoryClaimForm chairLabel="Chair 01" scene={SCENE} privacy={privacyNotice} value={null} onChange={onChange} />);

    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    fireEvent.click(screen.getByRole("radio", { name: "PWD" }));
    expect(screen.getByRole("radio", { name: "PWD" })).toBeChecked();
    expect(screen.getByRole("radio", { name: "Senior Citizen" })).not.toBeChecked();

    fireEvent.change(screen.getByLabelText("Full name on ID"), { target: { value: "  Maria Santos  " } });
    fireEvent.change(screen.getByLabelText("PWD ID number"), { target: { value: " PWD-12345678 " } });
    fireEvent.click(screen.getByRole("checkbox", { name: /agree to Mang Tomas Grill using my name/ }));
    fireEvent.click(screen.getByRole("button", { name: "Add discount" }));

    expect(onChange).toHaveBeenLastCalledWith({
      type: "PWD",
      preference: "BEST",
      consent: { noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0", acknowledged: true },
      customerName: "  Maria Santos  ",
      idType: "PWD_ID",
      idReference: " PWD-12345678 ",
    });
  });

  it("keeps Add discount disabled until the diner agrees to the privacy notice", () => {
    const onChange = vi.fn();
    render(<StatutoryClaimForm chairLabel="Chair 01" scene={SCENE} privacy={privacyNotice} value={null} onChange={onChange} />);

    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    fireEvent.click(screen.getByRole("radio", { name: "Senior Citizen" }));
    fireEvent.change(screen.getByLabelText("Full name on ID"), { target: { value: "Juan Dela Cruz" } });
    fireEvent.change(screen.getByLabelText("Senior Citizen ID number"), { target: { value: "NCSC-1234" } });

    expect(screen.getByRole("link", { name: "Read the privacy notice" })).toHaveAttribute("href", `/t/${SCENE}/privacy`);
    expect(screen.getByText(/keeps them for 5 years/)).toBeInTheDocument();
    const consent = screen.getByRole("checkbox", { name: /agree to Mang Tomas Grill using my name/ });
    expect(consent).not.toBeChecked();
    expect(screen.getByRole("button", { name: "Add discount" })).toBeDisabled();

    fireEvent.click(consent);
    expect(screen.getByRole("button", { name: "Add discount" })).toBeEnabled();
  });

  it("discards an unfinished claim when the diner cancels", () => {
    const onChange = vi.fn();
    render(<StatutoryClaimForm chairLabel="Chair 01" scene={SCENE} privacy={privacyNotice} value={null} onChange={onChange} />);

    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    fireEvent.click(screen.getByRole("radio", { name: "PWD" }));
    fireEvent.change(screen.getByLabelText("Full name on ID"), { target: { value: "Maria" } });
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

    expect(screen.queryByRole("dialog")).toBeNull();
    expect(onChange).not.toHaveBeenCalled();
  });

  it("offers the choice only once the server has priced the claim the diner saved", () => {
    const saved = { type: "SENIOR_CITIZEN" as const, preference: "BEST" as const, consent: { noticeVersion: privacyNotice.noticeVersion, acknowledged: true }, customerName: "Juan", idType: "NCSC", idReference: "NCSC-1234" };
    const { rerender } = render(<StatutoryClaimForm chairLabel="Chair 01" scene={SCENE} privacy={privacyNotice} value={null} comparison={comparisonFixture()} onChange={vi.fn()} />);

    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    fireEvent.click(screen.getByRole("radio", { name: "Senior Citizen" }));
    expect(choiceGroup()).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

    rerender(<StatutoryClaimForm chairLabel="Chair 01" scene={SCENE} privacy={privacyNotice} value={saved} comparison={null} onChange={vi.fn()} />);
    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    expect(choiceGroup()).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

    rerender(<StatutoryClaimForm chairLabel="Chair 01" scene={SCENE} privacy={privacyNotice} value={saved} comparison={comparisonFixture()} merchantDealApplies onChange={vi.fn()} />);
    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    expect(choiceGroup()).not.toBeNull();
  });

  it("offers no choice when no deal applies to the cart", () => {
    const saved = { type: "SENIOR_CITIZEN" as const, preference: "BEST" as const, consent: { noticeVersion: privacyNotice.noticeVersion, acknowledged: true }, customerName: "Juan", idType: "NCSC", idReference: "NCSC-1234" };
    const noDeal = comparisonFixture({ merchantPayableCentavos: 50000, recommendedOption: "STATUTORY" as const, merchantSelectable: false });
    render(<StatutoryClaimForm chairLabel="Chair 01" scene={SCENE} privacy={privacyNotice} value={saved} comparison={noDeal} onChange={vi.fn()} />);

    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    expect(choiceGroup()).toBeNull();
    expect(screen.queryByText(/restaurant deal/)).toBeNull();
  });

  it("carries the chosen discount into the saved claim", () => {
    const onChange = vi.fn();
    const saved = { type: "SENIOR_CITIZEN" as const, preference: "BEST" as const, consent: { noticeVersion: privacyNotice.noticeVersion, acknowledged: true }, customerName: "Juan", idType: "NCSC", idReference: "NCSC-1234" };
    render(<StatutoryClaimForm chairLabel="Chair 01" scene={SCENE} privacy={privacyNotice} value={saved} comparison={comparisonFixture()} merchantDealApplies onChange={onChange} />);

    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    fireEvent.click(within(choiceGroup()!).getByRole("radio", { name: /Senior Citizen discount/ }));
    fireEvent.click(screen.getByRole("button", { name: "Add discount" }));

    expect(onChange).toHaveBeenLastCalledWith({ ...saved, preference: "STATUTORY" });
  });

  it("opens an existing claim for editing and removes it explicitly", () => {
    const onChange = vi.fn();
    const value = { type: "PWD" as const, preference: "BEST" as const, consent: { noticeVersion: privacyNotice.noticeVersion, acknowledged: true }, customerName: "Maria", idType: "PWD_ID", idReference: "1234" };
    render(<StatutoryClaimForm chairLabel="Chair 01" scene={SCENE} privacy={privacyNotice} value={value} onChange={onChange} />);

    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    expect(screen.getByRole("radio", { name: "PWD" })).toBeChecked();
    fireEvent.click(screen.getByRole("button", { name: "Remove discount" }));
    expect(onChange).toHaveBeenLastCalledWith(null);
  });
});
