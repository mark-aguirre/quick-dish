import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { TaxSettingsCard } from "./TaxSettingsCard";
import type { TaxDraft } from "./settings-view";

const onChange = vi.fn();

function draft(overrides: Partial<TaxDraft> = {}): TaxDraft {
  return {
    vatRegistration: "VAT_REGISTERED",
    registeredName: "Casa Verde Food Corporation",
    tin: "123456789000",
    businessAddress: "12 Mabini Street, Cebu City",
    branchCode: "0001",
    birPermit: "",
    invoiceSeries: "",
    birPermitNumber: "",
    birPermitIssuedOn: "",
    birPermitValidUntil: "",
    birMin: "",
    birSerialNumber: "",
    birAccreditationNumber: "",
    invoiceSeriesPrefix: "",
    invoiceSeriesStart: "1",
    invoiceSeriesEnd: "",
    ...overrides,
  };
}

function renderCard(overrides: Partial<TaxDraft> = {}, props: Partial<Parameters<typeof TaxSettingsCard>[0]> = {}) {
  return render(
    <TaxSettingsCard
      tax={draft(overrides)}
      official={false}
      seriesLocked={false}
      seriesExhausted={false}
      busy={false}
      onChange={onChange}
      {...props}
    />,
  );
}

afterEach(() => { cleanup(); onChange.mockReset(); });

describe("TaxSettingsCard", () => {
  it("takes the permit details a receipt prints, each as its own field", () => {
    renderCard();

    for (const label of ["Permit number", "Permit issued on", "Permit valid until", "Machine identification number (MIN)", "POS serial number", "Accreditation number", "Series prefix", "Series start", "Series end"]) {
      expect(screen.getByLabelText(label), label).toBeInTheDocument();
    }
  });

  it("refuses a series prefix the server would refuse, before it is saved", () => {
    renderCard({ invoiceSeriesPrefix: "OR/2026" });

    expect(screen.getByTestId("tax-error")).toHaveTextContent("Use 1 to 8 characters of A-Z, 0-9 and - for the series prefix.");
  });

  it("refuses a series start outside the range a printed number can hold", () => {
    renderCard({ invoiceSeriesStart: "99999999999" });

    expect(screen.getByTestId("tax-error")).toHaveTextContent("Enter a series start from 1 to 9,999,999,999.");
  });

  it("refuses a series end below its start, and a permit that expires before it was issued", () => {
    const { unmount } = renderCard({ invoiceSeriesStart: "500", invoiceSeriesEnd: "100" });
    expect(screen.getByTestId("tax-error")).toHaveTextContent("The series end cannot be below its start.");
    unmount();

    renderCard({ birPermitIssuedOn: "2026-03-23", birPermitValidUntil: "2025-03-23" });
    expect(screen.getByTestId("tax-error")).toHaveTextContent("The permit cannot expire before it was issued.");
  });

  it("holds the series start and end still once the first receipt has been issued", () => {
    renderCard({}, { seriesLocked: true });

    expect(screen.getByLabelText("Series start")).toBeDisabled();
    expect(screen.getByLabelText("Series end")).toBeDisabled();
    // The prefix stays editable: it is frozen per receipt, so changing it never restates an issued document.
    expect(screen.getByLabelText("Series prefix")).toBeEnabled();
  });

  it("says the series is used up without suggesting a sale will be refused", () => {
    renderCard({}, { seriesExhausted: true });

    expect(screen.getByTestId("tax-series-exhausted")).toHaveTextContent("Receipts are still issued and numbered; apply for your next series.");
  });

  it("never claims QuickDish is accredited, whether or not a permit has been entered", () => {
    const { unmount } = renderCard();
    expect(screen.getByTestId("tax-official-state")).toHaveTextContent("Entering a permit does not make QuickDish BIR-accredited");
    unmount();

    renderCard({}, { official: true });
    expect(screen.getByTestId("tax-official-state")).toHaveTextContent("Official receipt");
    expect(screen.getByTestId("tax-official-state")).toHaveTextContent("Entering a permit does not make QuickDish BIR-accredited");
  });

  it("keeps a typed prefix in the characters a permit states", () => {
    renderCard();

    fireEvent.change(screen.getByLabelText("Series prefix"), { target: { value: "or-" } });

    expect(onChange).toHaveBeenCalledWith(expect.objectContaining({ invoiceSeriesPrefix: "OR-" }));
  });
});
