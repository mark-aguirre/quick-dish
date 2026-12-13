import { CloseIcon, SearchIcon, TableIcon } from "../../components/icons";

interface MenuHeaderProps {
  restaurantName: string;
  tableLabel: string;
  chairLabel: string;
  /** The restaurant's logo on this scene's image route, or null when it set none. */
  logoUrl?: string | null;
  /** Today's published hours in one short line, or null when the restaurant publishes none. */
  hoursLabel?: string | null;
  query: string;
  onQueryChange(query: string): void;
}

/** Bottle-green header: brand, table chip, restaurant name with its logo and hours, and the menu search. */
export function MenuHeader({ restaurantName, tableLabel, chairLabel, logoUrl = null, hoursLabel = null, query, onQueryChange }: MenuHeaderProps) {
  const orderingContext = `${tableLabel} · ${chairLabel}`;
  return (
    <header className="cm-header">
      <div className="cm-header__top qd-on-dark">
        <p className="cm-brand">
          <span className="cm-brand__mark" aria-hidden="true">
            Q
          </span>
          <span className="cm-brand__name">QuickDish</span>
        </p>
        <p className="cm-table" title={orderingContext}>
          <TableIcon width={16} height={16} />
          <span className="cm-table__label">{orderingContext}</span>
        </p>
      </div>
      <div className="cm-header__identity">
        {logoUrl ? (
          // The name is right beside it, so the mark adds nothing for a screen reader.
          // eslint-disable-next-line @next/next/no-img-element
          <img className="cm-header__logo" src={logoUrl} alt="" width={32} height={32} />
        ) : null}
        <h1 className="cm-header__title" title={restaurantName}>
          {restaurantName}
        </h1>
      </div>
      <p className="cm-header__context">{hoursLabel === null ? "Dine-in menu" : `Dine-in menu · ${hoursLabel}`}</p>
      <div className="cm-search">
        <SearchIcon className="cm-search__icon" width={20} height={20} />
        <input
          className="cm-search__input qd-focusable"
          type="search"
          aria-label="Search the menu"
          placeholder="Search dishes and drinks"
          autoComplete="off"
          enterKeyHint="search"
          value={query}
          onChange={(event) => onQueryChange(event.target.value)}
        />
        {query === "" ? null : (
          <button type="button" className="cm-search__clear qd-focusable" aria-label="Clear search" onClick={() => onQueryChange("")}>
            <CloseIcon width={18} height={18} />
          </button>
        )}
      </div>
    </header>
  );
}
