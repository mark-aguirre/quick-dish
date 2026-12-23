"use client";

import type { components } from "@quickdish/api-client";
import { useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { useDemoControlProps } from "../shared/demo";
import { formatPhp } from "../shared/format";
import { AvailabilityToggle } from "./AvailabilityToggle";
import { staffProductImageUrl } from "./product-image-url";

type Product = components["schemas"]["Product"];

interface ProductCardProps {
  product: Product;
  categoryName: string;
  busy: boolean;
  onEdit: () => void;
  onToggle: () => void;
  onDelete: () => void;
  onRestock: (addQuantity: number) => void;
}

/**
 * What the product's stock says right now, or null when the restaurant does not count this product. Sold out wins
 * over low stock, because a dish that has run out is not a warning any more.
 */
function stockState(product: Product): { tone: "sold-out" | "low" | "ok"; label: string } | null {
  const left = product.stockQuantity;
  if (left === null || left === undefined) return null;
  if (product.soldOut) return { tone: "sold-out", label: "Sold out" };
  if (product.lowStock) return { tone: "low", label: `Low stock, ${left} left` };
  return { tone: "ok", label: `${left} left` };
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

export function ProductCard({ product, categoryName, busy, onEdit, onToggle, onDelete, onRestock }: ProductCardProps) {
  const demo = useDemoControlProps();
  const [failedImageUrls, setFailedImageUrls] = useState<ReadonlySet<string>>(() => new Set());
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [restocking, setRestocking] = useState(false);
  const [addQuantity, setAddQuantity] = useState("10");
  const stock = stockState(product);
  const titleId = `product-${product.id}-title`;
  const uploadedImageUrl = staffProductImageUrl(product.imageId);
  const imageUrl = uploadedImageUrl && !failedImageUrls.has(uploadedImageUrl) ? uploadedImageUrl : undefined;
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
            <span className="qm-card__fallback-text">No photo</span>
          </div>
        )}
        <details className="qm-card__menu">
          <summary className="qm-card__menu-trigger qd-focusable" aria-label={`Actions for ${product.name}`}>
            <MoreIcon />
          </summary>
          <div className="qm-card__menu-panel">
            {stock && (
              <button
                type="button"
                aria-label={`Restock ${product.name}`}
                disabled={busy}
                {...demo}
                onClick={(event) => {
                  event.currentTarget.closest("details")?.removeAttribute("open");
                  setAddQuantity("10");
                  setRestocking(true);
                }}
              >
                Restock
              </button>
            )}
            <button
              type="button"
              aria-label={`Delete ${product.name}`}
              disabled={busy}
              {...demo}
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
        {stock && <p className={`qm-card__stock qm-card__stock--${stock.tone}`}>{stock.label}</p>}
        {product.description && <p className="qm-card__description">{product.description}</p>}
      </div>

      <div className="qm-card__footer">
        <AvailabilityToggle name={product.name} available={product.available} busy={busy} onChange={onToggle} />
        <button className="qm-card__edit qd-focusable" type="button" disabled={busy} {...demo} onClick={onEdit}>
          <PencilIcon />
          Edit
        </button>
      </div>

      {restocking && (
        <AccessibleDialog labelledBy={`restock-${product.id}-title`} onClose={() => setRestocking(false)}>
          <h2 id={`restock-${product.id}-title`}>Restock {product.name}</h2>
          <p>
            {product.stockQuantity} left now. Adding units puts the product back on the customer menu when it has
            sold out.
          </p>
          <label>
            Units to add
            <input
              type="number"
              step="1"
              min="1"
              max="99999"
              value={addQuantity}
              data-dialog-initial-focus
              onChange={(event) => setAddQuantity(event.target.value)}
            />
          </label>
          <div className="qa-actions">
            <button
              className="qa-primary"
              type="button"
              disabled={!Number.isInteger(Number(addQuantity)) || Number(addQuantity) < 1}
              onClick={() => {
                setRestocking(false);
                onRestock(Number(addQuantity));
              }}
            >
              Add units
            </button>
            <button type="button" onClick={() => setRestocking(false)}>Cancel</button>
          </div>
        </AccessibleDialog>
      )}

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
