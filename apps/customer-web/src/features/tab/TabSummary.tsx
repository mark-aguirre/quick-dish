"use client";

import Link from "next/link";
import { Button, Money } from "@quickdish/ui";
import { isCancelled, outstandingCentavos, roundLabel, tabLabel, tabStatusLabel } from "./tab-view";
import type { Tab } from "./tab-schema";

interface TabSummaryProps {
  scene: string;
  tab: Tab;
  /** Opens the split sheet. Absent while the tab already has a plan. */
  onAskForBill?(): void;
}

/**
 * The table's running bill: what it owes so far, and every round on it as its own group. The rounds are
 * already with the kitchen, so this screen never offers to pay one of them; the bill is settled as shares.
 */
export function TabSummary({ scene, tab, onAskForBill }: Readonly<TabSummaryProps>) {
  const outstanding = outstandingCentavos(tab);
  return (
    <section className="cm-tab__summary" aria-labelledby="cm-tab-title">
      <header className="cm-tab__head">
        <h1 id="cm-tab-title">{tabLabel(tab)}</h1>
        <p className="cm-tab__where">{tab.tableLabel} · {tabStatusLabel(tab.status)}</p>
      </header>

      <dl className="cm-tab__totals" data-testid="tab-totals">
        <div><dt>Food and drink</dt><dd><Money centavos={tab.payableCentavos} /></dd></div>
        {tab.merchantDiscountCentavos > 0 ? (
          <div><dt>Restaurant discount</dt><dd>-<Money centavos={tab.merchantDiscountCentavos} /></dd></div>
        ) : null}
        {tab.serviceChargeCentavos > 0 ? (
          <div><dt>Service charge</dt><dd><Money centavos={tab.serviceChargeCentavos} /></dd></div>
        ) : null}
        <div className="cm-tab__totals-main"><dt>Running total</dt><dd data-testid="tab-amount-due"><Money centavos={tab.amountDueCentavos} /></dd></div>
        {tab.paidCentavos > 0 ? (
          <>
            <div><dt>Paid so far</dt><dd data-testid="tab-paid"><Money centavos={tab.paidCentavos} /></dd></div>
            <div><dt>Still to pay</dt><dd data-testid="tab-outstanding"><Money centavos={outstanding} /></dd></div>
          </>
        ) : null}
      </dl>

      <section className="cm-tab__rounds" aria-labelledby="cm-tab-rounds-title">
        <h2 id="cm-tab-rounds-title">Rounds</h2>
        {tab.rounds.length === 0 ? (
          <p className="cm-empty">Nothing is on this tab yet.</p>
        ) : (
          <ul className="cm-tab__round-list">
            {tab.rounds.map((round) => (
              <li key={round.publicId}>
                <details className="cm-tab__round" open={round.roundSequence === tab.rounds.length}>
                  <summary>
                    <span className="cm-tab__round-name">{roundLabel(round)}</span>
                    {round.chairLabel ? <span className="cm-tab__round-chair">{round.chairLabel}</span> : null}
                    <Money centavos={round.netCentavos} className="cm-tab__round-total" />
                  </summary>
                  {isCancelled(round) ? <p className="cm-tab__round-note">This round was cancelled and is not on the bill.</p> : null}
                  <ul className="cm-tab__lines">
                    {round.lines.map((line, index) => (
                      <li key={`${index}:${line.name}`} className="cm-tab__line">
                        <span className="cm-tab__qty">{line.quantity} ×</span>
                        <div>
                          <p className="cm-tab__line-name">{line.name}</p>
                          {line.modifiers.length > 0 ? <p className="cm-tab__line-detail">{line.modifiers.map((modifier) => modifier.name).join(", ")}</p> : null}
                          {line.note ? <p className="cm-tab__line-detail">Note: {line.note}</p> : null}
                        </div>
                        <Money centavos={line.netLineTotalCentavos} className="cm-tab__line-amount" />
                      </li>
                    ))}
                  </ul>
                </details>
              </li>
            ))}
          </ul>
        )}
      </section>

      <div className="cm-tab__actions">
        {tab.status === "OPEN" ? (
          <Link className="qd-button qd-button--secondary qd-focusable" href={`/t/${scene}`} prefetch={false}>Add another round</Link>
        ) : null}
        {onAskForBill && tab.status === "OPEN" ? (
          <Button className="cm-tab__bill" disabled={tab.amountDueCentavos === 0} onClick={onAskForBill}>Ask for the bill</Button>
        ) : null}
      </div>
      <p className="cm-tab__hint">Your table&apos;s bill stays open until you pay it.</p>
    </section>
  );
}
