package ph.quickdish.api.common.mail;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ph.quickdish.api.common.observability.QuickDishMetrics;

/**
 * Delivery after the commit, off the request thread, with a bounded queue. The point of each case is an operator
 * outcome: an SMTP outage must not fail an API call, must not stop the next message, must not grow the heap, and
 * must be visible in a counter and one log line that carries no token.
 */
class EmailDispatcherTest {

    private static EmailMessage message(String recipient, EmailKind kind) {
        return new EmailMessage(recipient, "Subject for " + recipient, "Body with a link\n", "<p>Body</p>", kind);
    }

    /** Records what it was asked to send, and can be told to fail or to block. */
    private static final class StubSender implements EmailSender {
        private final ConcurrentLinkedQueue<EmailMessage> sent = new ConcurrentLinkedQueue<>();
        private final AtomicInteger failuresLeft = new AtomicInteger();
        private volatile CountDownLatch hold;

        @Override
        public void send(EmailMessage message) {
            CountDownLatch gate = hold;
            if (gate != null) {
                try {
                    gate.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            if (failuresLeft.getAndDecrement() > 0) {
                throw new EmailDeliveryException("SMTP delivery failed kind=%s to=%s"
                        .formatted(message.kind(), message.maskedRecipient()), new IllegalStateException("relay"));
            }
            sent.add(message);
        }
    }

    private static double counter(SimpleMeterRegistry registry, String name) {
        return registry.find(name).counters().stream().mapToDouble(io.micrometer.core.instrument.Counter::count)
                .sum();
    }

    @Test
    void aMessagePublishedWithoutATransactionIsStillDelivered() throws Exception {
        // The annotation is what makes this true in a running application: after the commit, and with
        // fallbackExecution so a publish outside a transaction is not silently dropped.
        Method listener = EmailDispatcher.class.getMethod("onEmailRequested", EmailRequestedEvent.class);
        TransactionalEventListener annotation = listener.getAnnotation(TransactionalEventListener.class);
        assertThat(annotation).isNotNull();
        assertThat(annotation.phase()).isEqualTo(TransactionPhase.AFTER_COMMIT);
        assertThat(annotation.fallbackExecution()).isTrue();

        StubSender sender = new StubSender();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        EmailDispatcher dispatcher = new EmailDispatcher(sender, new QuickDishMetrics(registry));
        try {
            dispatcher.onEmailRequested(new EmailRequestedEvent(message("ana@casa.test",
                    EmailKind.STAFF_INVITE)));

            waitUntil(() -> sender.sent.size() == 1);
            assertThat(sender.sent.peek().to()).isEqualTo("ana@casa.test");
            assertThat(counter(registry, "quickdish.email.sent")).isEqualTo(1);
            assertThat(counter(registry, "quickdish.email.failures")).isZero();
        } finally {
            dispatcher.shutdown();
        }
    }

    @Test
    void aSenderThatThrowsCountsOneFailureAndDoesNotStopTheNextMessage() throws Exception {
        StubSender sender = new StubSender();
        sender.failuresLeft.set(1);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        EmailDispatcher dispatcher = new EmailDispatcher(sender, new QuickDishMetrics(registry));
        try {
            dispatcher.onEmailRequested(new EmailRequestedEvent(message("first@casa.test",
                    EmailKind.STAFF_INVITE)));
            waitUntil(() -> counter(registry, "quickdish.email.failures") == 1);

            dispatcher.onEmailRequested(new EmailRequestedEvent(message("second@casa.test",
                    EmailKind.STAFF_PASSWORD_RESET)));

            waitUntil(() -> sender.sent.size() == 1);
            assertThat(sender.sent.peek().to()).isEqualTo("second@casa.test");
            assertThat(counter(registry, "quickdish.email.failures")).isEqualTo(1);
            assertThat(counter(registry, "quickdish.email.sent")).isEqualTo(1);
        } finally {
            dispatcher.shutdown();
        }
    }

    @Test
    void aFullQueueCountsARejectionRatherThanGrowingTheHeap() throws Exception {
        StubSender sender = new StubSender();
        CountDownLatch gate = new CountDownLatch(1);
        sender.hold = gate;
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        EmailDispatcher dispatcher = new EmailDispatcher(sender, new QuickDishMetrics(registry));
        try {
            // Both workers are blocked in send, so everything else piles up in the bounded queue.
            int offered = 0;
            while (counter(registry, "quickdish.email.rejected") == 0 && offered < 1_000) {
                dispatcher.onEmailRequested(new EmailRequestedEvent(message("queue@casa.test",
                        EmailKind.STAFF_INVITE)));
                offered++;
            }

            assertThat(counter(registry, "quickdish.email.rejected"))
                    .as("the queue is bounded, so a stalled mail server is shed and counted").isEqualTo(1);
            assertThat(offered).as("the whole queue was honoured first").isGreaterThan(100);
            assertThat(dispatcher.queued()).as("an operator can see the backlog").isPositive();
        } finally {
            gate.countDown();
            sender.hold = null;
            dispatcher.shutdown();
        }
    }

    @Test
    void shutdownDrainsWhatWasAlreadyQueuedAndStopsTheWorkers() throws Exception {
        StubSender sender = new StubSender();
        CountDownLatch gate = new CountDownLatch(1);
        sender.hold = gate;
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        EmailDispatcher dispatcher = new EmailDispatcher(sender, new QuickDishMetrics(registry));
        for (String recipient : List.of("a@casa.test", "b@casa.test", "c@casa.test", "d@casa.test")) {
            dispatcher.onEmailRequested(new EmailRequestedEvent(message(recipient, EmailKind.STAFF_INVITE)));
        }
        sender.hold = null;
        gate.countDown();

        dispatcher.shutdown();

        assertThat(sender.sent).as("nothing accepted is dropped on the way out").hasSize(4);
        assertThat(dispatcher.queued()).isZero();
        dispatcher.onEmailRequested(new EmailRequestedEvent(message("late@casa.test", EmailKind.STAFF_INVITE)));
        assertThat(counter(registry, "quickdish.email.rejected"))
                .as("a message published after shutdown is counted, never silently lost").isEqualTo(1);
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("The dispatcher did not reach the expected state within ten seconds");
    }
}
