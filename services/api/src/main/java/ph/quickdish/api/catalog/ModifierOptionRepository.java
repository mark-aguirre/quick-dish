package ph.quickdish.api.catalog;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to modifier options; every query takes the restaurant id and ignores soft-deleted rows. */
interface ModifierOptionRepository extends Repository<ModifierOption, UUID> {
    ModifierOption save(ModifierOption option);

    List<ModifierOption> findByRestaurantIdAndGroupIdInAndDeletedAtIsNull(UUID restaurantId,
            Collection<UUID> groupIds);
}