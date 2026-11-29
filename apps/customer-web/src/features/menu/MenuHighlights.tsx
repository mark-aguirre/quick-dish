import { DishRow } from "./DishRow";
import type { MenuHighlights as Highlights, PublicProduct } from "./menu-model";

interface MenuHighlightsProps {
  highlights: Highlights;
  scene: string;
  onOpen(product: PublicProduct): void;
}

export function MenuHighlights({ highlights, scene, onOpen }: MenuHighlightsProps) {
  return (
    <div className="cm-highlights" aria-label="Menu highlights">
      <HighlightSection title="Most ordered" products={highlights.mostOrdered} scene={scene} onOpen={onOpen} />
      <HighlightSection title="Chef recommends" products={highlights.chefRecommended} scene={scene} onOpen={onOpen} />
    </div>
  );
}

function HighlightSection({ title, products, scene, onOpen }: {
  title: string;
  products: readonly PublicProduct[];
  scene: string;
  onOpen(product: PublicProduct): void;
}) {
  if (products.length === 0) return null;
  const id = `cm-highlight-${title.toLocaleLowerCase("en").replaceAll(" ", "-")}`;
  return (
    <section className="cm-highlights__section" aria-labelledby={id}>
      <div className="cm-highlights__heading">
        <h2 id={id}>{title}</h2>
        <span>{products.length === 1 ? "1 dish" : `${products.length} dishes`}</span>
      </div>
      <ul className="cm-highlights__list">
        {products.map((product) => <DishRow key={product.id} product={product} scene={scene} onOpen={onOpen} />)}
      </ul>
    </section>
  );
}
