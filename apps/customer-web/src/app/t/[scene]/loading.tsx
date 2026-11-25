/** Shows the shape of the menu while it loads, so the screen does not jump when the dishes arrive. */
export default function Loading() {
  return (
    <div className="cm-app" role="status" aria-busy="true" aria-label="Loading the menu">
      <div className="cm-header cm-skeleton-header">
        <div className="cm-skeleton cm-skeleton--line" />
        <div className="cm-skeleton cm-skeleton--title" />
        <div className="cm-skeleton cm-skeleton--search" />
      </div>
      <div className="cm-content">
        <div className="cm-rail">
          {Array.from({ length: 5 }, (_, index) => (
            <div key={index} className="cm-skeleton cm-skeleton--rail" />
          ))}
        </div>
        <div className="cm-menu">
          {Array.from({ length: 4 }, (_, index) => (
            <div key={index} className="cm-skeleton cm-skeleton--dish" />
          ))}
        </div>
      </div>
    </div>
  );
}
