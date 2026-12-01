interface PromotionBadgeProps {
  /** Short offer texts the server published for this dish, such as `20% off`. */
  badges: readonly string[];
}

/** The deals a dish is part of, as chips in its row. Nothing here is a price or a code. */
export function PromotionBadge({ badges }: PromotionBadgeProps) {
  if (badges.length === 0) return null;
  return (
    <>
      {badges.map((badge, index) => (
        <span key={`${index}:${badge}`} className="cm-chip cm-chip--deal">
          <span className="qd-sr-only">Deal: </span>
          {badge}
        </span>
      ))}
    </>
  );
}
