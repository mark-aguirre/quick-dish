import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { SCENE, privacyNotice } from "../menu/menu.fixture";
import { SplitSheet } from "./SplitSheet";
import { line, round, tab } from "./tab.fixture";

const OPEN_TAB = tab();

describe("the split sheet", () => {
  it("sends an even split of the number of people the diners chose, and no amount of its own", () => {
    const onCreate = vi.fn();
    render(<SplitSheet tab={OPEN_TAB} scene={SCENE} privacy={privacyNotice} busy={false} onClose={() => undefined} onCreate={onCreate} />);

    fireEvent.click(screen.getByRole("button", { name: "Add a person" }));
    fireEvent.click(screen.getByRole("button", { name: "Split the bill" }));

    expect(onCreate).toHaveBeenCalledTimes(1);
    const body = onCreate.mock.calls[0]![0] as Record<string, unknown>;
    expect(body).toMatchObject({ mode: "EVEN", shareCount: 3 });
    expect(Object.keys(body).sort()).toEqual(["clientRequestId", "mode", "shareCount"]);
  });

  it("refuses to send a claim nobody named, because the restaurant cannot check an empty ID", () => {
    const onCreate = vi.fn();
    render(<SplitSheet tab={OPEN_TAB} scene={SCENE} privacy={privacyNotice} busy={false} onClose={() => undefined} onCreate={onCreate} />);

    fireEvent.click(screen.getByRole("checkbox", { name: /Senior Citizen or PWD discount/ }));
    expect(screen.getByRole("button", { name: "Split the bill" })).toBeDisabled();

    fireEvent.change(screen.getByLabelText("Full name on ID"), { target: { value: "Maria Santos" } });
    fireEvent.change(screen.getByLabelText("Senior Citizen ID number"), { target: { value: "SC-123456" } });
    // The evidence is complete and the notice has not been agreed to, which is not a claim this sheet sends.
    expect(screen.getByRole("button", { name: "Split the bill" })).toBeDisabled();

    fireEvent.click(screen.getByRole("checkbox", { name: /agree to Mang Tomas Grill using my name/ }));
    fireEvent.click(screen.getByRole("button", { name: "Split the bill" }));

    expect(onCreate).toHaveBeenCalledTimes(1);
    expect(onCreate.mock.calls[0]![0]).toMatchObject({
      statutoryClaim: {
        shareIndex: 0,
        type: "SENIOR_CITIZEN",
        consent: { noticeVersion: privacyNotice.noticeVersion, acknowledged: true },
        customerName: "Maria Santos",
        idType: "SENIOR_CITIZEN_ID",
        idReference: "SC-123456",
      },
    });
  });

  it("sends no claim at all when the notice could not be read, and still splits the bill", () => {
    const onCreate = vi.fn();
    render(<SplitSheet tab={OPEN_TAB} scene={SCENE} privacy={null} busy={false} onClose={() => undefined} onCreate={onCreate} />);

    expect(screen.queryByRole("checkbox", { name: /Senior Citizen or PWD discount/ })).toBeNull();
    expect(screen.getByText("Ask a staff member to add a Senior Citizen or PWD discount to a share.")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Split the bill" }));
    expect(Object.keys(onCreate.mock.calls[0]![0] as Record<string, unknown>).sort()).toEqual(["clientRequestId", "mode", "shareCount"]);
  });

  it("sends a split by item as whole units, and refuses one with a share that pays for nothing", () => {
    const onCreate = vi.fn();
    render(<SplitSheet tab={OPEN_TAB} scene={SCENE} privacy={privacyNotice} busy={false} onClose={() => undefined} onCreate={onCreate} />);

    fireEvent.click(screen.getByRole("radio", { name: /Split by item/ }));
    // Two units of one dish, so the sheet asks who pays for each of them.
    const units = screen.getAllByRole("combobox", { name: /Chicken Adobo/ });
    expect(units).toHaveLength(2);
    expect(screen.getByRole("button", { name: "Split the bill" })).toBeDisabled();

    fireEvent.change(units[0]!, { target: { value: "0" } });
    // One share still pays for nothing, which the server would refuse, so the sheet does not call it.
    expect(screen.getByRole("button", { name: "Split the bill" })).toBeDisabled();
    fireEvent.change(units[1]!, { target: { value: "1" } });
    fireEvent.click(screen.getByRole("button", { name: "Split the bill" }));

    expect(onCreate).toHaveBeenCalledTimes(1);
    const body = onCreate.mock.calls[0]![0] as { mode: string; assignments: Array<{ orderItemId: string; quantity: number; shareIndex: number }> };
    expect(body.mode).toBe("ITEMS");
    expect(body.assignments).toEqual([
      { roundPublicId: OPEN_TAB.rounds[0]!.publicId, orderItemId: OPEN_TAB.rounds[0]!.lines[0]!.orderItemId, quantity: 1, shareIndex: 0 },
      { roundPublicId: OPEN_TAB.rounds[0]!.publicId, orderItemId: OPEN_TAB.rounds[0]!.lines[0]!.orderItemId, quantity: 1, shareIndex: 1 },
    ]);
  });

  it("sends a split by seat with no assignment at all, because the seats answer it themselves", () => {
    const onCreate = vi.fn();
    const twoSeats = tab({
      rounds: [
        round(),
        round({ publicId: "66666666-6666-4666-8666-666666666666", roundSequence: 2, chairLabel: "Chair 02", lines: [line({ orderItemId: "bbbbbbbb-2222-4222-8222-bbbbbbbbbbbb" })] }),
      ],
    });
    render(<SplitSheet tab={twoSeats} scene={SCENE} privacy={privacyNotice} busy={false} onClose={() => undefined} onCreate={onCreate} />);

    fireEvent.click(screen.getByRole("radio", { name: /Split by seat/ }));
    expect(screen.getByText(/Chair 01, Chair 02/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Split the bill" }));

    expect(onCreate).toHaveBeenCalledTimes(1);
    const body = onCreate.mock.calls[0]![0] as Record<string, unknown>;
    expect(Object.keys(body).sort()).toEqual(["clientRequestId", "mode"]);
    expect(body.mode).toBe("SEATS");
  });

  it("does not offer a seat split when one seat ordered everything", () => {
    render(<SplitSheet tab={OPEN_TAB} scene={SCENE} privacy={privacyNotice} busy={false} onClose={() => undefined} onCreate={() => undefined} />);

    expect(screen.getByRole("radio", { name: /Split by seat/ })).toBeDisabled();
    expect(screen.getByText("Everything on this tab was ordered from one seat.")).toBeInTheDocument();
  });
});
