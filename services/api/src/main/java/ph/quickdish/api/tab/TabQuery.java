package ph.quickdish.api.tab;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The one way another feature reads tab state. {@code payment} needs it to settle, expire, reconcile and refund a
 * share; {@code discount} and {@code receipt} need it to price and print one; {@code tenant} needs it to refuse an
 * ordering-mode change while a table is mid-dinner.
 *
 * <p>It exists because the module boundary rule forbids a cross-feature entity or repository, and correctly: it is
 * what stops the payment feature from writing tab rows. The write side ({@code markPaid}, {@code void},
 * {@code close}, {@code move}) is reached only through {@link TabPaymentRelease} and this feature's own services.
 *
 * <p>Every method takes the tenant and matches it together with the subject, so another restaurant's share is
 * simply not reachable.
 */
public interface TabQuery {

    /** One share's identity, status and money, or empty when this restaurant has no such share. */
    Optional<TabShareFacts> findShare(TenantId tenant, UUID shareId);

    /** The frozen allocation of one share, in plan order. Empty for a share this restaurant does not have. */
    List<TabShareLine> shareLines(TenantId tenant, UUID shareId);

    /**
     * The one share every named unit of this round belongs to, or empty when the units are spread over more than
     * one share or sit in a share that holds portions rather than whole units. It answers the question a line
     * refund turns on: on an even split one dish was paid for by every share, so refunding it would mean one
     * provider refund per share that must all succeed or all be unwound.
     */
    Optional<UUID> singleShareOf(TenantId tenant, UUID orderId, Collection<UUID> orderItemIds);

    /**
     * Whether any share that covers this round is already paid. Cancelling served, paid food has to move money,
     * and the path that moves money is the refund path, so the cancel route refuses and points at it.
     */
    boolean roundIsSettled(TenantId tenant, UUID orderId);

    /**
     * The table labels of this restaurant's tabs that are not closed, newest first and bounded. An empty list is
     * what lets the ordering mode change; a non-empty one is the sentence the refusal names.
     */
    List<String> liveTabTableLabels(TenantId tenant, int limit);
}
