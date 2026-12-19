package ph.quickdish.api.catalog;

import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.catalog.CatalogViews.ProductImageView;
import ph.quickdish.api.catalog.InvalidImageException.Reason;
import ph.quickdish.api.common.storage.ObjectStorage;
import ph.quickdish.api.common.storage.ObjectStorageException;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * Product image upload, and release of images that are replaced or whose product is deleted.
 *
 * <p>Upload trusts nothing from the client except the bytes: the declared content type must be one of the three
 * allowed types and agree with what the bytes really are, the file must pass {@link ImageInspector}, and the
 * client's file name is never read. The object key is built only from the authenticated restaurant and a fresh
 * random id. The database row is written first, then the object; if the store fails the transaction rolls back, and
 * if the transaction rolls back after the object was written, the object is removed again.
 *
 * <p>Release deletes the row and, only after the surrounding transaction commits, the object. A failed object
 * deletion is logged and leaves an orphan object; it can never break the business operation or reach another
 * restaurant's objects, because the key is read from this restaurant's own row and checked against its prefix.
 */
@Service
public class ProductImageService {
    /** Largest accepted file: 5 MiB, measured after the multipart framing is removed. */
    public static final long MAX_BYTES = 5L * 1024 * 1024;

    private static final Logger LOG = LoggerFactory.getLogger(ProductImageService.class);
    private static final String PUBLIC_URL_PREFIX = "/api/public/v1/product-images/";

    private final ProductImageRepository images;
    private final ObjectStorage storage;
    private final ProductImageQuota quota;
    private final ObjectDeletionQueue deletions;
    private final AuditTrail audit;

    ProductImageService(ProductImageRepository images, ObjectStorage storage, ProductImageQuota quota,
            ObjectDeletionQueue deletions, AuditTrail audit) {
        this.images = images;
        this.storage = storage;
        this.quota = quota;
        this.deletions = deletions;
        this.audit = audit;
    }

    /** The application URL of an image: opaque, free of storage details, stable for the image's life. */
    public static String urlFor(UUID imageId) {
        return PUBLIC_URL_PREFIX + imageId;
    }

    /**
     * Validates and stores an image for the authenticated restaurant.
     *
     * @param declaredContentType the content type the client sent with the file part (may be null)
     * @param content             the file bytes
     * @throws ApiProblemException    400 empty or damaged image, 413 too large, 415 unsupported or mismatched type
     * @throws ResponseStatusException 503 when the object store is unavailable
     */
    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @Transactional
    public ProductImageView upload(String declaredContentType, byte[] content) {
        TenantId tenant = TenantContext.requireTenantId();
        if (content.length == 0) {
            throw CatalogRules.invalid("The file is empty.");
        }
        if (content.length > MAX_BYTES) {
            throw new ApiProblemException(HttpStatus.PAYLOAD_TOO_LARGE, "The image must be at most 5 MiB.");
        }
        ImageType declared = ImageType.forContentType(declaredContentType).orElseThrow(() ->
                unsupported("The file must be sent as image/jpeg, image/png or image/webp."));
        InspectedImage inspected = inspect(content);
        if (inspected.type() != declared) {
            throw unsupported("The declared content type does not match the file.");
        }
        quota.requireCapacity(tenant.value(), content.length);

        ProductImage image = images.saveAndFlush(ProductImage.create(tenant, inspected.type(), content.length));
        String key = image.getObjectKey();
        try {
            storage.put(key, content, inspected.type().contentType());
        } catch (ObjectStorageException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Image storage is unavailable", e);
        }
        deleteObjectIfRolledBack(key);
        audit.record(AuditEvent.MENU_IMAGE_UPLOADED, image.getId(), null,
                AuditDetails.of(AuditEvent.MENU_IMAGE_UPLOADED)
                        .text("contentType", image.getContentType())
                        .number("byteSize", image.getSizeBytes())
                        .build());
        return new ProductImageView(image.getId(), urlFor(image.getId()), image.getContentType(),
                image.getSizeBytes(), inspected.width(), inspected.height());
    }

    /**
     * Opens one of the given restaurant's images for a public, scene-resolved request. The restaurant is the
     * tenant the caller already resolved from a table's scene token; the row is looked up by id and that restaurant
     * together, so another restaurant's image looks exactly like a missing one. The content type is the one stored
     * when the image was validated, never one reported by the object store. The caller must close the content.
     *
     * @return the image, or empty when this restaurant has no such image or its object is gone
     * @throws ResponseStatusException 503 when the object store is unavailable
     */
    @PreAuthorize("permitAll()")
    public Optional<PublicImage> openPublic(TenantId tenant, UUID imageId) {
        ProductImage image = images.findByIdAndRestaurantId(imageId, tenant.value()).orElse(null);
        if (image == null) {
            return Optional.empty();
        }
        String key = image.getObjectKey();
        if (!key.startsWith(ProductImage.keyPrefixFor(tenant))) {
            throw new IllegalStateException("Stored object key is outside the restaurant prefix");
        }
        try {
            return storage.open(key)
                    .map(content -> new PublicImage(image.getContentType(), image.getSizeBytes(), content));
        } catch (ObjectStorageException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Image storage is unavailable", e);
        }
    }

    /**
     * Whether this restaurant uploaded the image. An unknown image and another restaurant's image are both false,
     * so a caller learns nothing about images it does not own. Used by features outside the catalog that need to
     * attach one of a restaurant's own images, such as its logo.
     */
    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @Transactional(readOnly = true)
    public boolean isOwnedBy(TenantId tenant, UUID imageId) {
        return imageId != null && images.findByIdAndRestaurantId(imageId, tenant.value()).isPresent();
    }

    /**
     * Confirms the image was uploaded by this restaurant.
     *
     * @throws ApiProblemException 400 when it does not exist for this restaurant (a foreign id looks the same)
     */
    void requireOwned(TenantId tenant, UUID imageId) {
        if (images.findByIdAndRestaurantId(imageId, tenant.value()).isEmpty()) {
            throw CatalogRules.invalid("imageId does not refer to an image uploaded by this restaurant.");
        }
    }

    /**
     * Deletes this restaurant's image row now and its object after the current transaction commits. Does nothing
     * when the image does not exist for this restaurant. The caller must already have detached the image from any
     * product.
     */
    void release(TenantId tenant, UUID imageId) {
        ProductImage image = images.findByIdAndRestaurantId(imageId, tenant.value()).orElse(null);
        if (image == null) {
            return;
        }
        String key = image.getObjectKey();
        if (!key.startsWith(ProductImage.keyPrefixFor(tenant))) {
            throw new IllegalStateException("Stored object key is outside the restaurant prefix");
        }
        deletions.enqueue(tenant.value(), imageId, key);
        images.deleteByIdAndRestaurantId(imageId, tenant.value());
        afterCommit(() -> deletions.processNow(key));
    }

    private static InspectedImage inspect(byte[] content) {
        try {
            return ImageInspector.inspect(content);
        } catch (InvalidImageException e) {
            if (e.reason() == Reason.UNSUPPORTED_FORMAT) {
                throw unsupported(e.getMessage());
            }
            throw CatalogRules.invalid(e.getMessage());
        }
    }

    private static ApiProblemException unsupported(String message) {
        return new ApiProblemException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, message);
    }

    private void deleteObjectIfRolledBack(String key) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    deleteQuietly(key, null);
                }
            }
        });
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private void deleteQuietly(String key, UUID imageId) {
        try {
            storage.delete(key);
        } catch (RuntimeException e) {
            // The row is already gone, so the object is unreachable; leave it for a clean-up rather than fail.
            LOG.warn("Could not delete an orphaned product image object imageId={} reason={}", imageId,
                    e.getClass().getSimpleName());
        }
    }
}
