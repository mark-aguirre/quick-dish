package ph.quickdish.api.shift;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.time.BusinessZone;
import ph.quickdish.api.receipt.ReceiptNotice;
import ph.quickdish.api.shift.ShiftReadQuery.Scope;
import ph.quickdish.api.shift.ShiftViews.DrawerBlockView;
import ph.quickdish.api.shift.ShiftViews.ReadReceiptsView;
import ph.quickdish.api.shift.ShiftViews.ReadRefundsView;
import ph.quickdish.api.shift.ShiftViews.ReadWindowView;
import ph.quickdish.api.shift.ShiftViews.RegisterReadKind;
import ph.quickdish.api.shift.ShiftViews.RegisterReadView;
import ph.quickdish.api.shift.ShiftViews.ShiftActor;

/**
 * Assembles the one document both reads render. An X-read and a Z-read differ in their window, their drawer and
 * whether the result is stored; every figure on them is computed here, from the same queries, so the two can never
 * drift apart.
 *
 * <p>{@link ReceiptNotice#NOTICE} is printed on both. A page headed Z-READ is the one somebody is most likely to
 * file, so it is the last place to leave out the sentence saying this product holds no BIR accreditation of the
 * invoice format.
 */
@Service
class RegisterReads {

    private final ShiftReadQuery query;

    RegisterReads(ShiftReadQuery query) {
        this.query = query;
    }

    /**
     * The document over one window.
     *
     * @param shiftId the shift an X-read covers, or null for a Z-read, which covers a window rather than a drawer
     * @param scope which settled rows belong to this read: the window itself, or the key a stored read stamped
     * @param drawer the drawer block, which the caller computes from the shift or from the window's closed shifts
     */
    @Transactional(readOnly = true)
    Composed compose(TenantId tenant, RegisterReadKind kind, UUID shiftId, Instant start, Instant until,
            Scope scope, DrawerBlockView drawer, ShiftActor takenBy, Instant takenAt) {
        ShiftReadQuery.Sales sales = query.sales(tenant, scope);
        ReadRefundsView refunds = query.refunds(tenant, scope, start);
        RegisterReadView document = new RegisterReadView(kind, shiftId,
                new ReadWindowView(start, until, BusinessZone.NAME),
                sales.salesView(refunds.refundedCentavos()), sales.discounts(), sales.vat(), sales.tenders(),
                sales.channels(), refunds, query.voids(tenant, start, until), drawer,
                withPrintedNumbers(tenant, sales.receipts()), query.openTabs(tenant), takenBy, takenAt,
                ReceiptNotice.NOTICE, ShiftViews.CURRENCY);
        return new Composed(document, sales);
    }

    /**
     * The document and the sale block it was built from. A Z-read asserts its identities over these very figures
     * rather than over a second query, so the numbers it checks are the numbers it stores.
     */
    record Composed(RegisterReadView document, ShiftReadQuery.Sales sales) {
    }

    /**
     * The first and last invoice numbers as they were printed, prefix included. They are read back rather than
     * rendered from their sequence numbers, because the prefix is frozen per receipt: rendering them again after a
     * prefix change would restate a document already handed over.
     */
    private ReadReceiptsView withPrintedNumbers(TenantId tenant, ReadReceiptsView receipts) {
        if (receipts.receiptCount() == 0) {
            return receipts;
        }
        List<String> numbers = query.receiptNumbers(tenant, receipts.firstSequenceNumber(),
                receipts.lastSequenceNumber());
        String first = numbers.isEmpty() ? null : numbers.get(0);
        String last = numbers.isEmpty() ? null : numbers.get(numbers.size() - 1);
        return new ReadReceiptsView(receipts.receiptCount(), receipts.firstSequenceNumber(),
                receipts.lastSequenceNumber(), first, last, receipts.unreceiptedSaleCount(),
                receipts.unreceiptedSalesCentavos());
    }
}
