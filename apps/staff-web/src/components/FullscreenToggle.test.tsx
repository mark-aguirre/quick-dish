import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { FullscreenToggle } from "./FullscreenToggle";

let fullscreenElement: Element | null;
const requestFullscreen = vi.fn<() => Promise<void>>();
const exitFullscreen = vi.fn<() => Promise<void>>();
const originalRequest = Object.getOwnPropertyDescriptor(document.documentElement, "requestFullscreen");
const originalExit = Object.getOwnPropertyDescriptor(document, "exitFullscreen");
const originalElement = Object.getOwnPropertyDescriptor(document, "fullscreenElement");

function restoreProperty(target: object, property: PropertyKey, descriptor?: PropertyDescriptor) {
  if (descriptor) Object.defineProperty(target, property, descriptor);
  else Reflect.deleteProperty(target, property);
}

beforeEach(() => {
  fullscreenElement = null;
  requestFullscreen.mockReset().mockResolvedValue(undefined);
  exitFullscreen.mockReset().mockResolvedValue(undefined);
  Object.defineProperty(document.documentElement, "requestFullscreen", { configurable: true, value: requestFullscreen });
  Object.defineProperty(document, "exitFullscreen", { configurable: true, value: exitFullscreen });
  Object.defineProperty(document, "fullscreenElement", { configurable: true, get: () => fullscreenElement });
});

afterEach(() => {
  cleanup();
  restoreProperty(document.documentElement, "requestFullscreen", originalRequest);
  restoreProperty(document, "exitFullscreen", originalExit);
  restoreProperty(document, "fullscreenElement", originalElement);
});

describe("FullscreenToggle", () => {
  it.each(["requestFullscreen", "exitFullscreen"])("stays hidden when %s is unavailable", (missingMethod) => {
    const target = missingMethod === "requestFullscreen" ? document.documentElement : document;
    Reflect.deleteProperty(target, missingMethod);

    render(<FullscreenToggle />);

    expect(screen.queryByRole("button")).not.toBeInTheDocument();
  });

  it("enters, reflects browser fullscreen changes, and exits", () => {
    render(<FullscreenToggle />);

    fireEvent.click(screen.getByRole("button", { name: "Enter full screen" }));
    expect(requestFullscreen).toHaveBeenCalledOnce();

    fullscreenElement = document.documentElement;
    act(() => document.dispatchEvent(new Event("fullscreenchange")));
    const exitButton = screen.getByRole("button", { name: "Exit full screen" });
    expect(exitButton).toHaveAttribute("title", "Exit full screen");

    fireEvent.click(exitButton);
    expect(exitFullscreen).toHaveBeenCalledOnce();

    fullscreenElement = null;
    act(() => document.dispatchEvent(new Event("fullscreenchange")));
    expect(screen.getByRole("button", { name: "Enter full screen" })).toBeInTheDocument();
  });

  it("remains usable when the browser refuses fullscreen", async () => {
    requestFullscreen.mockRejectedValueOnce(new DOMException("Fullscreen denied", "NotAllowedError"));
    render(<FullscreenToggle />);

    fireEvent.click(screen.getByRole("button", { name: "Enter full screen" }));

    await waitFor(() => expect(requestFullscreen).toHaveBeenCalledOnce());
    expect(screen.getByRole("button", { name: "Enter full screen" })).toBeEnabled();
  });
});
