import { MAX_QUANTITY } from "../features/cart/cart-reducer";
import { MinusIcon, PlusIcon } from "./icons";

interface QuantityStepperProps {
  /** The item's name, used in the control labels. */
  name: string;
  quantity: number;
  onDecrement(): void;
  onIncrement(): void;
  /** True when the decrease control at quantity 1 removes the item, rather than being unavailable. */
  removesAtOne?: boolean;
  className?: string;
}

/** Minus, count and plus controls. Both buttons are 44 by 44 pixels; the count is announced politely. */
export function QuantityStepper({ name, quantity, onDecrement, onIncrement, removesAtOne = false, className }: QuantityStepperProps) {
  const removing = removesAtOne && quantity <= 1;
  const decreaseLabel = removing ? `Remove ${name} from order` : `Remove one ${name}`;
  return (
    <div className={["cm-stepper", className].filter(Boolean).join(" ")} role="group" aria-label={`Quantity of ${name}`}>
      <button type="button" className="cm-stepper__button qd-focusable" aria-label={decreaseLabel} disabled={!removesAtOne && quantity <= 1} onClick={onDecrement}>
        <MinusIcon />
      </button>
      <output className="cm-stepper__count" aria-live="polite">
        {quantity}
      </output>
      <button type="button" className="cm-stepper__button qd-focusable" aria-label={`Add one ${name}`} disabled={quantity >= MAX_QUANTITY} onClick={onIncrement}>
        <PlusIcon />
      </button>
    </div>
  );
}
