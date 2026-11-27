"use client";

import type { components } from "@quickdish/api-client";
import { useState } from "react";
import { formatPhp } from "../shared/format";
import { AvailabilityToggle } from "./AvailabilityToggle";

type Product = components["schemas"]["Product"];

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

function TrashIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <path d="M4 7h16M9 7V4h6v3m3 0-1 13H7L6 7m4 4v5m4-5v5" />
    </svg>
  );
}

export function ProductCard({ product, categoryName, busy, onEdit, onToggle, onDelete }: ProductCardProps) {
  const [failedImageUrl, setFailedImageUrl] = useState<string>();
  const titleId = `product-${product.id}-title`;
  const imageUrl = product.imageUrl ?? undefined;
  const showImage = Boolean(imageUrl) && failedImageUrl !== imageUrl;

  return (
    <article className="qm-card" aria-labelledby={titleId}>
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
            onError={() => setFailedImageUrl(imageUrl)}
          />
        ) : (
          <div className="qm-card__fallback">
            <span className="qm-card__initial" aria-hidden="true">
              {product.name.trim().charAt(0).toLocaleUpperCase() || "Q"}
            </span>
            <span>No photo</span>
          </div>
        )}
        <button
          className="qm-card__delete qd-focusable"
          type="button"
          aria-label={`Delete ${product.name}`}
          disabled={busy}
          onClick={onDelete}
        >
          <TrashIcon />
        </button>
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
    </article>
  );
}
