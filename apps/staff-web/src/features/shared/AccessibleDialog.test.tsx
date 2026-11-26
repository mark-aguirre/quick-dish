import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { useState } from "react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { AccessibleDialog } from "./AccessibleDialog";

let originalShowModal: PropertyDescriptor | undefined;

beforeEach(() => {
  originalShowModal = Object.getOwnPropertyDescriptor(HTMLDialogElement.prototype, "showModal");
  Object.defineProperty(HTMLDialogElement.prototype, "showModal", {
    configurable: true,
    value: vi.fn(function showModal(this: HTMLDialogElement) { this.setAttribute("open", ""); }),
  });
});

afterEach(() => {
  cleanup();
  if (originalShowModal) Object.defineProperty(HTMLDialogElement.prototype, "showModal", originalShowModal);
  else delete (HTMLDialogElement.prototype as { showModal?: () => void }).showModal;
});

it("contains modal focus, closes safely on Escape, and restores the trigger", async () => {
  function Harness() {
    const [open, setOpen] = useState(false);
    return <><button type="button" onClick={() => setOpen(true)}>Open dialog</button>{open && <AccessibleDialog labelledBy="test-dialog-title" onClose={() => setOpen(false)}><h2 id="test-dialog-title">Test dialog</h2><button type="button" data-dialog-initial-focus>Cancel</button><button type="button">Confirm</button></AccessibleDialog>}</>;
  }

  render(<Harness />);
  const trigger = screen.getByRole("button", { name: "Open dialog" });
  trigger.focus();
  fireEvent.click(trigger);
  const dialog = screen.getByRole("dialog");
  const cancel = screen.getByRole("button", { name: "Cancel" });
  const confirm = screen.getByRole("button", { name: "Confirm" });

  expect(HTMLDialogElement.prototype.showModal).toHaveBeenCalledOnce();
  expect(cancel).toHaveFocus();
  confirm.focus();
  fireEvent.keyDown(dialog, { key: "Tab" });
  expect(cancel).toHaveFocus();
  cancel.focus();
  fireEvent.keyDown(dialog, { key: "Tab", shiftKey: true });
  expect(confirm).toHaveFocus();

  fireEvent(dialog, new Event("cancel", { cancelable: true }));
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  expect(trigger).toHaveFocus();
});
