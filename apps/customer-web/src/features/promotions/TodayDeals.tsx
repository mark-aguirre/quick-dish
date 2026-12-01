import { formatPhp } from "@quickdish/ui";
import type { PublicPromotion } from "./promotion-schema";

interface TodayDealsProps {
  /** The restaurant's published deals for this table, running ones first. */
  deals: readonly PublicPromotion[];
}

/**
 * The deals a diner may use today, read straight from the published menu. Only the restaurant's own offer
 * text, conditions and local times are shown: no identifier, no usage figure, no budget and no code.
 */
export function TodayDeals({ deals }: TodayDealsProps) {
  if (deals.length === 0) return null;
  return (
    <section className="cm-deals" aria-labelledby="cm-deals-title">
      <h3 className="cm-deals__title" id="cm-deals-title">
        Today’s deals
      </h3>
      <ul className="cm-deals__list">
        {deals.map((deal, index) => (
          <li className="cm-deals__item" key={`${index}:${deal.name}`}>
            <p className="cm-deals__name">
              <span className="cm-chip cm-chip--deal">{deal.offer}</span> {deal.name}
            </p>
            <p className="cm-deals__terms">{terms(deal).join(" · ")}</p>
          </li>
        ))}
      </ul>
      <p className="cm-deals__hint">Deals apply by themselves when your order qualifies. Have a code? Enter it when you pay.</p>
    </section>
  );
}

/** What a diner must know to use the deal, in the order they need it. */
function terms(deal: PublicPromotion): string[] {
  const parts = [deal.appliesTo === "ENTIRE_ORDER" ? "Whole order" : "Selected items"];
  if (deal.minimumSpendCentavos > 0) parts.push(`Spend ${formatPhp(deal.minimumSpendCentavos)} or more`);
  if (deal.maximumDiscountCentavos !== null) parts.push(`Up to ${formatPhp(deal.maximumDiscountCentavos)} off`);
  const windows = deal.windowsToday.map((window) => `${clockTime(window.startsAt)} to ${clockTime(window.endsAt)}`).join(", ");
  if (windows === "") parts.push(deal.activeNow ? "All day today" : "Not running right now");
  else parts.push(deal.activeNow ? `Today, ${windows}` : `Later today, ${windows}`);
  return parts;
}

/** A local Asia/Manila time of day as the diner reads it on a clock. */
function clockTime(value: string): string {
  const [hours, minutes] = value.split(":");
  const hour = Number(hours);
  const minute = Number(minutes);
  if (!Number.isInteger(hour) || !Number.isInteger(minute) || hour < 0 || hour > 23 || minute < 0 || minute > 59) return value;
  return `${hour % 12 === 0 ? 12 : hour % 12}:${String(minute).padStart(2, "0")} ${hour < 12 ? "AM" : "PM"}`;
}
