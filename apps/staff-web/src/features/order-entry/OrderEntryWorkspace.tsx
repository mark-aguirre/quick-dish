"use client";

import { Check, ChevronRight, Search, ShoppingBag, X } from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { ReceiptDialog } from "../orders/ReceiptDialog";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { categoryPageSchema, productPageSchema, tablePageSchema } from "../shared/admin-schemas";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { CashTenderDialog } from "../shared/CashTenderDialog";
import type { CashPaymentView } from "../shared/CashTenderDialog";
import { formatPhp } from "../shared/format";
import { ClaimEntryDialog } from "./ClaimEntryDialog";
import type { StatutoryClaim } from "./ClaimEntryDialog";
import { MenuPicker } from "./MenuPicker";
import { ModifierPickerDialog } from "./ModifierPickerDialog";
import { OrderEntryCart } from "./OrderEntryCart";
import { staffOrderCreatedSchema } from "./order-entry-schema";
import type { StaffOrderCreated } from "./order-entry-schema";
import {
  CHANNEL_HINTS,
  CHANNEL_LABELS,
  MAX_LINES,
  addCartLine,
  cartPreviewCentavos,
  cartUnitCount,
  channelNeedsTable,
  lineKey,
  lineUnitPriceCentavos,
  needsModifierChoice,
  orderEntryRefusal,
  setCartLineNote,
  setCartLineQuantity,
  toCheckoutItems,
} from "./order-entry-view";
import type { CartLine, Category, ChosenModifier, Product, StaffOrderChannel } from "./order-entry-view";

type Table = { id: string; label: string; active: boolean };
type LoadState = "loading" | "ready" | "error";

type Phase =
  | { kind: "building" }
  | { kind: "creating" }
  | { kind: "refused"; message: string }
  | { kind: "created"; order: StaffOrderCreated };

const CHANNELS: readonly StaffOrderChannel[] = ["DINE_IN_STAFF", "TAKEOUT"];
/** Past this many tables the picker offers a search, so a large floor is found by typing rather than scrolling. */
const TABLE_SEARCH_FROM = 12;

/**
 * The counter screen: a cashier or waiter builds an order from the same catalog the diner sees, and takes cash
 * for it. Every amount the customer is told comes from the server — the dock's running total is the menu value
 * and says so, and the figures shown after the order is created are the ones QuickDish priced, promotions, any
 * Senior Citizen or PWD benefit, VAT and the service charge included.
 *
 * Nothing here is kept between orders: the cart, the promo code and the discount details are cleared the moment
 * the next order is started, and no part of a customer's identification is written to browser storage.
 */
export function OrderEntryWorkspace() {
  const [categories, setCategories] = useState<readonly Category[]>([]);
  const [products, setProducts] = useState<readonly Product[]>([]);
  const [tables, setTables] = useState<readonly Table[]>([]);
  const [state, setState] = useState<LoadState>("loading");
  const [attempt, setAttempt] = useState(0);

  const [channel, setChannel] = useState<StaffOrderChannel>("TAKEOUT");
  const [tableId, setTableId] = useState("");
  const [categoryId, setCategoryId] = useState<string>();
  const [lines, setLines] = useState<readonly CartLine[]>([]);
  const [promoCode, setPromoCode] = useState("");
  const [claim, setClaim] = useState<StatutoryClaim | null>(null);
  const [requestKey, setRequestKey] = useState<string>();

  const [picking, setPicking] = useState<Product>();
  const [claimOpen, setClaimOpen] = useState(false);
  const [tendering, setTendering] = useState(false);
  const [collected, setCollected] = useState<CashPaymentView>();
  const [receiptOpen, setReceiptOpen] = useState(false);
  const [phase, setPhase] = useState<Phase>({ kind: "building" });
  const [orderOpen, setOrderOpen] = useState(false);
  const [tableQuery, setTableQuery] = useState("");

  const load = useCallback(async (signal: AbortSignal) => {
    try {
      const [categoryPage, productPage, tablePage] = await Promise.all([
        adminRequest("/api/catalog/categories?size=100", categoryPageSchema, { signal }),
        adminRequest("/api/catalog/products?size=100", productPageSchema, { signal }),
        adminRequest("/api/tables/list?size=100", tablePageSchema, { signal }),
      ]);
      if (signal.aborted) return;
      setCategories(categoryPage.items.filter((category) => category.available));
      setProducts(productPage.items);
      setTables(tablePage.items.filter((table) => table.active).map((table) => ({ id: table.id, label: table.label, active: table.active })));
      setState("ready");
    } catch (error) {
      if (!(error instanceof Error && error.name === "AbortError")) setState("error");
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [attempt, load]);

  /** Any change to what is being sold is a different request, so it gets a request key of its own. */
  function changed() {
    setRequestKey(undefined);
    setPhase((current) => (current.kind === "refused" ? { kind: "building" } : current));
  }

  function add(product: Product, modifiers: readonly ChosenModifier[]) {
    setLines((current) => addCartLine(current, {
      key: lineKey(product.id, modifiers.map((modifier) => modifier.id)),
      productId: product.id,
      name: product.name,
      unitPriceCentavos: lineUnitPriceCentavos(product, modifiers),
      quantity: 1,
      note: "",
      modifiers,
    }));
    changed();
  }

  function pick(product: Product) {
    if (needsModifierChoice(product)) setPicking(product);
    else add(product, []);
  }

  function startAnother() {
    setLines([]);
    setPromoCode("");
    setClaim(null);
    setTableId("");
    setTableQuery("");
    setRequestKey(undefined);
    setCollected(undefined);
    setOrderOpen(false);
    setPhase({ kind: "building" });
  }

  async function create() {
    if (phase.kind === "creating" || lines.length === 0) return;
    if (channelNeedsTable(channel) && tableId === "") return;
    const key = requestKey ?? crypto.randomUUID();
    setRequestKey(key);
    setPhase({ kind: "creating" });
    try {
      const order = await adminRequest("/api/orders/create", staffOrderCreatedSchema, {
        method: "POST",
        body: JSON.stringify({
          clientRequestId: key,
          channel,
          ...(channelNeedsTable(channel) ? { tableId } : {}),
          items: toCheckoutItems(lines),
          ...(promoCode.trim() ? { promoCode: promoCode.trim() } : {}),
          ...(claim ? { statutoryClaim: { ...claim, customerName: claim.customerName.trim(), idReference: claim.idReference.trim() } } : {}),
        }),
      });
      // The claim leaves this screen the moment the order carries it.
      setClaim(null);
      setPhase({ kind: "created", order });
    } catch (error) {
      setPhase({ kind: "refused", message: orderEntryRefusal(error instanceof AdminApiError ? error.code : undefined) });
    }
  }

  const created = phase.kind === "created" ? phase.order : undefined;
  const busy = phase.kind === "creating";
  const tableMissing = channelNeedsTable(channel) && tableId === "";
  const tableNeedle = tableQuery.trim().toLocaleLowerCase();
  const shownTables = tableNeedle ? tables.filter((table) => table.label.toLocaleLowerCase().includes(tableNeedle)) : tables;
  const chosenTable = tables.find((table) => table.id === tableId);
  const units = cartUnitCount(lines);

  return (
    <section className="qoe-workspace" aria-labelledby="order-entry-title">
      {/*
        * The screen has no visible title: a cashier who tapped "New order" on the launcher is already told where
        * they are by the Home link beside it, and the height goes to the menu instead. The heading stays in the
        * accessibility tree so the page still answers "what is this screen" to a screen reader.
        */}
      <h1 id="order-entry-title" className="qd-sr-only">New order</h1>

      {state === "loading" ? <p className="qst-state" role="status">Loading the menu…</p> : null}
      {state === "error" ? (
        <div className="qst-state" role="alert">
          <h2>The menu could not load</h2>
          <p>Check the connection and try again.</p>
          <button className="qst-button qst-button--primary" type="button" onClick={() => { setState("loading"); setAttempt((count) => count + 1); }}>Try again</button>
        </div>
      ) : null}

      {state === "ready" ? (
        <div className="qoe-layout">
          <div className="qoe-setup">
            <fieldset className="qoe-card qoe-channel" disabled={created !== undefined || busy}>
              <legend className="qoe-card__title">Order type</legend>
              <div className="qoe-channel__options">
                {CHANNELS.map((option) => (
                  <label key={option} className="qoe-tile qoe-channel__option">
                    <input
                      type="radio"
                      name="order-channel"
                      checked={channel === option}
                      onChange={() => { setChannel(option); changed(); }}
                    />
                    <span>{CHANNEL_LABELS[option]}</span>
                  </label>
                ))}
              </div>
              <p className="qoe-channel__hint">{CHANNEL_HINTS[channel]}</p>
            </fieldset>

            {channelNeedsTable(channel) ? (
              <fieldset className="qoe-card qoe-tables" disabled={created !== undefined || busy}>
                <legend className="qoe-card__title">Table</legend>
                <div className="qoe-tables__bar">
                  <p className="qoe-tables__chosen" aria-live="polite">{chosenTable ? `Chosen: ${chosenTable.label}` : `${tables.length} ${tables.length === 1 ? "table" : "tables"}`}</p>
                  {tables.length > TABLE_SEARCH_FROM ? (
                    <label className="qoe-search qoe-search--compact">
                      <Search aria-hidden="true" />
                      <span className="qd-sr-only">Find a table</span>
                      <input type="search" placeholder="Find a table" autoComplete="off" value={tableQuery} onChange={(event) => setTableQuery(event.target.value)} />
                    </label>
                  ) : null}
                </div>
                <div className="qoe-tables__list">
                  {shownTables.map((table) => (
                    <label key={table.id} className="qoe-tile qoe-tables__option">
                      <input
                        type="radio"
                        name="order-table"
                        checked={tableId === table.id}
                        onChange={() => { setTableId(table.id); changed(); }}
                      />
                      <span>{table.label}</span>
                      {/* The chosen table says so with a mark as well as the mint fill; the radio carries it for a screen reader. */}
                      {tableId === table.id ? (
                        <span className="qoe-tables__check" data-testid="order-entry-table-check" aria-hidden="true">
                          <Check focusable="false" strokeWidth={3} />
                        </span>
                      ) : null}
                    </label>
                  ))}
                  {shownTables.length === 0 ? <p className="qoe-grid__empty">{tables.length === 0 ? "No active tables." : "No table matches that search."}</p> : null}
                </div>
              </fieldset>
            ) : null}
          </div>

          <MenuPicker
            categories={categories}
            products={products}
            categoryId={categoryId}
            full={lines.length >= MAX_LINES}
            onCategoryChange={setCategoryId}
            onPick={pick}
          />

          {orderOpen ? (
          <AccessibleDialog className="qoe-order-dialog" labelledBy="order-entry-dock-title" onClose={() => setOrderOpen(false)}>
          <div className="qoe-dock">
            <header className="qoe-dock__header">
              <h2 id="order-entry-dock-title">This order</h2>
              <button className="qoe-dock__close qd-focusable" type="button" aria-label="Close" onClick={() => setOrderOpen(false)}><X aria-hidden="true" /></button>
            </header>

            {phase.kind === "refused" ? <p className="qoe-dock__error" role="alert">{phase.message}</p> : null}

            {created ? (
              <div className="qoe-created" data-testid="order-entry-created">
                <p className="qoe-created__number" role="status">Order {created.orderNumber} · {created.tableLabel}</p>
                <dl className="qoe-created__figures">
                  <div><dt>Food and drink</dt><dd className="qo-money">{formatPhp(created.payableCentavos)}</dd></div>
                  {created.calculation.merchantDiscountCentavos > 0 ? (
                    <div><dt>Deals</dt><dd className="qo-money">-{formatPhp(created.calculation.merchantDiscountCentavos)}</dd></div>
                  ) : null}
                  {created.calculation.discountCentavos > 0 ? (
                    <div><dt>Senior or PWD discount</dt><dd className="qo-money">-{formatPhp(created.calculation.discountCentavos)}</dd></div>
                  ) : null}
                  {created.serviceChargeCentavos > 0 ? (
                    <div><dt>Service charge</dt><dd className="qo-money">{formatPhp(created.serviceChargeCentavos)}</dd></div>
                  ) : null}
                  <div><dt>Amount due</dt><dd className="qo-money" data-testid="order-entry-amount-due">{formatPhp(created.amountDueCentavos)}</dd></div>
                </dl>
                {collected ? (
                  <p className="qoe-created__paid" role="status">
                    Paid in cash. Change {formatPhp(collected.changeCentavos)}.
                  </p>
                ) : null}
                <div className="qoe-dock__actions">
                  {collected ? (
                    <>
                      <button type="button" className="qst-button" onClick={() => setReceiptOpen(true)}>View receipt</button>
                      <button type="button" className="qst-button qst-button--primary" onClick={startAnother}>Start another order</button>
                    </>
                  ) : (
                    <>
                      <button type="button" className="qst-button" onClick={startAnother}>Start another order</button>
                      <button type="button" className="qst-button qst-button--primary" onClick={() => setTendering(true)}>Take cash</button>
                    </>
                  )}
                </div>
              </div>
            ) : (
              <>
                <OrderEntryCart
                  lines={lines}
                  busy={busy}
                  onQuantityChange={(key, quantity) => { setLines((current) => setCartLineQuantity(current, key, quantity)); changed(); }}
                  onNoteChange={(key, note) => { setLines((current) => setCartLineNote(current, key, note)); changed(); }}
                />

                <label className="qoe-field">
                  <span>Promo code</span>
                  <input type="text" maxLength={64} autoComplete="off" value={promoCode} disabled={busy} onChange={(event) => { setPromoCode(event.target.value); changed(); }} />
                </label>

                <button type="button" className="qst-button" disabled={busy} onClick={() => setClaimOpen(true)}>
                  {claim ? `${claim.type === "SENIOR_CITIZEN" ? "Senior Citizen" : "PWD"} discount added` : "Add Senior or PWD discount"}
                </button>

                <div className="qoe-dock__actions">
                  <button
                    type="button"
                    className="qst-button qst-button--primary"
                    disabled={lines.length === 0 || tableMissing || busy}
                    aria-busy={busy}
                    onClick={() => void create()}
                  >
                    {busy ? "Creating…" : "Create order"}
                  </button>
                </div>
                {tableMissing && lines.length > 0 ? <p className="qoe-cart__hint">Choose a table before creating this order.</p> : null}
              </>
            )}
          </div>
          </AccessibleDialog>
          ) : null}
        </div>
      ) : null}
      {state === "ready" ? (
        <button type="button" className="qoe-orderbar qd-focusable" onClick={() => setOrderOpen(true)}>
          <ShoppingBag aria-hidden="true" />
          <span className="qoe-orderbar__label">
            {created ? `Order ${created.orderNumber}` : "This order"}
            <small>
              {created
                ? `Amount due ${formatPhp(created.amountDueCentavos)}`
                : `${units} ${units === 1 ? "item" : "items"}${chosenTable && channelNeedsTable(channel) ? ` · ${chosenTable.label}` : ""}`}
            </small>
          </span>
          <span className="qoe-orderbar__end">
            <strong className="qoe-orderbar__action">
              {created ? "View order" : <span className="qo-money" data-testid="order-entry-bar-total">{formatPhp(cartPreviewCentavos(lines))}</span>}
            </strong>
            <ChevronRight className="qoe-orderbar__chevron" aria-hidden="true" focusable="false" />
          </span>
        </button>
      ) : null}

      {picking ? (
        <ModifierPickerDialog
          product={picking}
          onAdd={(modifiers) => { add(picking, modifiers); setPicking(undefined); }}
          onClose={() => setPicking(undefined)}
        />
      ) : null}

      {claimOpen ? (
        <ClaimEntryDialog
          value={claim}
          onSave={(next) => { setClaim(next); setClaimOpen(false); changed(); }}
          onClose={() => setClaimOpen(false)}
        />
      ) : null}

      {created && tendering ? (
        <CashTenderDialog
          amountDueCentavos={created.amountDueCentavos}
          tenderPath={`/api/orders/${created.orderId}/cash-payment`}
          subject={`Order ${created.orderNumber}`}
          onCollected={setCollected}
          onClose={() => setTendering(false)}
        />
      ) : null}

      {created && receiptOpen ? (
        <ReceiptDialog orderId={created.orderId} orderNumber={created.orderNumber} onClose={() => setReceiptOpen(false)} />
      ) : null}
    </section>
  );
}
