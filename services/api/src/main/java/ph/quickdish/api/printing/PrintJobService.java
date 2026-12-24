package ph.quickdish.api.printing;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.ordering.OrderTicketService;
import ph.quickdish.api.payment.StaffPaymentViews.CashCollector;
import ph.quickdish.api.printing.PrintJobStore.PrintJobRef;
import ph.quickdish.api.printing.PrintRequests.PrintJobResultCommand;
import ph.quickdish.api.printing.PrintRequests.QueuePrintJobCommand;
import ph.quickdish.api.printing.PrintRequests.RetryPrintJobCommand;
import ph.quickdish.api.printing.PrintViews.PrintJobView;
import ph.quickdish.api.receipt.ReceiptService;
import ph.quickdish.api.shift.RegisterLookup;

/**
 * The lifecycle of one printed document: queue it for a register's printer, report what the device did, and send a
 * failed one again.
 *
 * <p>It does not replace the receipt print trail and is not allowed to look like it does. A receipt's print is
 * recorded first, by {@code ReceiptService}, so an unrecorded print never happened; a job is the record of the
 * <em>attempt</em> beside it, and it is the fact the product could not state before — a receipt that never left
 * the printer used to look exactly like one nobody asked for.
 *
 * <p>Each act owns its transaction and calls {@link PrintJobStore}, whose methods are
 * {@code Propagation.MANDATORY}, so a job can never outlive the register or the document it names. A queue reads
 * its request key first, so a double-tapped Print replays the job it already queued; a retry neither issues a
 * document nor marks a receipt reprinted a second time, because the document is the one already recorded.
 */
@Service
public class PrintJobService {

    private static final Logger LOG = LoggerFactory.getLogger(PrintJobService.class);

    private final PrintJobStore jobs;
    private final RegisterLookup registers;
    private final ReceiptService receipts;
    private final OrderTicketService tickets;
    private final AuditTrail audit;
    private final JdbcClient jdbc;
    private final Clock clock;

    PrintJobService(PrintJobStore jobs, RegisterLookup registers, ReceiptService receipts,
            OrderTicketService tickets, AuditTrail audit, JdbcClient jdbc, Clock clock) {
        this.jobs = jobs;
        this.registers = registers;
        this.receipts = receipts;
        this.tickets = tickets;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * Queues one issued receipt for a register's printer. It is held under the permission that reprints a
     * receipt, because queueing a copy of a document is the act an auditor asks about.
     *
     * @throws ApiProblemException {@code 404} for a register this restaurant does not have;
     *         {@code 409 register-not-active}, {@code 409 print-subject-invalid} for a receipt it has not issued,
     *         or {@code 409 request-key-reused}
     */
    @PreAuthorize("hasAuthority('PERM_RECEIPT_REPRINT')")
    @Transactional
    public Queued queueReceipt(QueuePrintJobCommand command) {
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        requireQueueable(command);
        if (command.receiptId() == null || command.orderId() != null) {
            throw PrintRules.printSubjectInvalid("A receipt job names the receipt it prints, and nothing else.");
        }
        if (command.stationId() != null) {
            throw PrintRules.printSubjectInvalid("A receipt is not a station's ticket.");
        }
        String receiptNumber = receipts.issuedReceiptNumber(tenant, command.receiptId())
                .orElseThrow(() -> PrintRules.printSubjectInvalid(
                        "This receipt has not been issued, so there is nothing to print."));
        registers.requireActive(tenant, command.registerId());
        Instant now = now();
        PrintJobRef job = jobs.enqueueReceipt(tenant, command.registerId(), command.receiptId(),
                CurrentStaff.current().userId(), command.clientRequestId(), now);
        boolean created = queuedNow(job, now);
        if (created) {
            record(AuditEvent.RECEIPT_PRINT_QUEUED, job, receiptNumber, null, command.clientRequestId());
        }
        return new Queued(view(tenant, job), created);
    }

    /**
     * Queues one order's kitchen ticket. It is held under the board permission: a ticket is kitchen work, carries
     * no money and allocates no number.
     *
     * @throws ApiProblemException {@code 404} for a register this restaurant does not have;
     *         {@code 409 register-not-active}, {@code 409 print-subject-invalid} for an order with no work on any
     *         board, or {@code 409 request-key-reused}
     */
    @PreAuthorize("hasAuthority('PERM_KITCHEN_BOARD')")
    @Transactional
    public Queued queueKitchenTicket(QueuePrintJobCommand command) {
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        requireQueueable(command);
        if (command.orderId() == null || command.receiptId() != null) {
            throw PrintRules.printSubjectInvalid("A ticket job names the order it prints, and nothing else.");
        }
        requireTicket(tenant, command.orderId(), command.stationId());
        registers.requireActive(tenant, command.registerId());
        Instant now = now();
        PrintJobRef job = jobs.enqueueKitchenTicket(tenant, command.registerId(), command.orderId(),
                CurrentStaff.current().userId(), command.clientRequestId(), now);
        boolean created = queuedNow(job, now);
        if (created) {
            record(AuditEvent.RECEIPT_PRINT_QUEUED, job, null, null, command.clientRequestId());
        }
        return new Queued(view(tenant, job), created);
    }

    /**
     * Records what the printer did. Reporting the state a job already carries is the browser retrying its own
     * report and answers with the job unchanged, so an attempt count is never inflated by a repeated report.
     *
     * @throws ApiProblemException {@code 404} when the restaurant has no such job;
     *         {@code 409 print-job-settled} when it already printed; {@code 400 print-result-invalid} when the
     *         state and the error code disagree
     */
    @PreAuthorize("hasAuthority('PERM_PRINTER_READ')")
    @Transactional
    public PrintJobView reportResult(UUID jobId, PrintJobResultCommand command) {
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        if (command.clientRequestId() == null || command.state() == null) {
            throw PrintRules.resultInvalid("A result is PRINTED, FAILED or OFFLINE, under its own request key.");
        }
        PrintJobRef current = jobs.find(tenant, jobId).orElseThrow(PrintRules::notFound);
        if (current.state() == command.state() && current.state() != PrintJobState.QUEUED) {
            LOG.debug("Print result replayed state={}", current.state());
            return view(tenant, current);
        }
        PrintJobRef job = jobs.report(tenant, jobId, command.state(), command.errorCode(), now());
        if (job.state() == PrintJobState.FAILED) {
            record(AuditEvent.RECEIPT_PRINT_FAILED, job, receiptNumber(tenant, job), job.lastErrorCode(),
                    command.clientRequestId());
        }
        return view(tenant, job);
    }

    /**
     * Puts a failed or offline job back in the queue. A job already queued is the retry replaying and answers
     * unchanged.
     *
     * @throws ApiProblemException {@code 404} when the restaurant has no such job;
     *         {@code 409 print-job-settled} when it already printed
     */
    @PreAuthorize("hasAuthority('PERM_PRINT_JOB_RETRY')")
    @Transactional
    public PrintJobView retry(UUID jobId, RetryPrintJobCommand command) {
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        if (command.clientRequestId() == null) {
            throw PrintRules.invalid("Name the request this retry belongs to.");
        }
        PrintJobRef current = jobs.find(tenant, jobId).orElseThrow(PrintRules::notFound);
        if (current.state() == PrintJobState.QUEUED) {
            LOG.debug("Print retry replayed");
            return view(tenant, current);
        }
        return view(tenant, jobs.retry(tenant, jobId, now()));
    }

    // --------------------------------------------------------------------------------------------- plumbing

    /** The three facts every queue needs before it can mean anything: a key, a drawer and a kind. */
    private static void requireQueueable(QueuePrintJobCommand command) {
        if (command.clientRequestId() == null || command.registerId() == null || command.kind() == null) {
            throw PrintRules.invalid("Name the register, what kind of document this is, and the request it "
                    + "belongs to.");
        }
    }

    /**
     * Whether this call is the one that queued the job rather than a replay of its request key. The store answers
     * a replayed key with the job it already wrote, and the time this call passed in is the one thing that tells
     * the two apart: a job created now carries exactly it.
     */
    private static boolean queuedNow(PrintJobRef job, Instant now) {
        return job.createdAt().equals(now);
    }

    /**
     * That the order has work on a board at all, and that the station named is one of its own. A ticket job for
     * an order no board ever saw has nothing to print, and a station the order has no work at would print a blank
     * ticket.
     */
    private void requireTicket(TenantId tenant, UUID orderId, UUID stationId) {
        var open = tickets.ticketsOf(tenant, orderId);
        if (open.isEmpty()) {
            throw PrintRules.printSubjectInvalid("This order has no kitchen work to print.");
        }
        if (stationId != null
                && open.stream().noneMatch(ticket -> stationId.equals(ticket.stationId()))) {
            throw PrintRules.printSubjectInvalid("This order has no work at that station.");
        }
    }

    private String receiptNumber(TenantId tenant, PrintJobRef job) {
        return job.receiptId() == null ? null
                : receipts.issuedReceiptNumber(tenant, job.receiptId()).orElse(null);
    }

    private void record(AuditEvent event, PrintJobRef job, String receiptNumber, String errorCode,
            UUID clientRequestId) {
        AuditDetails.Builder details = AuditDetails.of(event)
                .text("kind", job.kind().name())
                .text("receiptNumber", receiptNumber)
                .number("attempts", job.attempts());
        if (errorCode != null) {
            details.text("errorCode", errorCode);
        }
        audit.record(event, job.id(), receiptNumber, details.build(), clientRequestId, null);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private PrintJobView view(TenantId tenant, PrintJobRef job) {
        return new PrintJobView(job.id(), job.registerId(), job.kind(), job.state(), job.attempts(),
                job.lastErrorCode(), job.receiptId(), job.orderId(),
                new CashCollector(job.requestedBy(), displayName(tenant, job.requestedBy())), job.createdAt(),
                job.updatedAt());
    }

    /**
     * The display name of the member who asked for the document, read now. A member who no longer exists reads as
     * no name rather than failing a job that was already queued.
     */
    private String displayName(TenantId tenant, UUID staffId) {
        return jdbc.sql("select display_name from staff_users where restaurant_id = :tenant and id = :id")
                .param("tenant", tenant.value())
                .param("id", staffId)
                .query(String.class)
                .optional()
                .orElse("");
    }

    /** A queued job, and whether this request is the one that queued it. */
    public record Queued(PrintJobView job, boolean created) {
    }
}
