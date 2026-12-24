package ph.quickdish.api.printing;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The queue of documents a register's printer has been asked for, and what came back. It is the only type this
 * feature publishes to the rest of the application: the receipt side enqueues a job after recording its print, the
 * kitchen side enqueues a ticket, and the browser reports what the device did.
 *
 * <p>Every method runs inside the caller's transaction, which {@link Propagation#MANDATORY} enforces, so a job can
 * never outlive the print record or the sale it belongs to. Each write reads the caller's request key first, so a
 * double-tapped Print replays the job it already queued instead of queueing a second document.
 */
@Service
public class PrintJobStore {

    private static final Logger LOG = LoggerFactory.getLogger(PrintJobStore.class);

    /** One attempt, as the rest of the application reads it. */
    public record PrintJobRef(UUID id, UUID registerId, PrintJobKind kind, PrintJobState state, int attempts,
            String lastErrorCode, UUID receiptId, UUID orderId, UUID requestedBy, Instant createdAt,
            Instant updatedAt) {
    }

    private final PrintJobRepository jobs;

    PrintJobStore(PrintJobRepository jobs) {
        this.jobs = jobs;
    }

    /**
     * Queues one receipt for a register's printer, or replays the job this request key already queued. A register
     * with no paired receipt printer still gets a job: the document is printable once a device returns, which is
     * the difference between offline and failed.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 409 request-key-reused} when the key already
     *         queued a different document
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PrintJobRef enqueueReceipt(TenantId tenant, UUID registerId, UUID receiptId, UUID requestedBy,
            UUID clientRequestId, Instant now) {
        Objects.requireNonNull(receiptId, "receiptId");
        Optional<PrintJob> replay = replay(tenant, clientRequestId);
        if (replay.isPresent()) {
            return replayed(replay.get(), receiptId, replay.get().getReceiptId());
        }
        PrintJob job = jobs.saveAndFlush(PrintJob.forReceipt(tenant, requireRegister(registerId), receiptId,
                requireActor(requestedBy), requireKey(clientRequestId), now));
        LOG.info("Print job queued kind={}", job.getKind());
        return refOf(job);
    }

    /** Queues one kitchen ticket, or replays the job this request key already queued. */
    @Transactional(propagation = Propagation.MANDATORY)
    public PrintJobRef enqueueKitchenTicket(TenantId tenant, UUID registerId, UUID orderId, UUID requestedBy,
            UUID clientRequestId, Instant now) {
        Objects.requireNonNull(orderId, "orderId");
        Optional<PrintJob> replay = replay(tenant, clientRequestId);
        if (replay.isPresent()) {
            return replayed(replay.get(), orderId, replay.get().getOrderId());
        }
        PrintJob job = jobs.saveAndFlush(PrintJob.forOrder(tenant, requireRegister(registerId), orderId,
                requireActor(requestedBy), requireKey(clientRequestId), now));
        LOG.info("Print job queued kind={}", job.getKind());
        return refOf(job);
    }

    /**
     * Records what the printer did and raises the attempt count. A job that already printed is refused rather
     * than reported on again, so an attempt count can never be inflated by a repeated report.
     *
     * @param errorCode a stable code, required for {@link PrintJobState#FAILED} and refused otherwise
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such job,
     *         {@code 409 print-job-settled} when it already printed, {@code 400 print-result-invalid} when the
     *         state and the code disagree
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PrintJobRef report(TenantId tenant, UUID jobId, PrintJobState state, String errorCode, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(state, "state");
        if (state == PrintJobState.QUEUED) {
            throw PrintRules.resultInvalid("A result is PRINTED, FAILED or OFFLINE.");
        }
        if ((state == PrintJobState.FAILED) != (errorCode != null && !errorCode.isBlank())) {
            throw PrintRules.resultInvalid("A failure names an error code, and nothing else carries one.");
        }
        PrintJob job = locked(tenant, jobId);
        if (job.getState().isSettled()) {
            LOG.info("Print result refused: the document already printed");
            throw PrintRules.jobSettled();
        }
        job.settle(state, errorCode, now);
        LOG.info("Print job reported state={} attempts={}", state, job.getAttempts());
        return refOf(jobs.saveAndFlush(job));
    }

    /**
     * Puts a failed or offline job back in the queue. It produces no new document and never marks a receipt as
     * reprinted a second time: the document is the one already recorded.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such job,
     *         {@code 409 print-job-settled} when it already printed
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PrintJobRef retry(TenantId tenant, UUID jobId, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(jobId, "jobId");
        PrintJob job = locked(tenant, jobId);
        if (job.getState().isSettled()) {
            LOG.info("Print retry refused: the document already printed");
            throw PrintRules.jobSettled();
        }
        job.requeue(now);
        return refOf(jobs.saveAndFlush(job));
    }

    /** Every attempt made on one receipt, newest first. A read: it takes no lock and writes nothing. */
    @Transactional(readOnly = true)
    public List<PrintJobRef> forReceipt(TenantId tenant, UUID receiptId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(receiptId, "receiptId");
        return jobs.findByRestaurantIdAndReceiptIdOrderByCreatedAtDesc(tenant.value(), receiptId).stream()
                .map(PrintJobStore::refOf)
                .toList();
    }

    /** Every attempt made on one order's kitchen tickets, newest first. */
    @Transactional(readOnly = true)
    public List<PrintJobRef> forOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return jobs.findByRestaurantIdAndOrderIdOrderByCreatedAtDesc(tenant.value(), orderId).stream()
                .map(PrintJobStore::refOf)
                .toList();
    }

    /** One job of this restaurant, or empty. */
    @Transactional(readOnly = true)
    public Optional<PrintJobRef> find(TenantId tenant, UUID jobId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(jobId, "jobId");
        return jobs.findByRestaurantIdAndId(tenant.value(), jobId).map(PrintJobStore::refOf);
    }

    /** How many documents this register is still waiting to print. */
    @Transactional(readOnly = true)
    public long queuedFor(TenantId tenant, UUID registerId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(registerId, "registerId");
        return jobs.countByRestaurantIdAndRegisterIdAndState(tenant.value(), registerId, PrintJobState.QUEUED);
    }

    private Optional<PrintJob> replay(TenantId tenant, UUID clientRequestId) {
        Objects.requireNonNull(tenant, "tenant");
        return jobs.findByRestaurantIdAndClientRequestId(tenant.value(), requireKey(clientRequestId));
    }

    private static PrintJobRef replayed(PrintJob job, UUID requestedSubject, UUID storedSubject) {
        if (!requestedSubject.equals(storedSubject)) {
            LOG.info("Print queue refused: the request key already queued another document");
            throw PrintRules.requestKeyReused();
        }
        LOG.debug("Print job queue replayed");
        return refOf(job);
    }

    private PrintJob locked(TenantId tenant, UUID jobId) {
        return jobs.lockByRestaurantIdAndId(tenant.value(), jobId).orElseThrow(PrintRules::notFound);
    }

    private static UUID requireRegister(UUID registerId) {
        return Objects.requireNonNull(registerId, "registerId");
    }

    private static UUID requireActor(UUID requestedBy) {
        return Objects.requireNonNull(requestedBy, "requestedBy");
    }

    private static UUID requireKey(UUID clientRequestId) {
        return Objects.requireNonNull(clientRequestId, "clientRequestId");
    }

    private static PrintJobRef refOf(PrintJob job) {
        return new PrintJobRef(job.getId(), job.getRegisterId(), job.getKind(), job.getState(), job.getAttempts(),
                job.getLastErrorCode(), job.getReceiptId(), job.getOrderId(), job.getRequestedBy(),
                job.getCreatedAt(), job.getUpdatedAt());
    }
}
