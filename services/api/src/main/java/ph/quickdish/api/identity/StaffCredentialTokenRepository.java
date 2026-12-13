package ph.quickdish.api.identity;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Tenant-scoped access to invitation and password-reset links. Like refresh tokens there is deliberately no
 * lookup by digest alone: a digest is only ever searched together with the restaurant id resolved from the
 * request's restaurant slug, so a link cannot be matched, consumed or revoked across tenants. Marker
 * {@link Repository}, so no unscoped findById/findAll/deleteById is inherited.
 */
public interface StaffCredentialTokenRepository extends Repository<StaffCredentialToken, UUID> {

    StaffCredentialToken save(StaffCredentialToken token);

    /**
     * Finds a link of the restaurant and locks its row until the transaction ends, so two simultaneous uses of
     * one link are serialized and the second sees the first one's {@code consumedAt}.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<StaffCredentialToken> findByRestaurantIdAndTokenHashAndPurpose(
            UUID restaurantId, byte[] tokenHash, StaffCredentialPurpose purpose);

    /** Revokes every live link of one member for one purpose; returns how many. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StaffCredentialToken t set t.revokedAt = :now "
            + "where t.restaurantId = :restaurantId and t.userId = :userId and t.purpose = :purpose "
            + "and t.consumedAt is null and t.revokedAt is null")
    int revokeLiveByRestaurantIdAndUserId(@Param("restaurantId") UUID restaurantId, @Param("userId") UUID userId,
            @Param("purpose") StaffCredentialPurpose purpose, @Param("now") Instant now);

    /** Revokes every live link of one member, whatever its purpose; used when access is removed. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StaffCredentialToken t set t.revokedAt = :now "
            + "where t.restaurantId = :restaurantId and t.userId = :userId "
            + "and t.consumedAt is null and t.revokedAt is null")
    int revokeAllLiveByRestaurantIdAndUserId(
            @Param("restaurantId") UUID restaurantId, @Param("userId") UUID userId, @Param("now") Instant now);

    /**
     * When each of these members' live invitations expires, for the {@code inviteExpiresAt} column of the staff
     * list. One query for the whole page, so the list is not N+1.
     */
    @Query("select t.userId, t.expiresAt from StaffCredentialToken t "
            + "where t.restaurantId = :restaurantId and t.userId in :userIds and t.purpose = :purpose "
            + "and t.consumedAt is null and t.revokedAt is null and t.expiresAt > :now")
    List<Object[]> findLiveExpiryByRestaurantIdAndUserIds(@Param("restaurantId") UUID restaurantId,
            @Param("userIds") Collection<UUID> userIds, @Param("purpose") StaffCredentialPurpose purpose,
            @Param("now") Instant now);

    /**
     * How many links of this purpose were created for one member since {@code since}. This is the per-account
     * mailbox cap an attacker cannot dodge by changing their client address.
     */
    @Query("select count(t) from StaffCredentialToken t where t.restaurantId = :restaurantId "
            + "and t.userId = :userId and t.purpose = :purpose and t.createdAt >= :since")
    long countRecentByRestaurantIdAndUserId(@Param("restaurantId") UUID restaurantId, @Param("userId") UUID userId,
            @Param("purpose") StaffCredentialPurpose purpose, @Param("since") Instant since);
}
