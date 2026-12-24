package ph.quickdish.api.printing;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to the printers paired to a register. There is no delete: a printer is retired, because a
 * job already queued names the drawer it was paired to.
 */
interface RegisterPrinterRepository extends Repository<RegisterPrinter, UUID> {

    RegisterPrinter saveAndFlush(RegisterPrinter printer);

    Optional<RegisterPrinter> findByRestaurantIdAndId(UUID restaurantId, UUID id);

    /** One register's printers, retired ones included, as the settings screen lists them. */
    List<RegisterPrinter> findByRestaurantIdAndRegisterIdOrderByRoleAscDeviceLabelAsc(UUID restaurantId,
            UUID registerId);

    /** How many printers one restaurant holds, which bounds a pairing screen that is being typed into. */
    long countByRestaurantId(UUID restaurantId);
}
