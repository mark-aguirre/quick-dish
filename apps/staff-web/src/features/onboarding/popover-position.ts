/**
 * Placement maths for the onboarding coach marks. Kept free of the DOM so it can be unit tested: the
 * component measures the target and the popover, this decides which side to use and where the arrow sits.
 */
export type TourPlacement = "right" | "left" | "top" | "bottom";

export interface TargetRect {
  top: number;
  left: number;
  width: number;
  height: number;
}

export interface Box {
  width: number;
  height: number;
}

export interface PopoverPosition {
  placement: TourPlacement;
  left: number;
  top: number;
  /** Arrow offset from the popover's top edge (left/right placements) or left edge (top/bottom), in px. */
  arrow: number;
}

/** Room left for the arrow between the target and the popover. */
const GAP = 14;
/** Smallest gap kept between the popover and a viewport edge. */
const EDGE = 12;
/** Keeps the arrow from sliding into a rounded corner. */
const ARROW_INSET = 20;

const OPPOSITE: Readonly<Record<TourPlacement, TourPlacement>> = { right: "left", left: "right", top: "bottom", bottom: "top" };
const ORDER: readonly TourPlacement[] = ["right", "left", "bottom", "top"];

function clamp(value: number, min: number, max: number): number {
  if (max < min) return min;
  return Math.min(Math.max(value, min), max);
}

/** Free space on each side of the target, already discounting the arrow gap and the edge margin. */
function freeSpace(target: TargetRect, viewport: Box, placement: TourPlacement): number {
  if (placement === "right") return viewport.width - (target.left + target.width) - GAP - EDGE;
  if (placement === "left") return target.left - GAP - EDGE;
  if (placement === "bottom") return viewport.height - (target.top + target.height) - GAP - EDGE;
  return target.top - GAP - EDGE;
}

function needed(popover: Box, placement: TourPlacement): number {
  return placement === "right" || placement === "left" ? popover.width : popover.height;
}

/**
 * The preferred side when it fits, then its opposite, then the remaining sides. When nothing fits
 * (a very small viewport) the roomiest side wins and the coordinates below are clamped into view.
 */
export function choosePlacement(target: TargetRect, popover: Box, viewport: Box, preferred: TourPlacement): TourPlacement {
  const candidates: TourPlacement[] = [preferred, OPPOSITE[preferred], ...ORDER.filter((side) => side !== preferred && side !== OPPOSITE[preferred])];
  const fitting = candidates.find((side) => freeSpace(target, viewport, side) >= needed(popover, side));
  if (fitting) return fitting;
  return candidates.reduce((best, side) => (freeSpace(target, viewport, side) > freeSpace(target, viewport, best) ? side : best), candidates[0]);
}

/** Where to put the popover for this target, and how far along its edge the arrow points. */
export function resolvePopoverPosition(target: TargetRect, popover: Box, viewport: Box, preferred: TourPlacement = "right"): PopoverPosition {
  const placement = choosePlacement(target, popover, viewport, preferred);
  const horizontal = placement === "right" || placement === "left";
  const mainLeft = placement === "right" ? target.left + target.width + GAP : target.left - GAP - popover.width;
  const mainTop = placement === "bottom" ? target.top + target.height + GAP : target.top - GAP - popover.height;
  const alignedTop = target.top + target.height / 2 - popover.height / 2;
  const alignedLeft = target.left + target.width / 2 - popover.width / 2;
  const left = clamp(horizontal ? mainLeft : alignedLeft, EDGE, viewport.width - popover.width - EDGE);
  const top = clamp(horizontal ? alignedTop : mainTop, EDGE, viewport.height - popover.height - EDGE);
  const centre = horizontal ? target.top + target.height / 2 - top : target.left + target.width / 2 - left;
  const span = horizontal ? popover.height : popover.width;
  return {
    placement,
    left: Math.round(left),
    top: Math.round(top),
    arrow: Math.round(clamp(centre, ARROW_INSET, span - ARROW_INSET)),
  };
}

/** A target is usable only once it is laid out; a collapsed sidebar or an unrendered page gives an empty rect. */
export function isTargetVisible(rect: TargetRect): boolean {
  return rect.width > 0 && rect.height > 0;
}
