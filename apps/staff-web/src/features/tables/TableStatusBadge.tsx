import { TABLE_STATUSES, type TableStatusId } from "./table-view";

interface TableStatusBadgeProps {
  status: TableStatusId;
  /** Hidden sentence that spells the state out for a screen reader, e.g. "Table 02 is occupied". */
  describedTable?: string;
}

/**
 * The state of a table. The colour is a second signal only: the state is always written out, so the badge
 * still reads correctly in greyscale or for anyone who cannot tell the hues apart.
 */
export function TableStatusBadge({ status, describedTable }: TableStatusBadgeProps) {
  const design = TABLE_STATUSES[status];
  return (
    <span className="qt-status" data-status={status}>
      <span className="qt-status__dot" aria-hidden="true" />
      <span>{design.label}</span>
      {describedTable && <span className="qa-sr-only">. {describedTable} {design.note}</span>}
    </span>
  );
}
