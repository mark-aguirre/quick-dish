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
    render(<DiscountChoice comparison={comparisonFixture()} merchantDealApplies claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />);

    expect(group()).toBeInTheDocument();
    expect(within(group()).getAllByRole("radio")).toHaveLength(2);
    expect(statutoryOption()).toBeEnabled();
    expect(group()).toHaveTextContent("₱214.29");
    expect(group()).toHaveTextContent("₱200.00");
    expect(merchantOption().closest("label")).toHaveTextContent("Recommended");
    expect(statutoryOption().closest("label")).not.toHaveTextContent("Recommended");
  });

  it("treats BEST as no choice yet, so the recommendation is what shows as selected", () => {
    render(<DiscountChoice comparison={comparisonFixture()} merchantDealApplies claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />);

    expect(merchantOption()).toBeChecked();
    expect(statutoryOption()).not.toBeChecked();
  });

  it("shows an explicit choice as the selected one, whatever the recommendation is", () => {
    render(<DiscountChoice comparison={comparisonFixture()} merchantDealApplies claimType="PWD" preference="STATUTORY" onChange={vi.fn()} />);

    expect(within(group()).getByRole("radio", { name: /PWD discount/ })).toBeChecked();
    expect(merchantOption()).not.toBeChecked();
  });

  it("records the option the diner picked", () => {
    const onChange = vi.fn();
    const { rerender } = render(
      <DiscountChoice comparison={comparisonFixture()} merchantDealApplies claimType="SENIOR_CITIZEN" preference="BEST" onChange={onChange} />,
    );

    fireEvent.click(statutoryOption());
    expect(onChange).toHaveBeenLastCalledWith("STATUTORY");

    // The control is driven by the recorded preference, so going back to the deal is a change of that value.
    rerender(<DiscountChoice comparison={comparisonFixture()} merchantDealApplies claimType="SENIOR_CITIZEN" preference="STATUTORY" onChange={onChange} />);
    fireEvent.click(merchantOption());
    expect(onChange).toHaveBeenLastCalledWith("MERCHANT");
  });

  it("never offers a deal the server would refuse, and says why it cannot be used", () => {
    const refusable = comparisonFixture({ merchantPayableCentavos: 25000, recommendedOption: "STATUTORY", merchantSelectable: false });
    render(<DiscountChoice comparison={refusable} merchantDealApplies claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />);

    expect(merchantOption()).toBeDisabled();
    expect(statutoryOption()).toBeEnabled();
    expect(statutoryOption()).toBeChecked();
    const reason = screen.getByText(/Today’s deal costs more than your Senior Citizen discount/);
    expect(merchantOption()).toHaveAttribute("aria-describedby", reason.getAttribute("id"));
  });

  it("shows the option the order will use as the selected one when a recorded deal stopped being lawful", () => {
    // Checkout sends the recommendation in place of the refused choice, so the control must not present the
    // deal as both checked and disabled while the summary states the benefit will be used.
    const refusable = comparisonFixture({ merchantPayableCentavos: 25000, recommendedOption: "STATUTORY", merchantSelectable: false });
    render(<DiscountChoice comparison={refusable} merchantDealApplies claimType="SENIOR_CITIZEN" preference="MERCHANT" onChange={vi.fn()} />);

    expect(statutoryOption()).toBeChecked();
    expect(merchantOption()).not.toBeChecked();
    expect(merchantOption()).toBeDisabled();
  });

  it("offers no choice at all on a cart no deal applies to", () => {
    // The comparison is priced from the claim intent alone, so a restaurant with no applicable campaign
    // still gets a merchant candidate: the cart at catalog price. There is no deal to price, name or offer.
    const noDeal = comparisonFixture({ merchantPayableCentavos: 50000, recommendedOption: "STATUTORY", merchantSelectable: false });
    render(<DiscountChoice comparison={noDeal} merchantDealApplies={false} claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />);

    expect(screen.queryByRole("radiogroup", { name: "Which discount to use" })).toBeNull();
    expect(screen.queryByText(/restaurant deal/)).toBeNull();
    expect(screen.queryByText("₱500.00")).toBeNull();
  });

  it("explains a deal-locked cart the way the breakdown after payment does", () => {
    // Selector rule 2 decides this cart before any preference is read: every eligible line is already priced
    // by a deal, so both options cost the same and the deal is recommended. Design 11.1 gives this shape its
    // own sentence, because those items do qualify — a deal priced them — and both surfaces must agree.
    const dealLocked = comparisonFixture({ statutoryPayableCentavos: 20000, excludedRewardLineCount: 2 });
    render(<DiscountChoice comparison={dealLocked} merchantDealApplies claimType="SENIOR_CITIZEN" preference="STATUTORY" onChange={vi.fn()} />);

    expect(group()).toHaveTextContent("Items priced by a deal keep that deal. The Senior Citizen discount cannot also be applied to them, so no Senior Citizen discount applies to this order.");
    expect(group()).not.toHaveTextContent("No items on this order qualify");
    expect(statutoryOption()).toBeEnabled();
    expect(merchantOption()).toBeEnabled();
  });

  it("says when no item qualifies, so an offered benefit is not read as changeable", () => {
    // The same equal-amounts shape with nothing deal-locked: the order has no statutory-eligible line at
    // all, so there is no split to explain and asking for the benefit cannot change the outcome.
    const nothingEligible = comparisonFixture({ statutoryPayableCentavos: 20000 });
    render(<DiscountChoice comparison={nothingEligible} merchantDealApplies claimType="SENIOR_CITIZEN" preference="STATUTORY" onChange={vi.fn()} />);

    expect(group()).toHaveTextContent("No items on this order qualify for your Senior Citizen discount, so today’s deal will be used either way.");
    expect(group()).not.toHaveTextContent("already priced");
    expect(group()).not.toHaveTextContent("keep that deal");
    expect(statutoryOption()).toBeEnabled();
    expect(merchantOption()).toBeEnabled();
  });

  it("names the items a deal has already priced, so the choice is not read as applying to them", () => {
    const { rerender } = render(
      <DiscountChoice comparison={comparisonFixture({ excludedRewardLineCount: 1 })} merchantDealApplies claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />,
    );
    expect(group()).toHaveTextContent("1 item is already priced by a restaurant deal, so your discount does not apply to it.");

    rerender(<DiscountChoice comparison={comparisonFixture({ excludedRewardLineCount: 3 })} merchantDealApplies claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />);
    expect(group()).toHaveTextContent("3 items are already priced by a restaurant deal, so your discount does not apply to them.");

    rerender(<DiscountChoice comparison={comparisonFixture()} merchantDealApplies claimType="SENIOR_CITIZEN" preference="BEST" onChange={vi.fn()} />);
    expect(group()).not.toHaveTextContent("already priced");
  });
});
