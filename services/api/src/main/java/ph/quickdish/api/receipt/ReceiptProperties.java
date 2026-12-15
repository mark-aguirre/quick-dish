package ph.quickdish.api.receipt;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the receipt sweep ({@code quickdish.receipts.*}). Every value has a safe default and is validated at
 * start-up, so a bad one stops the boot instead of failing the first pass.
 *
 * @param issueSweepEnabled whether paid orders nobody opened are issued a receipt, so no completed sale is left
 *        without one. Set false in tests that assert on-demand issue only
 * @param issueDelay how long after the payment settled the sweep may issue. The default of zero keeps the number
 *        close to the sale order, which the number does not otherwise follow: it is the issue order, and both
 *        times are printed
 * @param sweepInterval how often a pass runs
 * @param sweepBatchSize how many orders one pass issues for, which bounds its work
 */
@ConfigurationProperties("quickdish.receipts")
public record ReceiptProperties(
        @DefaultValue("true") boolean issueSweepEnabled,
        @DefaultValue("PT0S") Duration issueDelay,
        @DefaultValue("PT5M") Duration sweepInterval,
        @DefaultValue("200") int sweepBatchSize) {

    public ReceiptProperties {
        Objects.requireNonNull(issueDelay, "issueDelay");
        Objects.requireNonNull(sweepInterval, "sweepInterval");
        if (issueDelay.isNegative() || issueDelay.compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException("quickdish.receipts.issue-delay must be 0 to 24 hours");
        }
        if (sweepInterval.compareTo(Duration.ofSeconds(1)) < 0
                || sweepInterval.compareTo(Duration.ofHours(24)) > 0) {
            throw new IllegalArgumentException(
                    "quickdish.receipts.sweep-interval must be between 1 second and 24 hours");
        }
        if (sweepBatchSize < 1 || sweepBatchSize > 10_000) {
            throw new IllegalArgumentException("quickdish.receipts.sweep-batch-size must be 1-10000");
        }
    }
}
