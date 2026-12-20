import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { RequestIntakeForm } from "./RequestIntakeForm";
import type { IntakeValues } from "./RequestIntakeForm";

const onSubmit = vi.fn<(values: IntakeValues) => void>();
const onCancel = vi.fn();

const TEAM = [
  { id: "11111111-1111-4111-8111-111111111111", displayName: "Ana Cruz" },
  { id: "22222222-2222-4222-8222-222222222222", displayName: "Ben Reyes" },
];

function openForm(busy = false) {
  return render(<RequestIntakeForm team={TEAM} busy={busy} onCancel={onCancel} onSubmit={onSubmit} />);
}

function fill(label: string | RegExp, value: string) {
  fireEvent.change(screen.getByLabelText(label), { target: { value } });
}

function record() {
  fireEvent.click(screen.getByRole("button", { name: "Record the request" }));
}

beforeEach(() => {
  onSubmit.mockReset();
  onCancel.mockReset();
});

afterEach(cleanup);

describe("RequestIntakeForm", () => {
  it("records a diner's access request with the contact trimmed and no team member", () => {
    openForm();
    fill("Name they gave", "  Maria Santos  ");
    fill(/Where to send the answer/, " maria.santos@example.test ");
    fill(/in your words/, "  Asked what we hold.  ");

    record();

    expect(onSubmit).toHaveBeenCalledWith({
      subjectKind: "DINER",
      requestKind: "ACCESS",
      channel: "IN_PERSON",
      requesterName: "Maria Santos",
      requesterContact: "maria.santos@example.test",
      subjectUserId: null,
      note: "Asked what we hold.",
    });
  });

  it("sends no note at all rather than an empty one", () => {
    openForm();
    fill("Name they gave", "Maria Santos");
    fill(/Where to send the answer/, "09171234567");
    fill(/in your words/, "   ");

    record();

    expect(onSubmit.mock.calls[0]![0]!.note).toBeNull();
  });

  it("asks which team member a staff request is about, and only then", () => {
    openForm();
    expect(screen.queryByLabelText("Which team member")).toBeNull();

    fireEvent.change(screen.getByLabelText("Who it is about"), { target: { value: "STAFF" } });

    const picker = screen.getByLabelText("Which team member");
    expect(picker).toBeInTheDocument();
    expect(screen.getByRole("option", { name: "Ana Cruz" })).toBeInTheDocument();
    fill("Name they gave", "Ana Cruz");
    fill(/Where to send the answer/, "ana@example.test");

    record();

    expect(onSubmit).not.toHaveBeenCalled();
    expect(screen.getByRole("alert")).toHaveTextContent("Choose the team member the request is about.");

    fireEvent.change(picker, { target: { value: TEAM[1]!.id } });
    record();

    expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({
      subjectKind: "STAFF",
      subjectUserId: TEAM[1]!.id,
    }));
  });

  it("carries the kind and the channel the person actually chose", () => {
    openForm();
    fireEvent.change(screen.getByLabelText("What they asked for"), { target: { value: "DELETION" } });
    fireEvent.change(screen.getByLabelText("How it arrived"), { target: { value: "LETTER" } });
    fill("Name they gave", "Maria Santos");
    fill(/Where to send the answer/, "maria.santos@example.test");

    record();

    expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({
      requestKind: "DELETION",
      channel: "LETTER",
    }));
  });

  it("refuses a blank name, a malformed contact and an over-long note before anything is sent", () => {
    openForm();

    record();
    expect(screen.getByRole("alert")).toHaveTextContent("Enter the name the requester gave.");

    fill("Name they gave", "Maria Santos");
    record();
    expect(screen.getByRole("alert")).toHaveTextContent("Enter where the answer should be sent.");

    fill(/Where to send the answer/, "maria");
    record();
    expect(screen.getByRole("alert")).toHaveTextContent(/email address, or a phone number/);

    fill(/Where to send the answer/, "maria.santos@example.test");
    fill(/in your words/, "a".repeat(1001));
    record();
    expect(screen.getByRole("alert")).toHaveTextContent("Keep the note to 1000 characters.");

    expect(onSubmit).not.toHaveBeenCalled();
  });

  it("clears the refusal once the form is good, rather than leaving it under a valid entry", () => {
    openForm();
    record();
    expect(screen.getByRole("alert")).toBeInTheDocument();

    fill("Name they gave", "Maria Santos");
    fill(/Where to send the answer/, "maria.santos@example.test");
    record();

    expect(screen.queryByRole("alert")).toBeNull();
    expect(onSubmit).toHaveBeenCalledTimes(1);
  });

  it("says the service level is the restaurant's own and not a statutory deadline", () => {
    openForm();

    expect(screen.getByText(/15 days/)).toBeInTheDocument();
    expect(screen.getByText(/not a[\s\S]*statutory deadline/)).toBeInTheDocument();
    expect(screen.getByText(/stored encrypted and read back only as a mask/)).toBeInTheDocument();
  });

  it("bounds the two free-text fields in the markup as well as on submit", () => {
    openForm();

    expect(screen.getByLabelText("Name they gave")).toHaveAttribute("maxLength", "120");
    expect(screen.getByLabelText(/Where to send the answer/)).toHaveAttribute("maxLength", "254");
    expect(screen.getByLabelText(/in your words/)).toHaveAttribute("maxLength", "1000");
  });

  it("disables every control while a request is in flight", () => {
    openForm(true);

    for (const label of ["Who it is about", "What they asked for", "How it arrived", "Name they gave"]) {
      expect(screen.getByLabelText(label), label).toBeDisabled();
    }
    expect(screen.getByLabelText(/Where to send the answer/)).toBeDisabled();
    expect(screen.getByLabelText(/in your words/)).toBeDisabled();
    expect(screen.getByRole("button", { name: "Record the request" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Cancel" })).toBeDisabled();
  });

  it("cancels without sending anything", () => {
    openForm();
    fill("Name they gave", "Maria Santos");

    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

    expect(onCancel).toHaveBeenCalledTimes(1);
    expect(onSubmit).not.toHaveBeenCalled();
  });
});
