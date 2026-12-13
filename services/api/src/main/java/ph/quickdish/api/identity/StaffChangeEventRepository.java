package ph.quickdish.api.identity;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped, append-only access to the staff change log. It exposes a save and a read and nothing else: a
 * record that can be updated or deleted is a record that can disagree with what happened, which is the one thing
 * this table exists to prevent.
 */
public interface StaffChangeEventRepository extends Repository<StaffChangeEvent, UUID> {

    StaffChangeEvent save(StaffChangeEvent event);

    /** The restaurant's most recent access changes, newest first. Read by an operator through the runbook's SQL. */
    List<StaffChangeEvent> findByRestaurantIdOrderByCreatedAtDesc(UUID restaurantId, Pageable pageable);
}
