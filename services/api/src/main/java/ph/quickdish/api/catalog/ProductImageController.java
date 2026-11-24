package ph.quickdish.api.catalog;

import java.io.IOException;
import java.io.UncheckedIOException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import ph.quickdish.api.catalog.CatalogViews.ProductImageView;

/**
 * Product image upload for restaurant administrators. Transport only: it reads the one {@code file} part and hands
 * the bytes and the declared content type to {@link ProductImageService}. The part's file name is never read. The
 * restaurant comes from the access token; extra form fields are ignored.
 */
@RestController
@RequestMapping("/api/staff/v1/product-images")
@PreAuthorize("hasRole('ADMIN')")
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

    /** Reads at most one byte more than the limit, so an oversized file is detected without buffering all of it. */
    private static byte[] read(MultipartFile file) {
        try {
            return file.getInputStream().readNBytes((int) ProductImageService.MAX_BYTES + 1);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the uploaded file", e);
        }
    }
}
