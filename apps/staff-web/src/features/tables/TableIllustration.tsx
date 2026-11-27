import type { TableStatusId } from "./table-view";

interface TableIllustrationProps {
  /** Seat count, or `null` when it is unknown; it decides how many chairs are drawn. */
  seats: number | null;
  status: TableStatusId;
}

/** Chair places around the table, in the order they are filled: head, foot, then the two sides. */
const FOUR_SEATER = [
  { x: 50, y: 3, width: 32, height: 16 },
  { x: 50, y: 87, width: 32, height: 16 },
  { x: 3, y: 38, width: 16, height: 30 },
  { x: 113, y: 38, width: 16, height: 30 },
];
const TWO_SEATER = [
  { x: 14, y: 38, width: 17, height: 30 },
  { x: 101, y: 38, width: 17, height: 30 },
];

function chairs(seats: number | null) {
  if (seats === null || seats < 1) return [];
  if (seats <= 2) return TWO_SEATER.slice(0, seats);
  return FOUR_SEATER.slice(0, Math.min(seats, 4));
}

/** A small round table seats two; anything larger gets the wider top, so the two read apart at a glance. */
function tabletopRadius(seats: number | null) {
  if (seats === null) return 34;
  return seats <= 2 ? 25 : 31;
}

/**
 * A friendly top-down table. It supports the card rather than carrying information: the seat count and the
 * status are always written out as text next to it, so the drawing is decorative for assistive technology.
 */
export function TableIllustration({ seats, status }: TableIllustrationProps) {
  const radius = tabletopRadius(seats);
  const centrepiece = radius / 19;
  return (
    <svg
      className="qt-illustration"
      data-status={status}
      viewBox="0 0 132 106"
      aria-hidden="true"
      focusable="false"
    >
      {chairs(seats).map((chair) => (
        <g key={`${chair.x}-${chair.y}`}>
          <rect className="qt-illustration__chair" rx="8" {...chair} />
          <rect
            className="qt-illustration__chair-light"
            x={chair.x + 5}
            y={chair.y + 5}
            width={chair.width - 10}
            height={chair.height - 10}
            rx="5"
          />
        </g>
      ))}

      {seats === null ? (
        <>
          {/* No seat count yet: a plain tabletop, with no chairs that would imply one. */}
          <rect className="qt-illustration__shadow" x="22" y="24" width="88" height="68" rx="16" />
          <rect className="qt-illustration__top" x="22" y="20" width="88" height="68" rx="16" />
          <rect className="qt-illustration__rim" x="29" y="27" width="74" height="54" rx="11" />
        </>
      ) : (
        <>
          <circle className="qt-illustration__shadow" cx="66" cy="57" r={radius} />
          <circle className="qt-illustration__top" cx="66" cy="53" r={radius} />
          <circle className="qt-illustration__rim" cx="66" cy="53" r={radius - 6} />
        </>
      )}

      <g transform={`translate(66 ${seats === null ? 54 : 53}) scale(${centrepiece})`}>
        <path className="qt-illustration__pot" d="M-7 2h14l-1.8 8.4a2.4 2.4 0 0 1-2.4 1.9h-5.6a2.4 2.4 0 0 1-2.4-1.9Z" />
        <path className="qt-illustration__leaf" d="M0 2C-6.6.6-9.4-3-9-8.6c5 .5 8 3.6 9 10.6Z" />
        <path className="qt-illustration__leaf" d="M0 2c.9-7.3 4-10.6 9.3-11.2-.2 6.4-3.4 10-9.3 11.2Z" />
        <path className="qt-illustration__stem" d="M0 2v-6.5" />
      </g>

    </svg>
  );
}
