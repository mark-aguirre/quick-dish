import { CloseIcon, SearchIcon, TableIcon } from "../../components/icons";

interface MenuHeaderProps {
  restaurantName: string;
  tableLabel: string;
  chairLabel: string;
  query: string;
  onQueryChange(query: string): void;
}

/** Bottle-green header: brand, table chip, restaurant name and the menu search. */
export function MenuHeader({ restaurantName, tableLabel, chairLabel, query, onQueryChange }: MenuHeaderProps) {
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
      <h1 className="cm-header__title" title={restaurantName}>
        {restaurantName}
      </h1>
      <p className="cm-header__context">Dine-in menu</p>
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
