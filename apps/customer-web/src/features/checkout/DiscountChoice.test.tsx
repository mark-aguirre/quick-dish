import { fireEvent, render, screen, within } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { comparisonFixture } from "./checkout.fixture";
import { DiscountChoice } from "./DiscountChoice";

const group = () => screen.getByRole("radiogroup", { name: "Which discount to use" });
const statutoryOption = () => within(group()).getByRole("radio", { name: /Senior Citizen discount/ });
const merchantOption = () => within(group()).getByRole("radio", { name: /restaurant deal/ });

/** Design 11.2: the diner's choice between the two lawful options, offered before checkout. */
describe("DiscountChoice", () => {
  it("names both lawful options with their amounts and marks the recommended one", () => {
    render(<DiscountChoice comparison={comparisonFixture()} claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />);

    expect(group()).toBeInTheDocument();
    expect(within(group()).getAllByRole("radio")).toHaveLength(2);
    expect(statutoryOption()).toBeEnabled();
    expect(group()).toHaveTextContent("₱214.29");
    expect(group()).toHaveTextContent("₱200.00");
    expect(merchantOption().closest("label")).toHaveTextContent("Recommended");
    expect(statutoryOption().closest("label")).not.toHaveTextContent("Recommended");
  });

  it("treats BEST as no choice yet, so the recommendation is what shows as selected", () => {
    render(<DiscountChoice comparison={comparisonFixture()} claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />);

    expect(merchantOption()).toBeChecked();
    expect(statutoryOption()).not.toBeChecked();
  });

  it("shows an explicit choice as the selected one, whatever the recommendation is", () => {
    render(<DiscountChoice comparison={comparisonFixture()} claimType="PWD" preference="STATUTORY" onChange={vi.fn()} />);

    expect(within(group()).getByRole("radio", { name: /PWD discount/ })).toBeChecked();
    expect(merchantOption()).not.toBeChecked();
  });

  it("records the option the diner picked", () => {
    const onChange = vi.fn();
    const { rerender } = render(
      <DiscountChoice comparison={comparisonFixture()} claimType="SENIOR_CITIZEN" preference="BEST" onChange={onChange} />,
    );

    fireEvent.click(statutoryOption());
    expect(onChange).toHaveBeenLastCalledWith("STATUTORY");

    // The control is driven by the recorded preference, so going back to the deal is a change of that value.
    rerender(<DiscountChoice comparison={comparisonFixture()} claimType="SENIOR_CITIZEN" preference="STATUTORY" onChange={onChange} />);
    fireEvent.click(merchantOption());
    expect(onChange).toHaveBeenLastCalledWith("MERCHANT");
  });

  it("never offers a deal the server would refuse, and says why it cannot be used", () => {
    const refusable = comparisonFixture({ merchantPayableCentavos: 25000, recommendedOption: "STATUTORY", merchantSelectable: false });
    render(<DiscountChoice comparison={refusable} claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />);

    expect(merchantOption()).toBeDisabled();
    expect(statutoryOption()).toBeEnabled();
    expect(statutoryOption()).toBeChecked();
    const reason = screen.getByText(/Today’s deal costs more than your Senior Citizen discount/);
    expect(merchantOption()).toHaveAttribute("aria-describedby", reason.getAttribute("id"));
  });

  it("says when no item qualifies, so an offered benefit is not read as changeable", () => {
    // Selector rule 2 decides this cart before any preference is read: every eligible line is already priced
    // by a deal, so both options cost the same, the deal is recommended, and asking for the benefit cannot
    // change the outcome. Both options stay selectable, as design 11.2 requires.
    const dealLocked = comparisonFixture({ statutoryPayableCentavos: 20000, excludedRewardLineCount: 2 });
    render(<DiscountChoice comparison={dealLocked} claimType="SENIOR_CITIZEN" preference="STATUTORY" onChange={vi.fn()} />);

    expect(group()).toHaveTextContent("No items on this order qualify for your Senior Citizen discount, so today’s deal will be used either way.");
    expect(group()).not.toHaveTextContent("already priced");
    expect(statutoryOption()).toBeEnabled();
    expect(merchantOption()).toBeEnabled();
  });

  it("names the items a deal has already priced, so the choice is not read as applying to them", () => {
    const { rerender } = render(
      <DiscountChoice comparison={comparisonFixture({ excludedRewardLineCount: 1 })} claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />,
    );
    expect(group()).toHaveTextContent("1 item is already priced by a restaurant deal, so your discount does not apply to it.");

    rerender(<DiscountChoice comparison={comparisonFixture({ excludedRewardLineCount: 3 })} claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />);
    expect(group()).toHaveTextContent("3 items are already priced by a restaurant deal, so your discount does not apply to them.");

    rerender(<DiscountChoice comparison={comparisonFixture()} claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />);
    expect(group()).not.toHaveTextContent("already priced");
  });
});
