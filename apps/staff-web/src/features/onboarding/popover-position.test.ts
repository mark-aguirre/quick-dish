import { describe, expect, it } from "vitest";
import { choosePlacement, isTargetVisible, resolvePopoverPosition } from "./popover-position";

const VIEWPORT = { width: 1280, height: 800 };
const POPOVER = { width: 340, height: 200 };
/** A nav row in the rail: 236px wide, part-way down the page. */
const NAV_ROW = { top: 300, left: 12, width: 236, height: 44 };

describe("popover-position", () => {
  it("places the popover beside the target on the preferred side, with the arrow on the target's centre", () => {
    const position = resolvePopoverPosition(NAV_ROW, POPOVER, VIEWPORT, "right");
    expect(position.placement).toBe("right");
    expect(position.left).toBe(262); // 12 + 236 + the 14px arrow gap
    expect(position.top).toBe(222); // centred on the row: 300 + 22 - 100
    expect(position.arrow).toBe(100); // the row's middle, measured from the popover's top edge
  });

  it("flips to the opposite side when the preferred one has no room", () => {
    const nearRightEdge = { top: 300, left: 1100, width: 150, height: 44 };
    const position = resolvePopoverPosition(nearRightEdge, POPOVER, VIEWPORT, "right");
    expect(position.placement).toBe("left");
    expect(position.left).toBe(746); // 1100 - 14 - 340
  });

  it("drops below the target when neither side fits", () => {
    const wide = { top: 80, left: 0, width: 1280, height: 60 };
    const position = resolvePopoverPosition(wide, POPOVER, VIEWPORT, "right");
    expect(position.placement).toBe("bottom");
    expect(position.top).toBe(154); // 80 + 60 + 14
    expect(position.arrow).toBe(170); // the target's middle, measured from the popover's left edge
  });

  it("keeps the popover inside the viewport and the arrow inside its edge", () => {
    const topCorner = { top: 0, left: 0, width: 40, height: 40 };
    const position = resolvePopoverPosition(topCorner, POPOVER, VIEWPORT, "right");
    expect(position.top).toBe(12); // clamped to the edge margin instead of centring above the viewport
    expect(position.arrow).toBe(20); // held off the rounded corner
  });

  it("never overflows a phone-sized viewport", () => {
    const phone = { width: 390, height: 844 };
    const popover = { width: 366, height: 240 };
    const position = resolvePopoverPosition({ top: 56, left: 240, width: 120, height: 44 }, popover, phone, "right");
    expect(position.left).toBeGreaterThanOrEqual(0);
    expect(position.left + popover.width).toBeLessThanOrEqual(phone.width);
    expect(position.top + popover.height).toBeLessThanOrEqual(phone.height);
  });

  it("falls back to the roomiest side when nothing fits", () => {
    const cramped = { width: 320, height: 200 };
    expect(choosePlacement({ top: 90, left: 20, width: 40, height: 20 }, cramped, cramped, "right")).toBe("right");
  });

  it("treats an unrendered or hidden target as unusable", () => {
    expect(isTargetVisible({ top: 0, left: 0, width: 0, height: 0 })).toBe(false);
    expect(isTargetVisible(NAV_ROW)).toBe(true);
  });
});
