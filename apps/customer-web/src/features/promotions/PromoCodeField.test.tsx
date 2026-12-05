import { useState } from "react";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { PromoCodeField } from "./PromoCodeField";
import { normalizePromoCode } from "./promotion-schema";

describe("PromoCodeField", () => {
  it("stays compact until the diner opens it, then normalizes and applies the code", () => {
    const onApply = vi.fn();
    render(<PromoCodeField appliedCode={null} outcome="NOT_ENTERED" busy={false} onApply={onApply} onRemove={vi.fn()} />);
    const trigger = screen.getByRole("button", { name: /add a promo code/i });
    expect(trigger).toHaveAttribute("aria-expanded", "false");
    expect(screen.queryByLabelText(/enter a promo code/i)).toBeNull();

    fireEvent.click(trigger);
    expect(trigger).toHaveAttribute("aria-expanded", "true");
    fireEvent.change(screen.getByLabelText(/enter a promo code/i), { target: { value: " welcome100 " } });
    fireEvent.click(screen.getByRole("button", { name: "Apply" }));

    expect(onApply).toHaveBeenCalledWith("WELCOME100");
    expect(normalizePromoCode(" welcome100 ")).toBe("WELCOME100");
  });

  it("does not apply an empty code and waits while the server prices the cart", () => {
    const onApply = vi.fn();
    const { rerender } = render(<PromoCodeField appliedCode={null} outcome="NOT_ENTERED" busy={false} onApply={onApply} onRemove={vi.fn()} />);
    fireEvent.click(screen.getByRole("button", { name: /add a promo code/i }));
    expect(screen.getByRole("button", { name: "Apply" })).toBeDisabled();
    fireEvent.change(screen.getByLabelText(/enter a promo code/i), { target: { value: "   " } });
    expect(screen.getByRole("button", { name: "Apply" })).toBeDisabled();

    rerender(<PromoCodeField appliedCode={null} outcome="NOT_ENTERED" busy onApply={onApply} onRemove={vi.fn()} />);
    fireEvent.change(screen.getByLabelText(/enter a promo code/i), { target: { value: "WELCOME100" } });
    expect(screen.getByRole("button", { name: "Apply" })).toBeDisabled();
    expect(onApply).not.toHaveBeenCalled();
  });

  it("names the applied code and returns focus to the field when removed", async () => {
    function Harness() {
      const [code, setCode] = useState<string | null>("WELCOME100");
      return <PromoCodeField appliedCode={code} outcome={code ? "APPLIED" : "NOT_ENTERED"} busy={false} onApply={setCode} onRemove={() => setCode(null)} />;
    }
    render(<Harness />);
    expect(screen.getByRole("status")).toHaveTextContent("Code WELCOME100 applied.");
    fireEvent.click(screen.getByRole("button", { name: /remove code/i }));
    await waitFor(() => expect(screen.getByLabelText(/enter a promo code/i)).toHaveFocus());
  });

  it("gives one generic message for a code that cannot be used", () => {
    render(<PromoCodeField appliedCode="NOPE" outcome="UNAVAILABLE" busy={false} onApply={vi.fn()} onRemove={vi.fn()} />);
    expect(screen.getByRole("alert")).toHaveTextContent("This code can’t be used for this order.");
    expect(screen.getByRole("alert").textContent).not.toMatch(/expired|paused|unknown|another restaurant|limit/i);
  });

  it("explains that automatic deals already save at least as much", () => {
    render(<PromoCodeField appliedCode="WEAK100" outcome="BETTER_AUTOMATIC_DEAL" busy={false} onApply={vi.fn()} onRemove={vi.fn()} />);
    expect(screen.getByRole("status")).toHaveTextContent(/already save you at least as much/i);
    expect(screen.getByRole("status")).toHaveTextContent(/pay no more/i);
  });

  it("keeps the expanded entry field and action keyboard reachable", () => {
    render(<PromoCodeField appliedCode={null} outcome="NOT_ENTERED" busy={false} onApply={vi.fn()} onRemove={vi.fn()} />);
    fireEvent.click(screen.getByRole("button", { name: /add a promo code/i }));
    const field = screen.getByLabelText(/enter a promo code/i);
    expect(field).not.toHaveAttribute("tabindex");
    expect(field).toHaveAttribute("autocapitalize", "characters");
    expect(field).toHaveAttribute("maxlength", "64");
    expect(screen.getByRole("button", { name: "Apply" })).not.toHaveAttribute("tabindex");
  });
});
