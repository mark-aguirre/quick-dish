package ph.quickdish.api.identity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import ph.quickdish.api.common.tenant.TenantContext;

/**
 * Tenant-scoped access to staff users. It extends the marker {@link Repository} so no unscoped
 * findById/findAll/deleteById is inherited. Every query takes the restaurant id explicitly, and
 * the {@code ...InCurrentTenant} defaults take it from {@link TenantContext}, failing when absent.
 */
public interface StaffUserRepository extends Repository<StaffUser, UUID> {

    StaffUser save(StaffUser user);

    Optional<StaffUser> findByIdAndRestaurantId(UUID id, UUID restaurantId);

    /** The email must already be normalized with {@link StaffUser#normalizeEmail(String)}. */
    Optional<StaffUser> findByRestaurantIdAndEmail(UUID restaurantId, String normalizedEmail);

    /** Whether the restaurant already has a member with this normalized email, whatever their status. */
    boolean existsByRestaurantIdAndEmail(UUID restaurantId, String normalizedEmail);

    /**
     * One page of the restaurant's team: people who can act or are about to (active and invited) first, then the
     * ones who cannot, each group by display name, so the list reads the way an owner thinks about it. The id is
     * the final tie-breaker, so paging is stable when two people share a name.
     *
     * <p>Native SQL because the order and the role test below both read the Postgres {@code text[]} column and the
     * status text directly, which is what the database actually indexes.
     */
    @Query(value = """
            select * from staff_users
            where restaurant_id = :restaurantId
            order by case when status = 'DEACTIVATED' then 1 else 0 end, lower(display_name), id
            limit :limit offset :offset
            """, nativeQuery = true)
    List<StaffUser> findPageByRestaurantId(
            @Param("restaurantId") UUID restaurantId, @Param("limit") int limit, @Param("offset") long offset);

    long countByRestaurantId(UUID restaurantId);

    /**
     * How many administrators of this restaurant can still sign in. Read inside the transaction that changes a
     * member, under the staff advisory lock, because "at least one active administrator" spans rows and no check
     * constraint can express it.
     */
    @Query(value = "select count(*) from staff_users where restaurant_id = :restaurantId "
            + "and status = 'ACTIVE' and 'ADMIN' = any(roles)", nativeQuery = true)
    long countActiveAdminsByRestaurantId(@Param("restaurantId") UUID restaurantId);

    default Optional<StaffUser> findByIdInCurrentTenant(UUID id) {
        return findByIdAndRestaurantId(id, TenantContext.requireTenantId().value());
    }
}
