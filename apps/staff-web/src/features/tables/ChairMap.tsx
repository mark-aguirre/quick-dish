"use client";

import type { CSSProperties } from "react";
import { Armchair } from "lucide-react";
import type { Chair } from "./table-view";

interface ChairMapProps {
  tableLabel: string;
  chairs: readonly Chair[];
  selectedId?: string;
  onSelect(chair: Chair): void;
}

export function ChairMap({ tableLabel, chairs, selectedId, onSelect }: ChairMapProps) {
  if (chairs.length > 8) {
    return (
      <div className="qt-chair-map qt-chair-map--large" role="group" aria-label={`Chair map for ${tableLabel}`}>
        <div className="qt-chair-map__table"><span>{chairs.length} chairs</span></div>
        <p>Use the chair list below to keep every label readable.</p>
      </div>
    );
  }
  return (
    <div className="qt-chair-map" role="group" aria-label={`Chair map for ${tableLabel}`}>
      <div className="qt-chair-map__table" aria-hidden="true"><span>{tableLabel}</span></div>
      {chairs.map((chair, index) => (
        <button
          key={chair.id}
          className="qt-chair-map__chair qd-focusable"
          style={{ "--chair-index": index, "--chair-count": chairs.length } as CSSProperties}
          type="button"
          data-selected={chair.id === selectedId ? "true" : undefined}
          data-enabled={chair.orderingEnabled ? "true" : "false"}
          aria-pressed={chair.id === selectedId}
          aria-label={chair.label}
          onClick={() => onSelect(chair)}
        >
          <Armchair aria-hidden="true" />
          <span>{chair.label}</span>
          <small>{chair.orderingEnabled ? "Enabled" : "Disabled"}</small>
        </button>
      ))}
    </div>
  );
}
