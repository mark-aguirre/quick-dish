import { ChefHat, ClipboardList, ConciergeBell } from "lucide-react";
import type { KitchenStage } from "./kitchen-view";

interface KitchenSummaryProps {
  counts: Record<KitchenStage, number>;
  selectedStage: KitchenStage;
  onSelectStage: (stage: KitchenStage) => void;
}

const summaries = [
  { stage: "new", label: "new", Icon: ClipboardList },
  { stage: "preparing", label: "preparing", Icon: ChefHat },
  { stage: "ready", label: "ready", Icon: ConciergeBell },
] as const;

export function KitchenSummary({ counts, selectedStage, onSelectStage }: KitchenSummaryProps) {
  return (
    <div className="qk-summary" aria-label="Visible kitchen order counts">
      {summaries.map(({ stage, label, Icon }) => (
        <button
          key={stage}
          type="button"
          className={`qk-summary__item qk-summary__item--${stage}`}
          aria-pressed={selectedStage === stage}
          onClick={() => onSelectStage(stage)}
        >
          <Icon aria-hidden="true" />
          <strong>{counts[stage]}</strong>
          <span>{label}</span>
        </button>
      ))}
    </div>
  );
}
