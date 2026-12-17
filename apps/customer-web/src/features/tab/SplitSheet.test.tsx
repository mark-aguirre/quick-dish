import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { SplitSheet } from "./SplitSheet";
import { tab } from "./tab.fixture";

const OPEN_TAB = tab();

describe("the split sheet", () => {
  it("sends an even split of the number of people the diners chose, and no amount of its own", () => {
    const onCreate = vi.fn();
    render(<SplitSheet tab={OPEN_TAB} busy={false} onClose={() => undefined} onCreate={onCreate} />);

    fireEvent.click(screen.getByRole("button", { name: "Add a person" }));
    fireEvent.click(screen.getByRole("button", { name: "Split the bill" }));

    expect(onCreate).toHaveBeenCalledTimes(1);
    const body = onCreate.mock.calls[0]![0] as Record<string, unknown>;
    expect(body).toMatchObject({ mode: "EVEN", shareCount: 3 });
    expect(Object.keys(body).sort()).toEqual(["clientRequestId", "mode", "shareCount"]);
  });

  it("refuses to send a claim nobody named, because the restaurant cannot check an empty ID", () => {
    const onCreate = vi.fn();
    render(<SplitSheet tab={OPEN_TAB} busy={false} onClose={() => undefined} onCreate={onCreate} />);

    fireEvent.click(screen.getByRole("checkbox", { name: /Senior Citizen or PWD discount/ }));
    expect(screen.getByRole("button", { name: "Split the bill" })).toBeDisabled();

    fireEvent.change(screen.getByLabelText("Full name on ID"), { target: { value: "Maria Santos" } });
    fireEvent.change(screen.getByLabelText("Senior Citizen ID number"), { target: { value: "SC-123456" } });
    fireEvent.click(screen.getByRole("button", { name: "Split the bill" }));

    expect(onCreate).toHaveBeenCalledTimes(1);
    expect(onCreate.mock.calls[0]![0]).toMatchObject({
      statutoryClaim: { shareIndex: 0, type: "SENIOR_CITIZEN", customerName: "Maria Santos", idType: "SENIOR_CITIZEN_ID", idReference: "SC-123456" },
    });
  });

  it("says who splits a bill by item or by seat, rather than offering what it cannot send", () => {
    render(<SplitSheet tab={OPEN_TAB} busy={false} onClose={() => undefined} onCreate={() => undefined} />);

    expect(screen.getByRole("radio", { name: /Split by item/ })).toBeDisabled();
    expect(screen.getByRole("radio", { name: /Split by seat/ })).toBeDisabled();
    expect(screen.getAllByText("Ask a staff member to split the bill this way.")).toHaveLength(2);
  });
});
