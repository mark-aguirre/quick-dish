package ph.quickdish.api.catalog;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to product images; every query takes the restaurant id. */
interface ProductImageRepository extends Repository<ProductImage, UUID> {
    ProductImage saveAndFlush(ProductImage image);

    Optional<ProductImage> findByIdAndRestaurantId(UUID id, UUID restaurantId);

    /** Removes the image row of this restaurant, if any. Returns how many rows were removed. */
    long deleteByIdAndRestaurantId(UUID id, UUID restaurantId);
}