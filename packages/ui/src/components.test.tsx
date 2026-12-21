import { readFileSync } from "node:fs";
import { join } from "node:path";
import { createRef } from "react";
import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { Button, Field, Money, StatusBadge, formatPhp } from "./index";

// Vitest runs each package from its own directory.
const source = (file: string) => readFileSync(join(process.cwd(), "src", file), "utf8");
const tokensCss = source("styles/tokens.css");

function token(name: string): string {
  const match = new RegExp(`--${name}:\\s*(#[0-9a-fA-F]{6})\\s*;`).exec(tokensCss);
  if (!match?.[1]) throw new Error(`Token --${name} is not a hex colour in tokens.css`);
  return match[1];
}

function luminance(hex: string): number {
  const channels = [1, 3, 5].map((start) => {
    const value = Number.parseInt(hex.slice(start, start + 2), 16) / 255;
    return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * channels[0]! + 0.7152 * channels[1]! + 0.0722 * channels[2]!;
}

function contrast(foreground: string, background: string): number {
  const [light, dark] = [luminance(token(foreground)), luminance(token(background))].sort((a, b) => b - a);
  return (light! + 0.05) / (dark! + 0.05);
}

describe("formatPhp", () => {
  it.each([
    [43500, "₱435.00"],
    [0, "₱0.00"],
    [5, "₱0.05"],
    [100, "₱1.00"],
    [99999, "₱999.99"],
    [123456789, "₱1,234,567.89"],
    [Number.MAX_SAFE_INTEGER, "₱90,071,992,547,409.91"],
  ])("formats %d centavos as %s", (centavos, expected) => {
    expect(formatPhp(centavos)).toBe(expected);
  });

  it.each([1.5, 0.1, -1, -43500, Number.NaN, Number.POSITIVE_INFINITY, Number.MAX_SAFE_INTEGER + 1, 1e21])("rejects %s", (value) => {
    expect(() => formatPhp(value)).toThrowError(RangeError);
  });

  it("rejects values that are not numbers", () => {
    expect(() => formatPhp("100" as unknown as number)).toThrowError(RangeError);
  });
});

describe("Money", () => {
  it("renders the formatted amount with a machine-readable centavo value", () => {
    render(<Money centavos={43500} />);
    const amount = screen.getByText("₱435.00");
    expect(amount.tagName).toBe("DATA");
    expect(amount).toHaveAttribute("value", "43500");
    expect(amount).toHaveClass("qd-money");
  });

  it("passes through class names and element attributes", () => {
    render(<Money centavos={100} className="extra" data-testid="price" />);
    expect(screen.getByTestId("price")).toHaveClass("qd-money", "extra");
  });
});

describe("Button", () => {
  it("is a native button named by its content and never submits by accident", () => {
    render(<Button>View order</Button>);
    const button = screen.getByRole("button", { name: "View order" });
    expect(button.tagName).toBe("BUTTON");
    expect(button).toHaveAttribute("type", "button");
    expect(button).toHaveClass("qd-button", "qd-button--primary", "qd-focusable");
  });

  it("supports an explicit submit type, variants and an accessible name for icon-only use", () => {
    render(
      <Button type="submit" variant="secondary" aria-label="Remove one pork sisig">
        −
      </Button>,
    );
    const button = screen.getByRole("button", { name: "Remove one pork sisig" });
    expect(button).toHaveAttribute("type", "submit");
    expect(button).toHaveClass("qd-button--secondary");
  });

  it("forwards its ref and click handler", () => {
    const ref = createRef<HTMLButtonElement>();
    const onClick = vi.fn();
    render(
      <Button ref={ref} onClick={onClick}>
        Add
      </Button>,
    );
    fireEvent.click(screen.getByRole("button", { name: "Add" }));
    expect(ref.current).toBe(screen.getByRole("button", { name: "Add" }));
    expect(onClick).toHaveBeenCalledTimes(1);
  });

  it("can take keyboard focus", () => {
    render(<Button>Add</Button>);
    const button = screen.getByRole("button", { name: "Add" });
    button.focus();
    expect(button).toHaveFocus();
    expect(button.tabIndex).toBe(0);
  });

  it("is natively disabled, unfocusable and silent when disabled", () => {
    const onClick = vi.fn();
    render(
      <Button disabled onClick={onClick}>
        Pay
      </Button>,
    );
    const button = screen.getByRole("button", { name: "Pay" });
    expect(button).toBeDisabled();
    fireEvent.click(button);
    expect(onClick).not.toHaveBeenCalled();
  });

  it("stays focusable while loading, announces busy and ignores activation", () => {
    const onClick = vi.fn();
    const onSubmit = vi.fn((event: { preventDefault: () => void }) => event.preventDefault());
    render(
      <form onSubmit={onSubmit}>
        <Button type="submit" loading onClick={onClick}>
          Pay now
        </Button>
      </form>,
    );
    const button = screen.getByRole("button", { name: "Pay now" });
    expect(button).toHaveAttribute("aria-busy", "true");
    expect(button).toHaveAttribute("aria-disabled", "true");
    expect(button).not.toBeDisabled();
    button.focus();
    expect(button).toHaveFocus();
    fireEvent.click(button);
    expect(onClick).not.toHaveBeenCalled();
    expect(onSubmit).not.toHaveBeenCalled();
  });
});

describe("Field", () => {
  it("labels the input and links hint and error as its description", () => {
    render(<Field label="Table label" hint="Up to 40 characters" error="Enter a table label" required />);
    const input = screen.getByRole("textbox", { name: /Table label/ });
    expect(input).toBeRequired();
    expect(input).toBeInvalid();
    expect(input).toHaveAccessibleDescription("Up to 40 characters Error: Enter a table label");
    expect(input).toHaveClass("qd-focusable");
  });

  it("is valid and has no error markup without an error", () => {
    render(<Field label="Search" hint="Dishes and drinks" />);
    const input = screen.getByRole("textbox", { name: "Search" });
    expect(input).not.toHaveAttribute("aria-invalid");
    expect(input).toHaveAccessibleDescription("Dishes and drinks");
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("announces the error and prefixes it so colour is not the only cue", () => {
    render(<Field label="Email" error="Enter an email address" />);
    expect(screen.getByRole("alert")).toHaveTextContent("Error: Enter an email address");
  });

  it("gives each field a unique id and honours an explicit one", () => {
    render(
      <>
        <Field label="First" />
        <Field label="Second" />
        <Field label="Third" id="custom-id" />
      </>,
    );
    const ids = ["First", "Second", "Third"].map((name) => screen.getByLabelText(name).id);
    expect(new Set(ids).size).toBe(3);
    expect(ids[2]).toBe("custom-id");
  });

  it("forwards its ref and native input attributes", () => {
    const ref = createRef<HTMLInputElement>();
    render(<Field ref={ref} label="Phone" type="tel" inputMode="tel" autoComplete="tel" maxLength={20} />);
    const input = screen.getByLabelText("Phone");
    expect(ref.current).toBe(input);
    expect(input).toHaveAttribute("type", "tel");
    expect(input).toHaveAttribute("maxlength", "20");
  });

  it("keeps a disabled field labelled and disabled", () => {
    render(<Field label="Table" disabled />);
    expect(screen.getByRole("textbox", { name: "Table" })).toBeDisabled();
  });
});

describe("StatusBadge", () => {
  const tones = ["neutral", "info", "success", "warning", "danger"] as const;

  it("exposes the status as text with an accessible prefix", () => {
    render(<StatusBadge tone="success">Paid</StatusBadge>);
    const badge = screen.getByText("Paid").closest(".qd-status");
    expect(badge).toHaveTextContent("Status: Paid");
    expect(badge).toHaveClass("qd-status--success");
  });

  it("lets callers name what the status describes", () => {
    render(
      <StatusBadge tone="warning" label="Payment">
        Awaiting payment
      </StatusBadge>,
    );
    expect(screen.getByText("Awaiting payment").closest(".qd-status")).toHaveTextContent("Payment: Awaiting payment");
  });

  it("never relies on colour alone: each tone has its own hidden glyph and visible text", () => {
    const glyphs = tones.map((tone) => {
      const { container, unmount } = render(<StatusBadge tone={tone}>{tone}</StatusBadge>);
      const icon = container.querySelector("svg");
      expect(icon).toHaveAttribute("aria-hidden", "true");
      expect(icon).toHaveAttribute("focusable", "false");
      const glyph = icon?.innerHTML ?? "";
      unmount();
      return glyph;
    });
    expect(new Set(glyphs).size).toBe(tones.length);
  });

  it("is not a live region or interactive control", () => {
    render(<StatusBadge tone="info">Preparing</StatusBadge>);
    expect(screen.queryByRole("status")).not.toBeInTheDocument();
    expect(screen.queryByRole("button")).not.toBeInTheDocument();
  });
});

describe("tokens.css", () => {
  it("defines the approved brand variables", () => {
    expect(token("qd-green")).toBe("#0d4b3a");
    expect(token("qd-mango")).toBe("#f7c948");
    expect(tokensCss).toMatch(/--qd-font-sans:[^;]*Familjen Grotesk/);
  });

  it.each([
    ["qd-ink", "qd-paper", 4.5],
    ["qd-ink", "qd-surface", 4.5],
    ["qd-ink", "qd-mango", 4.5],
    ["qd-muted", "qd-paper", 4.5],
    ["qd-muted", "qd-surface", 4.5],
    ["qd-muted", "qd-mint", 4.5],
    ["qd-on-green", "qd-green", 4.5],
    ["qd-on-green", "qd-green-strong", 4.5],
    ["qd-green", "qd-surface", 4.5],
    ["qd-green", "qd-mango", 4.5],
    ["qd-on-danger", "qd-danger", 4.5],
    ["qd-neutral-fg", "qd-neutral-bg", 4.5],
    ["qd-info-fg", "qd-info-bg", 4.5],
    ["qd-success-fg", "qd-success-bg", 4.5],
    ["qd-warning-fg", "qd-warning-bg", 4.5],
    ["qd-danger-fg", "qd-danger-bg", 4.5],
    ["qd-danger-fg", "qd-surface", 4.5],
    ["qd-border-control", "qd-surface", 3],
    ["qd-focus", "qd-surface", 3],
    ["qd-focus", "qd-paper", 3],
    ["qd-focus", "qd-mint", 3],
    ["qd-focus-on-dark", "qd-green", 3],
    ["qd-focus", "qd-mango", 3],
  ])("keeps %s on %s at %d:1 or better", (foreground, background, minimum) => {
    expect(contrast(foreground, background)).toBeGreaterThanOrEqual(minimum);
  });

  it("sizes controls to at least 44x44 pixels", () => {
    expect(tokensCss).toMatch(/--qd-target-min:\s*44px/);
    expect(tokensCss).toMatch(/\.qd-button\s*\{[^}]*min-height:\s*var\(--qd-target-min\)/);
    expect(tokensCss).toMatch(/\.qd-button\s*\{[^}]*min-width:\s*var\(--qd-target-min\)/);
    expect(tokensCss).toMatch(/\.qd-field__input\s*\{[^}]*min-height:\s*var\(--qd-target-min\)/);
  });

  it("draws a visible focus ring for keyboard users on the shared focus class", () => {
    expect(tokensCss).toMatch(/\.qd-focusable:focus-visible\s*\{[^}]*outline:\s*3px solid var\(--qd-focus\)/);
    expect(tokensCss).toMatch(/\.qd-focusable:focus-visible\s*\{[^}]*outline-offset:\s*2px/);
    expect(tokensCss).not.toMatch(/outline:\s*(none|0)\b/);
  });

  it("styles disabled, busy and reduced-motion states", () => {
    expect(tokensCss).toMatch(/\.qd-button:disabled/);
    expect(tokensCss).toMatch(/\.qd-button\[aria-busy="true"\]/);
    expect(tokensCss).toMatch(/prefers-reduced-motion:\s*reduce/);
  });

  it("keeps the package entry free of CSS and browser globals", () => {
    const entry = source("index.ts");
    expect(entry).not.toMatch(/\.css|window\.|document\.|localStorage/);
  });
});
