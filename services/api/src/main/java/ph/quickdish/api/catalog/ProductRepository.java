package ph.quickdish.api.catalog;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to products; every query takes the restaurant id and ignores soft-deleted rows. */
interface ProductRepository extends Repository<Product, UUID> {
    Product save(Product product);

    Product saveAndFlush(Product product);

    Optional<Product> findByIdAndRestaurantIdAndDeletedAtIsNull(UUID id, UUID restaurantId);

    Page<Product> findByRestaurantIdAndDeletedAtIsNull(UUID restaurantId, Pageable pageable);

    Page<Product> findByRestaurantIdAndCategoryIdAndDeletedAtIsNull(UUID restaurantId, UUID categoryId,
            Pageable pageable);

    boolean existsByRestaurantIdAndCategoryIdAndDeletedAtIsNull(UUID restaurantId, UUID categoryId);

    List<Product> findByRestaurantIdAndAvailableTrueAndDeletedAtIsNull(UUID restaurantId, Sort sort);

    /** The available, live products among the given ids; used to price an order. */
    List<Product> findByRestaurantIdAndIdInAndAvailableTrueAndDeletedAtIsNull(UUID restaurantId, Collection<UUID> ids);

    /** The live products of the restaurant that override to the station; used when that station is removed. */
    List<Product> findByRestaurantIdAndStationIdAndDeletedAtIsNull(UUID restaurantId, UUID stationId);

    /** Whether any product of the restaurant uses the image (a soft-deleted product never keeps one). */
    boolean existsByRestaurantIdAndImageId(UUID restaurantId, UUID imageId);
}