"use client";

import { X } from "lucide-react";
import { useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { formatPhp } from "../shared/format";
import { lineUnitPriceCentavos, modifierGroupError, modifierSelectionComplete, toggleModifierOption } from "./order-entry-view";
import type { ChosenModifier, Product } from "./order-entry-view";

interface ModifierPickerDialogProps {
  product: Product;
  onAdd: (modifiers: readonly ChosenModifier[]) => void;
  onClose: () => void;
}

/**
 * The options of one product, under the same group rules the diner's sheet enforces: a required group must be
 * chosen from, and no group takes more than its maximum. The dialog refuses to add the line until every group is
 * satisfied, so the API never has to answer a cart a cashier could see was incomplete.
 */
export function ModifierPickerDialog({ product, onAdd, onClose }: Readonly<ModifierPickerDialogProps>) {
  const [selectedIds, setSelectedIds] = useState<readonly string[]>([]);

  const chosen: ChosenModifier[] = product.modifierGroups.flatMap((group) =>
    group.options
      .filter((option) => selectedIds.includes(option.id))
      .map((option) => ({ id: option.id, group: group.name, name: option.name, priceDeltaCentavos: option.priceDeltaCentavos })),
  );
  const complete = modifierSelectionComplete(product, selectedIds);
  const unitPrice = lineUnitPriceCentavos(product, chosen);

  return (
    <AccessibleDialog className="qoe-options" labelledBy="modifier-picker-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="modifier-picker-title">{product.name}</h2>
          <p className="qo-detail__eyebrow">{formatPhp(product.priceCentavos)}</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {product.modifierGroups.map((group) => {
          const error = modifierGroupError(group, selectedIds);
          const single = group.maxSelections === 1;
          return (
            <fieldset key={group.id} className="qoe-group">
              <legend>
                {group.name}
                <span className="qoe-group__rule">{group.required ? "Required" : "Optional"}{single ? " · choose one" : ` · choose up to ${group.maxSelections}`}</span>
              </legend>
              {group.options.map((option) => (
                <label key={option.id} className="qoe-tile qoe-option">
                  <input
                    type={single ? "radio" : "checkbox"}
                    name={group.id}
                    checked={selectedIds.includes(option.id)}
                    disabled={!option.available}
                    onChange={() => setSelectedIds((current) => toggleModifierOption(group, current, option.id))}
                  />
                  <span>{option.name}{option.available ? "" : " · unavailable"}</span>
                  {option.priceDeltaCentavos > 0 ? <span className="qo-money">+{formatPhp(option.priceDeltaCentavos)}</span> : null}
                </label>
              ))}
              {error ? <p className="qoe-group__error">{error}</p> : null}
            </fieldset>
          );
        })}

        <div className="qoe-options__actions">
          <button type="button" className="qst-button" onClick={onClose}>Cancel</button>
          <button type="button" className="qst-button qst-button--primary" disabled={!complete} onClick={() => onAdd(chosen)}>
            Add · {formatPhp(unitPrice)}
          </button>
        </div>
      </div>
    </AccessibleDialog>
  );
}
