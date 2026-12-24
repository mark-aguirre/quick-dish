"use client";

import { ChevronRight, ShoppingBag, X } from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { ReceiptDialog } from "../orders/ReceiptDialog";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { categoryPageSchema, productPageSchema, staffTabDetailSchema, tablePageSchema } from "../shared/admin-schemas";
import type { StaffTabDetail, StaffTabRound } from "../tabs/tabs-view";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { CashTenderDialog } from "../shared/CashTenderDialog";
import type { CashPaymentView } from "../shared/CashTenderDialog";
import { formatPhp } from "../shared/format";
import { ClaimEntryDialog } from "./ClaimEntryDialog";
import type { StatutoryClaim } from "./ClaimEntryDialog";
import { MenuPicker } from "./MenuPicker";
import { ModifierPickerDialog } from "./ModifierPickerDialog";
import { OrderEntryActionRail } from "./OrderEntryActionRail";
import { OrderEntryCart } from "./OrderEntryCart";
import { OrderEntryTopBar } from "./OrderEntryTopBar";
import { TablePickerDialog } from "./TablePickerDialog";
import type { OrderEntryTable } from "./TablePickerDialog";
import { staffOrderCreatedSchema } from "./order-entry-schema";
import type { StaffOrderCreated } from "./order-entry-schema";
import {
  CHANNEL_LABELS,
  MAX_LINES,
  addCartLine,
  cartPreviewCentavos,
  cartQuantityByProduct,
  cartUnitCount,
  channelNeedsTable,
  lineKey,
  lineUnitPriceCentavos,
  needsModifierChoice,
  orderEntryRefusal,
  setCartLineNote,
  setCartLineQuantity,
  tabRoundRefusal,
  toCheckoutItems,
} from "./order-entry-view";
import type { CartLine, Category, ChosenModifier, Product, StaffOrderChannel } from "./order-entry-view";
import { useWidePos } from "./use-wide-pos";

type LoadState = "loading" | "ready" | "error";

type Phase =
  | { kind: "building" }
  | { kind: "creating" }
  | { kind: "refused"; message: string }
  | { kind: "created"; order: StaffOrderCreated }
  | { kind: "sent"; tab: StaffTabDetail };

interface OrderEntryWorkspaceProps {
  /** The tab this screen is adding a round to, or undefined for an ordinary counter sale. */
  tabId?: string;
}

/** The round this tab has just taken: the last one on it, which is the one that was sent. */
function latestRound(tab: StaffTabDetail): StaffTabRound | undefined {
  return tab.rounds.reduce<StaffTabRound | undefined>(
    (latest, round) => (latest === undefined || round.roundSequence > latest.roundSequence ? round : latest),
    undefined,
  );
}

/** What the tab now holds, as the cashier reads it back after sending a round. */
function SentRound({ tab }: Readonly<{ tab: StaffTabDetail }>) {
  const round = latestRound(tab);
  return (
    <div className="qoe-created" data-testid="order-entry-sent">
      <p className="qoe-created__number" role="status">
        {round ? `Round ${round.roundSequence} is with the kitchen` : "The round is with the kitchen"} · Tab {tab.tabNumber} · {tab.tableLabel}
      </p>
      <dl className="qoe-created__figures">
        {round ? <div><dt>This round</dt><dd className="qo-money">{formatPhp(round.netCentavos)}</dd></div> : null}
        <div><dt>Rounds</dt><dd>{tab.roundCount}</dd></div>
        <div><dt>Running total</dt><dd className="qo-money" data-testid="order-entry-tab-total">{formatPhp(tab.amountDueCentavos)}</dd></div>
      </dl>
      <p className="qoe-created__paid" role="status">Nothing is paid yet. The table pays when the bill is split.</p>
    </div>
  );
}

/** What the claim shows as on the receipt. The person's own identification never leaves the dialog it was keyed in. */
function claimLabel(claim: StatutoryClaim): string {
  return claim.type === "SENIOR_CITIZEN" ? "Senior Citizen discount" : "PWD discount";
}

/** The amounts QuickDish priced, as the receipt shows them once the order exists. */
function CreatedFigures({ order, collected }: Readonly<{ order: StaffOrderCreated; collected: CashPaymentView | undefined }>) {
  return (
    <div className="qoe-created" data-testid="order-entry-created">
      <p className="qoe-created__number" role="status">Order {order.orderNumber} · {order.tableLabel}</p>
      <dl className="qoe-created__figures">
        <div><dt>Food and drink</dt><dd className="qo-money">{formatPhp(order.payableCentavos)}</dd></div>
        {order.calculation.merchantDiscountCentavos > 0 ? (
          <div><dt>Deals</dt><dd className="qo-money">-{formatPhp(order.calculation.merchantDiscountCentavos)}</dd></div>
        ) : null}
        {order.calculation.discountCentavos > 0 ? (
          <div><dt>Senior or PWD discount</dt><dd className="qo-money">-{formatPhp(order.calculation.discountCentavos)}</dd></div>
        ) : null}
        {order.serviceChargeCentavos > 0 ? (
          <div><dt>Service charge</dt><dd className="qo-money">{formatPhp(order.serviceChargeCentavos)}</dd></div>
        ) : null}
        <div><dt>Amount due</dt><dd className="qo-money" data-testid="order-entry-amount-due">{formatPhp(order.amountDueCentavos)}</dd></div>
      </dl>
      {collected ? (
        <p className="qoe-created__paid" role="status">Paid in cash. Change {formatPhp(collected.changeCentavos)}.</p>
      ) : null}
    </div>
  );
}

/**
 * The counter screen: a cashier or waiter builds an order from the same catalog the diner sees, and takes cash
 * for it. It is laid out the way a restaurant POS is — the order being keyed as a receipt down the left, the menu
 * as touch tiles across the right, and the actions for the whole order along the bottom.
 *
 * Every amount the customer is told comes from the server — the receipt's running total is the menu value and
 * says so, and the figures shown after the order is created are the ones QuickDish priced, promotions, any Senior
 * Citizen or PWD benefit, VAT and the service charge included. `Pay` is the create-order action under the name of
 * the amount it is for; cash is taken afterwards, against the server's own figure.
 *
 * Nothing here is kept between orders: the cart, the promo code and the discount details are cleared the moment
 * the next order is started, and no part of a customer's identification is written to browser storage.
 *
 * With a `tabId` it is the same screen in round mode, which is how a cashier serves a table that will not scan: the
 * tab fixes the bill and the table, so the channel switch and the table picker are gone, `Pay` becomes `Send round
 * to kitchen`, and no cash, receipt or discount control is on the screen at all — a round is cooked immediately
 * and paid for later, from the share the split gives each diner, which is where a Senior or PWD claim belongs.
 */
export function OrderEntryWorkspace({ tabId }: Readonly<OrderEntryWorkspaceProps> = {}) {
  const [categories, setCategories] = useState<readonly Category[]>([]);
  const [products, setProducts] = useState<readonly Product[]>([]);
  const [tables, setTables] = useState<readonly OrderEntryTable[]>([]);
  const [tab, setTab] = useState<StaffTabDetail>();
  const [state, setState] = useState<LoadState>("loading");
  const [attempt, setAttempt] = useState(0);

  const [channel, setChannel] = useState<StaffOrderChannel>("TAKEOUT");
  const [tableId, setTableId] = useState("");
  const [categoryId, setCategoryId] = useState<string>();
  const [query, setQuery] = useState("");
  const [lines, setLines] = useState<readonly CartLine[]>([]);
  const [promoCode, setPromoCode] = useState("");
  const [claim, setClaim] = useState<StatutoryClaim | null>(null);
  const [requestKey, setRequestKey] = useState<string>();

  const [picking, setPicking] = useState<Product>();
  const [claimOpen, setClaimOpen] = useState(false);
  const [tableOpen, setTableOpen] = useState(false);
  const [tendering, setTendering] = useState(false);
  const [collected, setCollected] = useState<CashPaymentView>();
  const [receiptOpen, setReceiptOpen] = useState(false);
  const [phase, setPhase] = useState<Phase>({ kind: "building" });
  const [orderOpen, setOrderOpen] = useState(false);
  const wide = useWidePos();

  const load = useCallback(async (signal: AbortSignal) => {
    try {
      // In round mode the tab fixes the table, so the table list is not read at all: nothing on the screen can
      // choose one.
      const [categoryPage, productPage, tablePage, loadedTab] = await Promise.all([
        adminRequest("/api/catalog/categories?size=100", categoryPageSchema, { signal }),
        adminRequest("/api/catalog/products?size=100", productPageSchema, { signal }),
        tabId ? Promise.resolve(undefined) : adminRequest("/api/tables/list?size=100", tablePageSchema, { signal }),
        tabId ? adminRequest(`/api/tabs/${tabId}`, staffTabDetailSchema, { signal }) : Promise.resolve(undefined),
      ]);
      if (signal.aborted) return;
      setCategories(categoryPage.items.filter((category) => category.available));
      setProducts(productPage.items);
      setTables((tablePage?.items ?? []).filter((table) => table.active).map((table) => ({ id: table.id, label: table.label, active: table.active })));
      setTab(loadedTab);
      setState("ready");
    } catch (error) {
      if (!(error instanceof Error && error.name === "AbortError")) setState("error");
    }
  }, [tabId]);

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

  /**
   * Sends the cart to the tab as one round. It is not a sale: the kitchen cooks it immediately and the money is
   * taken later from the share each diner pays, so nothing here tenders anything.
   */
  async function sendRound() {
    if (phase.kind === "creating" || lines.length === 0 || tabId === undefined) return;
    const key = requestKey ?? crypto.randomUUID();
    setRequestKey(key);
    setPhase({ kind: "creating" });
    try {
      const updated = await adminRequest(`/api/tabs/${tabId}/rounds`, staffTabDetailSchema, {
        method: "POST",
        body: JSON.stringify({
          clientRequestId: key,
          items: toCheckoutItems(lines),
          ...(promoCode.trim() ? { promoCode: promoCode.trim() } : {}),
        }),
      });
      setTab(updated);
      setPhase({ kind: "sent", tab: updated });
    } catch (error) {
      setPhase({ kind: "refused", message: tabRoundRefusal(error instanceof AdminApiError ? error.code : undefined) });
    }
  }

  const created = phase.kind === "created" ? phase.order : undefined;
  const sent = phase.kind === "sent" ? phase.tab : undefined;
  const roundMode = tabId !== undefined;
  const busy = phase.kind === "creating";
  const tableMissing = !roundMode && channelNeedsTable(channel) && tableId === "";
  const chosenTable = tables.find((table) => table.id === tableId);
  const units = cartUnitCount(lines);

  const rail = (
    <OrderEntryActionRail
      created={created !== undefined}
      collected={collected !== undefined}
      lineCount={lines.length}
      totalCentavos={cartPreviewCentavos(lines)}
      busy={busy}
      tableMissing={tableMissing}
      claim={claim}
      roundMode={roundMode}
      roundSent={sent !== undefined}
      {...(roundMode ? { tabHref: `/tabs?tab=${tabId ?? ""}` } : {})}
      onClear={startAnother}
      onClaim={() => setClaimOpen(true)}
      onPay={() => void create()}
      onTakeCash={() => setTendering(true)}
      onViewReceipt={() => setReceiptOpen(true)}
      onStartAnother={startAnother}
      onSendRound={() => void sendRound()}
    />
  );

  /** The cart, the promo code and the claim — the order as it is being keyed, before the server has priced it. */
  const building = (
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

      {claim ? <p className="qoe-claim-chip">{claimLabel(claim)}</p> : null}
    </>
  );

  return (
    <section className="qoe-workspace" aria-labelledby="order-entry-title">
      {/*
        * The screen has no visible title: a cashier who tapped "New order" on the launcher is already told where
        * they are by the Home link beside it, and the height goes to the menu instead. The heading stays in the
        * accessibility tree so the page still answers "what is this screen" to a screen reader.
        */}
      <h1 id="order-entry-title" className="qd-sr-only">{roundMode ? "Add a round to a tab" : "New order"}</h1>

      {state === "loading" ? <p className="qst-state" role="status">Loading the menu…</p> : null}
      {state === "error" ? (
        <div className="qst-state" role="alert">
          <h2>The menu could not load</h2>
          <p>Check the connection and try again.</p>
          <button className="qst-button qst-button--primary" type="button" onClick={() => { setState("loading"); setAttempt((count) => count + 1); }}>Try again</button>
        </div>
      ) : null}

      {state === "ready" ? (
        <div className="qoe-pos">
          <OrderEntryTopBar
            channel={channel}
            {...(tab ? { tabLabel: `Tab ${tab.tabNumber} · ${tab.tableLabel}` } : {})}
            tableLabel={chosenTable?.label}
            query={query}
            searchable={products.length > 0}
            disabled={created !== undefined || busy}
            onChannelChange={(next) => { setChannel(next); changed(); }}
            onOpenTables={() => setTableOpen(true)}
            onQueryChange={setQuery}
          />

          {/*
            * One cart is mounted at a time: the receipt column on a counter-sized screen, the sheet behind the
            * order bar on a narrow one. Neither leaves a control of the other in the tab order.
            */}
          {wide ? (
            <aside className="qoe-receipt" aria-labelledby="order-entry-receipt-title">
              <header className="qoe-receipt__head">
                <h2 id="order-entry-receipt-title">{roundMode ? "This round" : "Current order"}</h2>
                <p className="qoe-receipt__context">
                  {roundMode ? (tab ? `Tab ${tab.tabNumber} · ${tab.tableLabel}` : "Loading the tab…") : (
                    <>
                      {CHANNEL_LABELS[channel]}
                      {channelNeedsTable(channel) ? ` · ${chosenTable?.label ?? "No table yet"}` : ""}
                    </>
                  )}
                </p>
              </header>
              {phase.kind === "refused" ? <p className="qoe-receipt__error" role="alert">{phase.message}</p> : null}
              <div className="qoe-receipt__body">
                {sent ? <SentRound tab={sent} /> : created ? <CreatedFigures order={created} collected={collected} /> : building}
              </div>
            </aside>
          ) : null}

          <MenuPicker
            categories={categories}
            products={products}
            categoryId={categoryId}
            full={lines.length >= MAX_LINES}
            query={query}
            quantityByProduct={cartQuantityByProduct(lines)}
            onCategoryChange={setCategoryId}
            onQueryChange={setQuery}
            onPick={pick}
          />

          {wide ? rail : null}
        </div>
      ) : null}

      {state === "ready" && !wide ? (
        <button type="button" className="qoe-orderbar qd-focusable" onClick={() => setOrderOpen(true)}>
          <ShoppingBag aria-hidden="true" />
          <span className="qoe-orderbar__label">
            {sent ? "Round sent" : created ? `Order ${created.orderNumber}` : roundMode ? "This round" : "This order"}
            <small>
              {sent
                ? `Tab ${sent.tabNumber} · running total ${formatPhp(sent.amountDueCentavos)}`
                : created
                  ? `Amount due ${formatPhp(created.amountDueCentavos)}`
                  : `${units} ${units === 1 ? "item" : "items"}${roundMode && tab ? ` · ${tab.tableLabel}` : chosenTable && channelNeedsTable(channel) ? ` · ${chosenTable.label}` : ""}`}
            </small>
          </span>
          <span className="qoe-orderbar__end">
            <strong className="qoe-orderbar__action">
              {sent ? "View tab" : created ? "View order" : <span className="qo-money" data-testid="order-entry-bar-total">{formatPhp(cartPreviewCentavos(lines))}</span>}
            </strong>
            <ChevronRight className="qoe-orderbar__chevron" aria-hidden="true" focusable="false" />
          </span>
        </button>
      ) : null}

      {state === "ready" && !wide && orderOpen ? (
        <AccessibleDialog className="qoe-order-dialog" labelledBy="order-entry-dock-title" onClose={() => setOrderOpen(false)}>
          <div className="qoe-dock">
            <header className="qoe-dialog__header">
              <h2 id="order-entry-dock-title">{roundMode ? "This round" : "This order"}</h2>
              <button className="qoe-dialog__close qd-focusable" type="button" aria-label="Close" onClick={() => setOrderOpen(false)}><X aria-hidden="true" focusable="false" /></button>
            </header>

            {phase.kind === "refused" ? <p className="qoe-receipt__error" role="alert">{phase.message}</p> : null}

            {sent ? <SentRound tab={sent} /> : created ? <CreatedFigures order={created} collected={collected} /> : building}

            {rail}
          </div>
        </AccessibleDialog>
      ) : null}

      {tableOpen ? (
        <TablePickerDialog
          tables={tables}
          tableId={tableId}
          disabled={created !== undefined || busy}
          onChoose={(next) => { setTableId(next); changed(); setTableOpen(false); }}
          onClose={() => setTableOpen(false)}
        />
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
