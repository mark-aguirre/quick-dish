"use client";

import { useId, useState } from "react";
import { Button, Money, formatPhp } from "@quickdish/ui";
import { QuantityStepper } from "../../components/QuantityStepper";
import { Sheet } from "../../components/Sheet";
import { useCart } from "../cart/CartProvider";
import { MAX_NOTE_LENGTH } from "../cart/cart-reducer";
import { buildCartItem, groupLimits, selectedModifiers, toggleOption, unitPrice, unmetGroups } from "./menu-model";
import type { PublicModifierGroup, PublicProduct, Selection } from "./menu-model";

interface ModifierSheetProps {
  product: PublicProduct;
  scene: string;
  /** True while the restaurant has paused new orders: the options stay readable, but nothing is added. */
  paused?: boolean;
  onClose(): void;
}

function groupHint({ min, max }: { min: number; max: number }): string {
  if (min > 0) return min === max ? `Required · Choose ${max}` : `Required · Choose ${min} to ${max}`;
  return `Optional · Choose up to ${max}`;
}

/** Options, quantity and a note for one dish. Add stays off until every group's limits are met. */
export function ModifierSheet({ product, scene, paused = false, onClose }: ModifierSheetProps) {
  const cart = useCart();
  const noteId = useId();
  const [selection, setSelection] = useState<Selection>({});
  const [quantity, setQuantity] = useState(1);
  const [note, setNote] = useState("");
  const unmet = unmetGroups(product, selection);
  const lineTotal = unitPrice(product, selectedModifiers(product, selection)) * quantity;

  function add() {
    cart.add(buildCartItem(product, selection, quantity, note, scene));
    onClose();
  }

  return (
    <Sheet
      title={product.name}
      onClose={onClose}
      footer={
        <>
          {paused ? (
            <p className="cm-sheet__needed" role="status">
              Ordering is paused, so this dish can&rsquo;t be added.
            </p>
          ) : unmet.length > 0 ? (
            <p className="cm-sheet__needed" role="status">
              Still needed: {unmet.join(", ")}
            </p>
          ) : null}
          <div className="cm-sheet__actions">
            <QuantityStepper name={product.name} quantity={quantity} onDecrement={() => setQuantity((value) => value - 1)} onIncrement={() => setQuantity((value) => value + 1)} />
            <Button className="cm-sheet__add" disabled={paused || unmet.length > 0} onClick={add}>
              {paused ? "Ordering paused" : <>Add to order · {formatPhp(lineTotal)}</>}
            </Button>
          </div>
        </>
      }
    >
      {product.description ? <p className="cm-sheet__description">{product.description}</p> : null}
      <p className="cm-sheet__base">
        <span>Base price</span> <Money centavos={product.priceCentavos} />
      </p>
      {product.modifierGroups
        .filter((group) => group.options.length > 0)
        .map((group) => (
          <ModifierGroup key={group.id} group={group} selection={selection} onToggle={(optionId) => setSelection((current) => toggleOption(group, current, optionId))} />
        ))}
      <div className="cm-note">
        <label htmlFor={noteId} className="cm-note__label">
          Note for the kitchen (optional)
        </label>
        <textarea
          id={noteId}
          className="cm-note__input qd-focusable"
          rows={2}
          maxLength={MAX_NOTE_LENGTH}
          value={note}
          onChange={(event) => setNote(event.target.value)}
          aria-describedby={`${noteId}-count`}
        />
        <p id={`${noteId}-count`} className="cm-note__count">
          {note.length}/{MAX_NOTE_LENGTH}
        </p>
      </div>
    </Sheet>
  );
}

interface ModifierGroupProps {
  group: PublicModifierGroup;
  selection: Selection;
  onToggle(optionId: string): void;
}

function ModifierGroup({ group, selection, onToggle }: ModifierGroupProps) {
  const hintId = useId();
  const limits = groupLimits(group);
  const chosen = selection[group.id] ?? [];
  const single = limits.min === 1 && limits.max === 1;
  const full = limits.max > 1 && chosen.length >= limits.max;
  return (
    <fieldset className="cm-group" aria-describedby={hintId}>
      <legend className="cm-group__name">{group.name}</legend>
      <p id={hintId} className="cm-group__hint">
        {groupHint(limits)}
      </p>
      {group.options.map((option) => {
        const checked = chosen.includes(option.id);
        return (
          <label key={option.id} className="cm-option">
            <input
              className="cm-option__input qd-focusable"
              type={single ? "radio" : "checkbox"}
              name={group.id}
              checked={checked}
              disabled={full && !checked}
              onChange={() => onToggle(option.id)}
            />
            <span className="cm-option__name">{option.name}</span>
            {option.priceDeltaCentavos > 0 ? <span className="cm-option__price">+{formatPhp(option.priceDeltaCentavos)}</span> : null}
          </label>
        );
      })}
    </fieldset>
  );
}
