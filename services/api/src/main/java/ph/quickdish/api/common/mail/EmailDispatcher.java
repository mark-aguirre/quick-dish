package ph.quickdish.api.common.mail;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ph.quickdish.api.common.observability.QuickDishMetrics;

/**
 * Delivers the messages a feature asked for, after the transaction that asked committed.
 *
 * <p><b>Why after commit.</b> A mail about a row that was rolled back is a lie, and an invitation that was never
 * stored must not arrive. {@code fallbackExecution} keeps a message published outside a transaction working.
 *
 * <p><b>Why asynchronously.</b> The member is created either way, so the right outcome of an SMTP outage is "the
 * person is listed as invited, resend the mail", not "the request failed, now guess whether the row exists".
 * Waiting for SMTP inside the request would also hold a request thread for the whole send timeout and couple the
 * Staff screen to a third party. A delivery failure therefore never reaches the caller: it is one {@code ERROR}
 * line naming the kind and the masked recipient, plus a counter, and the administrator can resend with one click.
 *
 * <p>The queue is bounded, so a mail server that stops answering cannot grow the heap: the oldest work drains and
 * further messages are counted as rejected rather than queued forever.
 */
@Component
public class EmailDispatcher {

    private static final Logger LOG = LoggerFactory.getLogger(EmailDispatcher.class);
    private static final int QUEUE_CAPACITY = 200;
    private static final int WORKERS = 2;
    private static final long SHUTDOWN_WAIT_SECONDS = 10;

    private final EmailSender sender;
    private final QuickDishMetrics metrics;
    private final BlockingQueue<EmailMessage> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final ExecutorService workers =
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("quickdish-mail-", 0).factory());
    private volatile boolean running = true;

    EmailDispatcher(EmailSender sender, QuickDishMetrics metrics) {
        this.sender = sender;
        this.metrics = metrics;
        for (int worker = 0; worker < WORKERS; worker++) {
            workers.execute(this::drain);
        }
    }

    /** Queues a committed message. Never throws: the change it announces is already stored. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onEmailRequested(EmailRequestedEvent event) {
        EmailMessage message = event.message();
        if (!running || !queue.offer(message)) {
            metrics.emailRejected();
            LOG.error("Email dropped because the delivery queue is full kind={} to={}",
                    message.kind(), message.maskedRecipient());
        }
    }

    /** How many messages are waiting. Lets an operator see a backlog without reading a mail server. */
    public int queued() {
        return queue.size();
    }

    private void drain() {
        while (running || !queue.isEmpty()) {
            EmailMessage message;
            try {
                message = queue.poll(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (message != null) {
                deliver(message);
            }
        }
    }

    private void deliver(EmailMessage message) {
        try {
            sender.send(message);
            metrics.emailSent(message.kind().name());
            LOG.info("Email sent kind={} to={}", message.kind(), message.maskedRecipient());
        } catch (RuntimeException e) {
            metrics.emailFailed(message.kind().name());
            // No body, no subject, no token: only what an operator needs to find the member and resend.
            LOG.error("Email delivery failed kind={} to={} cause={}", message.kind(), message.maskedRecipient(),
                    e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void shutdown() {
        running = false;
        workers.shutdown();
        try {
            if (!workers.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException e) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
