"use client";

import { useDemoControlProps } from "../shared/demo";
import { formatManilaDate, formatManilaDateTime, formatPhp } from "../shared/format";
import { shiftStatusLabel, varianceTone, varianceWording } from "./shift-view";
import type { ShiftView } from "./shift-view";

interface ShiftHistoryTableProps {
  shifts: readonly ShiftView[];
  /** True for a member who may acknowledge a recorded over or short. */
  canApprove: boolean;
  busy: boolean;
  onApprove(shiftId: string): void;
  /** Opens the X-read of one shift, which for a closed shift is how last night is reviewed. */
  onRead(shiftId: string): void;
}

/**
 * The drawers this restaurant has run, newest first. A closed shift states its count, its expected amount and
 * their difference, so an unapproved variance is visible without opening anything. An open shift states none of
 * the three, because none of them exists until it is counted.
 */
export function ShiftHistoryTable({ shifts, canApprove, busy, onApprove, onRead }: Readonly<ShiftHistoryTableProps>) {
  const demo = useDemoControlProps();
  if (shifts.length === 0) return <p className="qsh-empty">No shift has been opened yet.</p>;

  return (
    <div className="qsh-table-wrap">
      <table className="qsh-table" data-testid="shift-history">
        <thead>
          <tr>
            <th scope="col">Business date</th>
            <th scope="col">Opened</th>
            <th scope="col">Closed</th>
            <th scope="col">Float</th>
            <th scope="col">Counted</th>
            <th scope="col">Expected</th>
            <th scope="col">Over or short</th>
            <th scope="col">Read</th>
          </tr>
        </thead>
        <tbody>
          {shifts.map((shift) => {
            const variance = shift.varianceCentavos;
            const needsApproval = variance !== null && shift.withinTolerance === false && !shift.varianceApproved;
            return (
              <tr key={shift.id}>
                <td>{formatManilaDate(`${shift.businessDate}T00:00:00Z`)}</td>
                <td>{formatManilaDateTime(shift.openedAt)}<small>{shift.openedBy.displayName}</small></td>
                <td>{shift.closedAt ? <>{formatManilaDateTime(shift.closedAt)}<small>{shift.closedBy?.displayName}</small></> : shiftStatusLabel(shift.status)}</td>
                <td className="qo-money">{formatPhp(shift.openingFloatCentavos)}</td>
                <td className="qo-money">{shift.countedCentavos === null ? "—" : formatPhp(shift.countedCentavos)}</td>
                <td className="qo-money">{shift.expectedCentavos === null ? "—" : formatPhp(shift.expectedCentavos)}</td>
                <td>
                  {variance === null ? "—" : (
                    <span className={`qsh-pill qsh-pill--${varianceTone(variance, shift.withinTolerance ?? false)}`}>
                      {varianceWording(variance)} {formatPhp(Math.abs(variance))}
                    </span>
                  )}
                  {needsApproval ? (
                    canApprove
                      ? <button type="button" className="qsh-button qd-focusable" disabled={busy} {...demo} onClick={() => onApprove(shift.id)}>Approve</button>
                      : <small>Waiting for a manager</small>
                  ) : null}
                </td>
                <td>
                  <button type="button" className="qsh-button qd-focusable" disabled={busy} {...demo} onClick={() => onRead(shift.id)}>X-read</button>
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
