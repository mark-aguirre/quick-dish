"use client";

import { Pencil, Plus, Printer, Save, X } from "lucide-react";
import { useDemoControlProps } from "../shared/demo";
import { ChairList } from "./ChairList";
import { ChairMap } from "./ChairMap";
import { TableIllustration } from "./TableIllustration";
import { TableStatusBadge } from "./TableStatusBadge";
import { chairSummary, type Chair, type TableView } from "./table-view";

interface TableDetailPanelProps {
  table: TableView;
  selectedChairId?: string;
  layoutDirty: boolean;
  onSelectChair(chair: Chair): void;
  onAddChair(): void;
  onEditTable(): void;
  onEditChair(chair: Chair): void;
  onPrint(): void;
  onMove(index: number, direction: -1 | 1): void;
  onSaveLayout(): void;
  onCancelLayout(): void;
}

export function TableDetailPanel({ table, selectedChairId, layoutDirty, onSelectChair, onAddChair, onEditTable, onEditChair, onPrint, onMove, onSaveLayout, onCancelLayout }: TableDetailPanelProps) {
  const demo = useDemoControlProps();
  return (
    <section className="qt-table-detail" aria-labelledby="qt-table-detail-title">
      <header className="qt-table-detail__header"><div><h2 id="qt-table-detail-title">{table.label}</h2><p>Manage chairs and ordering QR codes.</p></div><div className="qt-table-detail__status"><span>{chairSummary(table)}</span><TableStatusBadge status={table.status} describedTable={table.label} /></div></header>
      <div className="qt-table-detail__actions"><button className="qt-button qt-button--primary" type="button" {...demo} onClick={onAddChair}><Plus aria-hidden="true" /> Add chair</button><button className="qt-button qt-button--outline" type="button" {...demo} onClick={onPrint}><Printer aria-hidden="true" /> Print all QR codes</button><button className="qt-button qt-button--mint" type="button" {...demo} onClick={onEditTable}><Pencil aria-hidden="true" /> Edit table</button></div>
      <div className="qt-table-detail__visual"><div className="qt-table-detail__illustration" aria-hidden="true"><TableIllustration seats={table.chairCount} status={table.status} /></div><ChairMap tableLabel={table.label} chairs={table.chairs} selectedId={selectedChairId} onSelect={onSelectChair} /></div>
      <div className="qt-table-detail__list-heading"><div><h3>Chairs</h3><p>Select a chair from the map or list.</p></div>{layoutDirty && <div className="qt-layout-actions"><button className="qt-button qt-button--mint" type="button" onClick={onCancelLayout}><X aria-hidden="true" /> Cancel changes</button><button className="qt-button qt-button--primary" type="button" {...demo} onClick={onSaveLayout}><Save aria-hidden="true" /> Save layout</button></div>}</div>
      <ChairList tableLabel={table.label} chairs={table.chairs} selectedId={selectedChairId} onSelect={onSelectChair} onEdit={onEditChair} onMove={onMove} />
    </section>
  );
}
