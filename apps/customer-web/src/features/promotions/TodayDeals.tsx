import { Button, formatPhp } from "@quickdish/ui";
import type { PublicPromotion } from "./promotion-schema";

interface TodayDealsProps {
  /** The restaurant's published deals for this table, running ones first. */
  deals: readonly PublicPromotion[];
  /** Opens the builder of a bundle deal, so the diner can fill its choices. */
  onBuildBundle(deal: PublicPromotion): void;
}

/**
 * The deals a diner may use today, read straight from the published menu. Only the restaurant's own offer
 * text, conditions and local times are shown: no usage figure, no budget and no code. A bundle is the one
 * deal a diner takes by hand, so it carries a control that opens its choices.
 */
export function TodayDeals({ deals, onBuildBundle }: TodayDealsProps) {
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
            {deal.bundle ? (
              <Button variant="secondary" className="cm-deals__build" disabled={!deal.activeNow} onClick={() => onBuildBundle(deal)}>
                {deal.activeNow ? `Choose your ${deal.name.toLocaleLowerCase("en")}` : "Available later today"}
              </Button>
            ) : null}
          </li>
        ))}
      </ul>
      <p className="cm-deals__hint">Deals apply by themselves when your order qualifies. A bundle is yours to choose. Have a code? Enter it when you pay.</p>
    </section>
  );
}

/** What a diner must know to use the deal, in the order they need it. A bundle lists what it includes. */
function terms(deal: PublicPromotion): string[] {
  const parts = deal.bundle
    ? deal.bundle.groups.map((group) => `${group.requiredQuantity} ${group.name}`)
    : [deal.appliesTo === "ENTIRE_ORDER" ? "Whole order" : "Selected items"];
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
