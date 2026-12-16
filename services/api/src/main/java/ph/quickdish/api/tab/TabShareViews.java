package ph.quickdish.api.tab;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.ordering.PublicOrderView;

/**
 * Turns stored shares into the shape both the diner's app and the staff console read. It is one class so the two
 * copies of a share can never state different amounts: the staff view is built from the diner's.
 *
 * <p>The two discount figures a share reports are the <em>selected</em> candidate's, which is why a diner sees
 * which of the two they were given and never both. A claim is reported without the holder's name on every route
 * this class serves; the name is read only through the staff receipt.
 */
@Component
class TabShareViews {

    private final TabShareRepository shares;
    private final StatutoryDiscountService claims;

    TabShareViews(TabShareRepository shares, StatutoryDiscountService claims) {
        this.shares = shares;
        this.claims = claims;
    }

    /** The plan as the diners see it, with every share priced. */
    @Transactional(readOnly = true)
    TabViews.Split split(TenantId tenant, TabSplit split) {
        List<TabViews.Share> priced = new ArrayList<>();
        shares.findByRestaurantIdAndSplitIdOrderByShareIndexAsc(tenant.value(), split.getId())
                .forEach(share -> priced.add(share(tenant, share)));
        return new TabViews.Split(split.getId(), split.getMode(), split.getShareCount(),
                split.getAmountDueCentavos(), List.copyOf(priced));
    }

    /** One share as the diners see it. */
    @Transactional(readOnly = true)
    TabViews.Share share(TenantId tenant, TabShare share) {
        return new TabViews.Share(share.getId(), share.getShareIndex(), share.getLabel(), share.getStatus(),
                share.getPayableCentavos(), share.getMerchantDiscountCentavos(),
                statutoryDiscountCentavos(tenant, share), share.getServiceChargeCentavos(),
                share.getAmountDueCentavos(), share.getStatus() == TabShareStatus.PAID,
                claimOf(tenant, share.getId()));
    }

    /**
     * The claim this share made, or null. It carries the type, the state and the masked identifier only: a tab
     * token is a bearer capability, so the public copy withholds what the staff receipt shows.
     */
    @Transactional(readOnly = true)
    PublicOrderView.StatutoryClaim claimOf(TenantId tenant, UUID shareId) {
        return claims.findForShare(tenant, shareId)
                .map(claim -> new PublicOrderView.StatutoryClaim(claim.type().name(), claim.status().name(),
                        claim.idReferenceMasked(), claim.rejectionReason()))
                .orElse(null);
    }

    /**
     * The Senior or PWD benefit this share was given, which is zero unless its claim actually priced it. It is
     * read from the share's own calculation rather than recomputed, so the figure the diner sees is the figure
     * they were charged under.
     */
    private long statutoryDiscountCentavos(TenantId tenant, TabShare share) {
        if (share.getClaimId() == null) {
            return 0;
        }
        return claims.findForShare(tenant, share.getId())
                .map(claim -> claim.calculation().discountCentavos())
                .orElse(0L);
    }
}
