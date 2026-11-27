import { CircleCheck, Clock3, Files } from "lucide-react";

export interface OrderSummaryCounts {
  shown: number;
  awaitingPayment: number;
  completed: number;
}

export function OrderPageSummary({ counts }: Readonly<{ counts: OrderSummaryCounts }>) {
  return (
    <section className="qo-summary" aria-label="Current order results">
      <strong>On this page:</strong>
      <div className="qo-summary__chips">
        <span className="qo-summary__chip qo-summary__chip--shown"><Files aria-hidden="true" />{counts.shown} orders shown</span>
        <span className="qo-summary__chip qo-summary__chip--awaiting"><Clock3 aria-hidden="true" />{counts.awaitingPayment} awaiting payment</span>
        <span className="qo-summary__chip qo-summary__chip--completed"><CircleCheck aria-hidden="true" />{counts.completed} completed</span>
      </div>
    </section>
  );
}
