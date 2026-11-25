/** Shows the shape of the checkout while the table and its menu version load. */
export default function CheckoutLoading() {
  return (
    <div className="cm-app cm-co" role="status" aria-busy="true" aria-label="Loading your order">
      <div className="cm-co__header">
        <div className="cm-skeleton cm-skeleton--line" />
        <div className="cm-skeleton cm-skeleton--title" />
      </div>
      <div className="cm-co__body">
        {Array.from({ length: 3 }, (_, index) => (
          <div key={index} className="cm-skeleton cm-skeleton--line cm-skeleton--wide" />
        ))}
      </div>
    </div>
  );
}