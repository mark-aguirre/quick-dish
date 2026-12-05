"use client";

import { useState } from "react";
import { Button, Money, formatPhp } from "@quickdish/ui";
import { Sheet } from "../../components/Sheet";
import { safeProductImageUrl } from "../../lib/product-image";
import { useCart } from "../cart/CartProvider";
import type { CartBundle, CartBundleGroup, CartItem, SelectedModifier } from "../cart/cart-reducer";
import { newClientRequestId } from "../checkout/checkout-request";
import { groupLimits, isOrderable, selectedModifiers, toggleOption, unitPrice, unmetGroups } from "../menu/menu-model";
import type { PublicMenu, PublicModifierGroup, PublicProduct, Selection } from "../menu/menu-model";
import type { PublicPromotion } from "./promotion-schema";

type PublicBundle = NonNullable<PublicPromotion["bundle"]>;
type PublicBundleGroup = PublicBundle["groups"][number];

interface BundleBuilderProps {
  deal: PublicPromotion;
  menu: PublicMenu;
  scene: string;
  onClose(): void;
}

/** One group's chosen product and its options, before the bundle is added to the order. */
interface GroupChoice {
  productId: string;
  selection: Selection;
}

/**
 * The diner fills one bundle: one choice per group, then the options of each chosen dish. The bundle price is
 * the restaurant's published price and covers the base prices of the chosen dishes; options chosen inside the
 * bundle are charged on top, which is said plainly. Every amount is confirmed by the server before paying.
 */
export function BundleBuilder({ deal, menu, scene, onClose }: BundleBuilderProps) {
  if (!deal.bundle) return null;
  return <BundleSheet deal={deal} bundle={deal.bundle} menu={menu} scene={scene} onClose={onClose} />;
}

/** The sheet itself, which exists only for a deal that really is a bundle. */
function BundleSheet({ deal, bundle, menu, scene, onClose }: BundleBuilderProps & { bundle: PublicBundle }) {
  const cart = useCart();
  const products = menuProducts(menu);
  const [choices, setChoices] = useState<Record<number, GroupChoice[]>>({});

  const groups = [...bundle.groups].sort((left, right) => left.position - right.position);
  const filled = groups.filter((group) => isGroupFilled(group, choices[group.position] ?? [], products));
  const complete = filled.length === groups.length;
  const extras = groups.reduce((sum, group) => sum + groupExtras(group, choices[group.position] ?? [], products), 0);
  const normalTotal = groups.reduce((sum, group) => sum + groupNormalTotal(group, choices[group.position] ?? [], products), 0);

  function choose(group: PublicBundleGroup, index: number, productId: string) {
    setChoices((current) => {
      const existing = [...(current[group.position] ?? [])];
      existing[index] = { productId, selection: {} };
      return { ...current, [group.position]: existing };
    });
  }

  function chooseOption(group: PublicBundleGroup, index: number, modifierGroup: PublicModifierGroup, optionId: string) {
    setChoices((current) => {
      const existing = [...(current[group.position] ?? [])];
      const choice = existing[index];
      if (!choice) return current;
      existing[index] = { ...choice, selection: toggleOption(modifierGroup, choice.selection, optionId) };
      return { ...current, [group.position]: existing };
    });
  }

  function add() {
    const cartGroups: CartBundleGroup[] = groups.map((group) => ({
      groupPosition: group.position,
      items: (choices[group.position] ?? []).map((choice) => buildBundleItem(choice, products, scene)).filter((item): item is CartItem => item !== null),
    }));
    const filledBundle: CartBundle = {
      // A local id only: the server generates the bundle instance the order actually stores.
      instanceId: newClientRequestId(),
      promotionId: bundle.promotionId,
      revision: bundle.revision,
      name: deal.name,
      priceCentavos: bundle.bundlePriceCentavos,
      groups: cartGroups,
    };
    cart.addBundle(filledBundle);
    onClose();
  }

  return (
    <Sheet
      title={deal.name}
      onClose={onClose}
      footer={
        <>
          <p className="cm-bundle__progress" role="status">
            {complete ? "Ready to add" : `${filled.length} of ${groups.length} choices made`}
          </p>
          <Button className="cm-sheet__add" disabled={!complete} onClick={add}>
            Add bundle · {formatPhp(bundle.bundlePriceCentavos + extras)}
          </Button>
        </>
      }
    >
      <p className="cm-bundle__price">
        <span>Bundle price</span> <Money centavos={bundle.bundlePriceCentavos} />
      </p>
      {complete && normalTotal > bundle.bundlePriceCentavos ? (
        <p className="cm-bundle__saving">Normally {formatPhp(normalTotal)}. You save {formatPhp(normalTotal - bundle.bundlePriceCentavos)}.</p>
      ) : null}
      {groups.map((group) => (
        <BundleGroupSection
          key={group.position}
          group={group}
          products={products}
          choices={choices[group.position] ?? []}
          onChoose={(index, productId) => choose(group, index, productId)}
          onToggleOption={(index, modifierGroup, optionId) => chooseOption(group, index, modifierGroup, optionId)}
        />
      ))}
      <p className="cm-bundle__note">Options you add to a bundle dish are charged on top of the bundle price. The restaurant confirms the price when you pay.</p>
    </Sheet>
  );
}

interface BundleGroupSectionProps {
  group: PublicBundleGroup;
  products: Map<string, PublicProduct>;
  choices: readonly GroupChoice[];
  onChoose(index: number, productId: string): void;
  onToggleOption(index: number, modifierGroup: PublicModifierGroup, optionId: string): void;
}

/** One group of the bundle: a dish picker per unit it includes, and the options of each chosen dish. */
function BundleGroupSection({ group, products, choices, onChoose, onToggleOption }: BundleGroupSectionProps) {
  const choosable = group.productIds.map((id) => products.get(id)).filter((product): product is PublicProduct => product !== undefined && isOrderable(product));
  const units = Array.from({ length: group.requiredQuantity }, (unused, index) => index);
  return (
    <section className="cm-bundle__group" aria-labelledby={`cm-bundle-group-${group.position}`}>
      <h3 className="cm-bundle__group-name" id={`cm-bundle-group-${group.position}`}>
        {group.name}
      </h3>
      {choosable.length === 0 ? (
        <p className="cm-empty" role="status">
          Nothing in this choice is available right now.
        </p>
      ) : (
        units.map((unit) => {
          const choice = choices[unit];
          const chosen = choice ? products.get(choice.productId) : undefined;
          return (
            <div className="cm-bundle__unit" key={unit}>
              <label className="cm-bundle__select">
                {group.requiredQuantity === 1 ? `Choose your ${group.name.toLocaleLowerCase("en")}` : `${group.name} ${unit + 1}`}
                <select
                  className="cm-bundle__input qd-focusable"
                  value={choice?.productId ?? ""}
                  onChange={(event) => onChoose(unit, event.target.value)}
                >
                  <option value="">Choose one</option>
                  {choosable.map((product) => (
                    <option key={product.id} value={product.id}>
                      {product.name}
                    </option>
                  ))}
                </select>
              </label>
              {chosen
                ? chosen.modifierGroups
                    .filter((modifierGroup) => modifierGroup.options.length > 0)
                    .map((modifierGroup) => (
                      <BundleModifierGroup
                        key={modifierGroup.id}
                        unit={unit}
                        group={modifierGroup}
                        selection={choice?.selection ?? {}}
                        onToggle={(optionId) => onToggleOption(unit, modifierGroup, optionId)}
                      />
                    ))
                : null}
              {chosen && unmetGroups(chosen, choice?.selection ?? {}).length > 0 ? (
                <p className="cm-bundle__needed" role="status">
                  Still needed: {unmetGroups(chosen, choice?.selection ?? {}).join(", ")}
                </p>
              ) : null}
            </div>
          );
        })
      )}
    </section>
  );
}

interface BundleModifierGroupProps {
  unit: number;
  group: PublicModifierGroup;
  selection: Selection;
  onToggle(optionId: string): void;
}

/** The options of one chosen bundle dish, with the same rules as ordering the dish on its own. */
function BundleModifierGroup({ unit, group, selection, onToggle }: BundleModifierGroupProps) {
  const limits = groupLimits(group);
  const chosen = selection[group.id] ?? [];
  const single = limits.min === 1 && limits.max === 1;
  const full = limits.max > 1 && chosen.length >= limits.max;
  return (
    <fieldset className="cm-group">
      <legend className="cm-group__name">{group.name}</legend>
      <p className="cm-group__hint">{limits.min > 0 ? `Required · Choose ${limits.min === limits.max ? limits.max : `${limits.min} to ${limits.max}`}` : `Optional · Choose up to ${limits.max}`}</p>
      {group.options.map((option) => {
        const checked = chosen.includes(option.id);
        return (
          <label key={option.id} className="cm-option">
            <input
              className="cm-option__input qd-focusable"
              type={single ? "radio" : "checkbox"}
              name={`${group.id}:${unit}`}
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

/** Every product of the published menu, by id, so a bundle group's product ids become dishes to choose. */
function menuProducts(menu: PublicMenu): Map<string, PublicProduct> {
  return new Map(menu.categories.flatMap((category) => category.products).map((product) => [product.id, product]));
}

/** A group is filled when every unit it includes has a dish whose own required choices are satisfied. */
function isGroupFilled(group: PublicBundleGroup, choices: readonly GroupChoice[], products: Map<string, PublicProduct>): boolean {
  if (choices.filter((choice) => choice.productId !== "").length !== group.requiredQuantity) return false;
  return choices.every((choice) => {
    const product = products.get(choice.productId);
    return product !== undefined && unmetGroups(product, choice.selection).length === 0;
  });
}

/** What the options chosen inside one group add on top of the bundle price. */
function groupExtras(group: PublicBundleGroup, choices: readonly GroupChoice[], products: Map<string, PublicProduct>): number {
  return choices.reduce((sum, choice) => {
    const product = products.get(choice.productId);
    if (!product) return sum;
    return sum + modifierTotal(selectedModifiers(product, choice.selection));
  }, 0);
}

/** What one group's chosen dishes would cost at normal menu prices, options included. */
function groupNormalTotal(group: PublicBundleGroup, choices: readonly GroupChoice[], products: Map<string, PublicProduct>): number {
  return choices.reduce((sum, choice) => {
    const product = products.get(choice.productId);
    if (!product) return sum;
    return sum + unitPrice(product, selectedModifiers(product, choice.selection));
  }, 0);
}

function modifierTotal(modifiers: readonly SelectedModifier[]): number {
  return modifiers.reduce((sum, modifier) => sum + modifier.priceDeltaCentavos, 0);
}

/** One chosen dish as a cart line of the bundle: ids, the name and price the menu showed, and the options. */
function buildBundleItem(choice: GroupChoice, products: Map<string, PublicProduct>, scene: string): CartItem | null {
  const product = products.get(choice.productId);
  if (!product) return null;
  const modifiers = selectedModifiers(product, choice.selection);
  return {
    productId: product.id,
    productName: product.name,
    imageUrl: safeProductImageUrl(product.imageUrl, scene),
    unitPriceCentavos: unitPrice(product, modifiers),
    quantity: 1,
    note: "",
    selectedModifiers: modifiers,
  };
}
