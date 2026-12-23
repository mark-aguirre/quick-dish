import { act, cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ADMIN_PROFILE, CASHIER_PROFILE, KITCHEN_PROFILE, MANAGER_PROFILE } from "../../test/session-fixtures";
import { AppShell } from "../../components/AppShell";
import { OwnerTour } from "./OwnerTour";
import { OWNER_TOUR_STEPS, REPLAY_TOUR_EVENT, resetTourSession, tourStorageKey } from "./owner-tour";

vi.mock("next/navigation", async () => (await import("../../test/next-mocks")).navigationModule());

const seen = (id: string) => localStorage.getItem(tourStorageKey(id));
const dialog = () => screen.queryByRole("dialog", { hidden: true });
const renderTour = (profile = ADMIN_PROFILE) => render(<OwnerTour userId={profile.id} roles={profile.roles} />);
const placement = () => dialog()?.dataset.placement;

/** jsdom lays nothing out, so a step's target needs a rect before the popover can point at it. */
function stubRect(element: HTMLElement, rect: { top: number; left: number; width: number; height: number }) {
  element.getBoundingClientRect = () => ({ ...rect, right: rect.left + rect.width, bottom: rect.top + rect.height, x: rect.left, y: rect.top, toJSON: () => ({}) }) as DOMRect;
}

/** A stand-in for a rail nav row; jsdom cannot follow the link, so the click never navigates. */
function navLink(href: string) {
  const link = document.createElement("a");
  link.className = "qs-nav__link";
  link.setAttribute("href", href);
  link.addEventListener("click", (event) => event.preventDefault());
  document.body.append(link);
  return link;
}

const goToStep = (index: number) => {
  for (let step = 1; step <= index; step += 1) fireEvent.click(screen.getByRole("button", { name: "Next", hidden: true }));
};

beforeEach(() => {
  localStorage.clear();
  resetTourSession();
});
afterEach(() => {
  cleanup();
  document.body.querySelectorAll(".qs-nav__link").forEach((link) => link.remove());
});

describe("OwnerTour", () => {
  it("shows the first step to an owner on first login", () => {
    renderTour();
    expect(dialog()).not.toBeNull();
    expect(screen.getByRole("heading", { name: "Welcome to QuickDish", hidden: true })).toBeTruthy();
    expect(screen.getByText("Step 1 of 6")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Back", hidden: true }).hasAttribute("disabled")).toBe(true);
  });

  it("moves through every step with Next and Back, ending on Done", () => {
    renderTour();
    for (let index = 1; index < OWNER_TOUR_STEPS.length; index += 1) {
      fireEvent.click(screen.getByRole("button", { name: "Next", hidden: true }));
      expect(screen.getByRole("heading", { name: OWNER_TOUR_STEPS[index].title, hidden: true })).toBeTruthy();
    }
    expect(screen.queryByRole("button", { name: "Next", hidden: true })).toBeNull();
    expect(screen.queryByRole("button", { name: "Skip tour", hidden: true })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Back", hidden: true }));
    expect(screen.getByText("Step 5 of 6")).toBeTruthy();
  });

  it("moves focus to the step title when the step changes", () => {
    renderTour();
    fireEvent.click(screen.getByRole("button", { name: "Next", hidden: true }));
    expect(document.activeElement).toBe(screen.getByRole("heading", { name: "Add your menu", hidden: true }));
  });

  it("Skip closes the tour and remembers it", () => {
    renderTour();
    fireEvent.click(screen.getByRole("button", { name: "Skip tour", hidden: true }));
    expect(dialog()).toBeNull();
    expect(seen(ADMIN_PROFILE.id)).toBe("done");
  });

  it("Esc closes the tour and remembers it", () => {
    renderTour();
    fireEvent.keyDown(dialog()!, { key: "Escape" });
    expect(dialog()).toBeNull();
    expect(seen(ADMIN_PROFILE.id)).toBe("done");
  });

  it("Done closes the tour and remembers it", () => {
    renderTour();
    for (let index = 1; index < OWNER_TOUR_STEPS.length; index += 1) fireEvent.click(screen.getByRole("button", { name: "Next", hidden: true }));
    fireEvent.click(screen.getByRole("button", { name: "Done", hidden: true }));
    expect(dialog()).toBeNull();
    expect(seen(ADMIN_PROFILE.id)).toBe("done");
  });

  it("stays hidden after a reload once completed, but still shows for another owner", () => {
    localStorage.setItem(tourStorageKey(ADMIN_PROFILE.id), "done");
    resetTourSession();
    renderTour();
    expect(dialog()).toBeNull();
    cleanup();
    render(<OwnerTour userId="another-owner" roles={["ADMIN"]} />);
    expect(dialog()).not.toBeNull();
  });

  it.each([MANAGER_PROFILE, CASHIER_PROFILE, KITCHEN_PROFILE])("never shows for $roles", (profile) => {
    renderTour(profile);
    expect(dialog()).toBeNull();
    act(() => { window.dispatchEvent(new CustomEvent(REPLAY_TOUR_EVENT)); });
    expect(dialog()).toBeNull();
    expect(seen(profile.id)).toBeNull();
  });

  it("does not crash when storage throws", () => {
    const get = Storage.prototype.getItem;
    const set = Storage.prototype.setItem;
    Storage.prototype.getItem = () => { throw new Error("blocked"); };
    Storage.prototype.setItem = () => { throw new Error("blocked"); };
    try {
      renderTour();
      fireEvent.click(screen.getByRole("button", { name: "Skip tour", hidden: true }));
      expect(dialog()).toBeNull();
    } finally {
      Storage.prototype.getItem = get;
      Storage.prototype.setItem = set;
    }
  });

  it("replays from the account menu starting at step 1", () => {
    localStorage.setItem(tourStorageKey(ADMIN_PROFILE.id), "done");
    resetTourSession();
    render(<AppShell profile={ADMIN_PROFILE} restaurantSlug="casa-verde"><p>Page</p></AppShell>);
    expect(dialog()).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: /Open settings for/ }));
    fireEvent.click(screen.getByRole("button", { name: "Replay tour" }));
    expect(screen.getByRole("heading", { name: "Welcome to QuickDish", hidden: true })).toBeTruthy();
  });

  it("offers no Replay button to a manager", () => {
    render(<AppShell profile={MANAGER_PROFILE} restaurantSlug="casa-verde"><p>Page</p></AppShell>);
    fireEvent.click(screen.getByRole("button", { name: /Open settings for/ }));
    expect(screen.queryByRole("button", { name: "Replay tour" })).toBeNull();
  });

  it("shows the welcome step centred, because it points at nothing", () => {
    renderTour();
    expect(placement()).toBe("center");
  });

  it("points the popover at the step's target and highlights it", () => {
    renderTour();
    const tables = navLink("/tables");
    stubRect(tables, { top: 300, left: 12, width: 236, height: 44 });
    goToStep(2);
    act(() => { window.dispatchEvent(new Event("resize")); });
    expect(screen.getByText("Step 3 of 6")).toBeTruthy();
    expect(tables.classList.contains("qa-tour-target")).toBe(true);
    expect(placement()).toBe("right");
    expect(dialog()!.style.left).toBe("262px"); // 12 + 236 + the arrow gap
  });

  it("drops the highlight when the step moves on", () => {
    renderTour();
    const tables = navLink("/tables");
    goToStep(2);
    expect(tables.classList.contains("qa-tour-target")).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: "Next", hidden: true }));
    expect(tables.classList.contains("qa-tour-target")).toBe(false);
  });

  it("stays centred and keeps working when the target is not in the page", () => {
    renderTour();
    goToStep(2);
    expect(placement()).toBe("center");
    fireEvent.click(screen.getByRole("button", { name: "Next", hidden: true }));
    expect(screen.getByText("Step 4 of 6")).toBeTruthy();
  });

  it("picks the target up once it appears", () => {
    vi.useFakeTimers();
    try {
      renderTour();
      goToStep(2);
      expect(placement()).toBe("center");
      const tables = navLink("/tables");
      stubRect(tables, { top: 300, left: 12, width: 236, height: 44 });
      act(() => { vi.advanceTimersByTime(300); });
      expect(tables.classList.contains("qa-tour-target")).toBe(true);
      expect(placement()).toBe("right");
    } finally {
      vi.useRealTimers();
    }
  });

  it("advances when the owner opens the highlighted area", () => {
    renderTour();
    const tables = navLink("/tables");
    goToStep(2);
    fireEvent.click(tables);
    expect(screen.getByText("Step 4 of 6")).toBeTruthy();
  });

  it("closes on Esc while the owner is on the highlighted target", () => {
    renderTour();
    const tables = navLink("/tables");
    goToStep(2);
    tables.focus();
    fireEvent.keyDown(tables, { key: "Escape" });
    expect(dialog()).toBeNull();
    expect(seen(ADMIN_PROFILE.id)).toBe("done");
  });
});
