"use client";

import type { components } from "@quickdish/api-client";
import { useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { formatPhp } from "../shared/format";
import { AvailabilityToggle } from "./AvailabilityToggle";

type Product = components["schemas"]["Product"];

const suggestedImages = [
  { terms: ["chicken adobo"], file: "chicken-adobo.webp" },
  { terms: ["pancit canton"], file: "pancit-canton.webp" },
  { terms: ["lumpiang shanghai"], file: "lumpiang-shanghai.webp" },
  { terms: ["calamansi"], file: "calamansi-juice.webp" },
  { terms: ["beef tapa", "tapsilog"], file: "beef-tapa.webp" },
  { terms: ["garlic rice"], file: "garlic-rice.webp" },
  { terms: ["iced tea"], file: "iced-tea.webp" },
  { terms: ["pork sisig", "sisig na baboy"], file: "pork-sisig.webp" },
] as const;

function suggestedImageFor(name: string): string | undefined {
  const normalizedName = name.trim().toLocaleLowerCase();
  const match = suggestedImages.find(({ terms }) => terms.some((term) => normalizedName.includes(term)));
  return match ? `/assets/quickdish/menu/${match.file}` : undefined;
}

interface ProductCardProps {
  product: Product;
  categoryName: string;
  busy: boolean;
  onEdit: () => void;
  onToggle: () => void;
  onDelete: () => void;
}

function PencilIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <path d="m4 20 4.2-1 10.7-10.7a2.1 2.1 0 0 0 0-3l-.2-.2a2.1 2.1 0 0 0-3 0L5 15.8 4 20Z" />
      <path d="m14.5 6.5 3 3" />
    </svg>
  );
}

function MoreIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <circle cx="6" cy="12" r="1.5" />
      <circle cx="12" cy="12" r="1.5" />
      <circle cx="18" cy="12" r="1.5" />
    </svg>
  );
}

export function ProductCard({ product, categoryName, busy, onEdit, onToggle, onDelete }: ProductCardProps) {
  const [failedImageUrls, setFailedImageUrls] = useState<ReadonlySet<string>>(() => new Set());
  const [confirmDelete, setConfirmDelete] = useState(false);
  const titleId = `product-${product.id}-title`;
  const suggestedImageUrl = suggestedImageFor(product.name);
  const imageUrl = [product.imageUrl ?? undefined, suggestedImageUrl].find((candidate) => candidate && !failedImageUrls.has(candidate));
  const showImage = Boolean(imageUrl);

  return (
    <article className="qm-card" aria-labelledby={titleId} aria-busy={busy || undefined}>
      <div className="qm-card__media">
        {showImage ? (
          // Product image hosts are tenant data, so Next Image cannot know their domains at build time.
          // eslint-disable-next-line @next/next/no-img-element
          <img
            className="qm-card__image"
            src={imageUrl}
            alt={`${product.name} product photo`}
            loading="lazy"
            decoding="async"
            onError={() => {
              if (!imageUrl) return;
              setFailedImageUrls((current) => new Set(current).add(imageUrl));
            }}
          />
        ) : (
          <div className="qm-card__fallback">
            <span className="qm-card__initial" aria-hidden="true">
              {product.name.trim().charAt(0).toLocaleUpperCase() || "Q"}
            </span>
            <span>No photo</span>
          </div>
        )}
        <details className="qm-card__menu">
          <summary className="qm-card__menu-trigger qd-focusable" aria-label={`Actions for ${product.name}`}>
            <MoreIcon />
          </summary>
          <div className="qm-card__menu-panel">
            <button
              type="button"
              aria-label={`Delete ${product.name}`}
              disabled={busy}
              onClick={(event) => {
                event.currentTarget.closest("details")?.removeAttribute("open");
                setConfirmDelete(true);
              }}
            >
              Delete product
            </button>
          </div>
        </details>
      </div>

      <div className="qm-card__body">
        <div className="qm-card__heading">
          <div className="qm-card__copy">
            <h3 id={titleId}>{product.name}</h3>
            <p className="qm-card__category">{categoryName}</p>
          </div>
          <p className="qm-card__price">{formatPhp(product.priceCentavos)}</p>
        </div>
        {product.description && <p className="qm-card__description">{product.description}</p>}
      </div>

      <div className="qm-card__footer">
        <AvailabilityToggle name={product.name} available={product.available} busy={busy} onChange={onToggle} />
        <button className="qm-card__edit qd-focusable" type="button" disabled={busy} onClick={onEdit}>
          <PencilIcon />
          Edit
        </button>
      </div>

      {confirmDelete && (
        <AccessibleDialog labelledBy={`delete-${product.id}-title`} onClose={() => setConfirmDelete(false)}>
          <h2 id={`delete-${product.id}-title`}>Delete {product.name}?</h2>
          <p>This removes the product from the customer menu. This action cannot be undone.</p>
          <div className="qa-actions">
            <button
              className="qa-danger"
              type="button"
              onClick={() => {
                setConfirmDelete(false);
                onDelete();
              }}
            >
              Delete product
            </button>
            <button type="button" data-dialog-initial-focus onClick={() => setConfirmDelete(false)}>Keep product</button>
          </div>
        </AccessibleDialog>
      )}
    </article>
  );
}
