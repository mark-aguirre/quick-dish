package ph.quickdish.api.catalog;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import ph.quickdish.api.catalog.CatalogViews.ProductImageView;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * Product image upload for restaurant administrators. Transport only: it reads the one {@code file} part and hands
 * the bytes and the declared content type to {@link ProductImageService}. The part's file name is never read. The
 * restaurant comes from the access token; extra form fields are ignored.
 */
@RestController
@RequestMapping("/api/staff/v1/product-images")
@PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
class ProductImageController {
    private final ProductImageService images;

    ProductImageController(ProductImageService images) {
        this.images = images;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<ProductImageView> upload(@RequestPart("file") MultipartFile file) {
        ProductImageView created = images.upload(file.getContentType(), read(file));
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(created);
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @GetMapping("/{imageId}")
    ResponseEntity<InputStreamResource> image(@PathVariable String imageId) {
        PublicImage image = parse(imageId)
                .flatMap(id -> images.openPublic(TenantContext.requireTenantId(), id))
                .orElseThrow(ProductImageController::notFound);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(image.contentType()))
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=31536000, immutable")
                .header("X-Content-Type-Options", "nosniff")
                .body(new InputStreamResource(image.content()));
    }

    private static Optional<UUID> parse(String imageId) {
        try {
            return Optional.of(UUID.fromString(imageId));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "The requested image was not found.");
    }

    /** Reads at most one byte more than the limit, so an oversized file is detected without buffering all of it. */
    private static byte[] read(MultipartFile file) {
        try {
            return file.getInputStream().readNBytes((int) ProductImageService.MAX_BYTES + 1);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the uploaded file", e);
        }
    }
}
