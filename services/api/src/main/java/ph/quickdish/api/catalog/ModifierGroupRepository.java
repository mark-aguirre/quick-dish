package ph.quickdish.api.catalog;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to modifier groups; every query takes the restaurant id and ignores soft-deleted rows. */
interface ModifierGroupRepository extends Repository<ModifierGroup, UUID> {
    ModifierGroup save(ModifierGroup group);

    List<ModifierGroup> findByRestaurantIdAndProductIdInAndDeletedAtIsNull(UUID restaurantId,
            Collection<UUID> productIds);
}