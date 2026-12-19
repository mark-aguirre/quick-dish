package ph.quickdish.api.catalog;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.catalog.CatalogRequests.AvailabilityRequest;
import ph.quickdish.api.catalog.CatalogRequests.CategoryRequest;
import ph.quickdish.api.catalog.CatalogRequests.ProductRequest;
import ph.quickdish.api.catalog.CatalogRequests.RestockRequest;
import ph.quickdish.api.catalog.CatalogViews.CategoryView;
import ph.quickdish.api.catalog.CatalogViews.PageView;
import ph.quickdish.api.catalog.CatalogViews.ProductView;

/**
 * Staff catalog endpoints for the signed-in restaurant. Transport only: request validation, status
 * codes and the {@code Location} header. The restaurant is never read from the request; it comes from the
 * access token through {@link CatalogService}. Lists use fixed ordering (position, then creation time) and
 * {@code page}/{@code size} paging.
 *
 * <p>Reads need {@code CATALOG_READ}, edits {@code CATALOG_WRITE}, and the two availability actions
 * {@code CATALOG_AVAILABILITY_WRITE}, so the permission is per method rather than per class: the counter reads the
 * menu it sells from, and only the people who set prices may change one.
 */
@RestController
@RequestMapping("/api/staff/v1")
class StaffCatalogController {
    private static final String CATEGORIES = "/api/staff/v1/categories/";
    private static final String PRODUCTS = "/api/staff/v1/products/";

    private final CatalogService catalog;

    StaffCatalogController(CatalogService catalog) {
        this.catalog = catalog;
    }

    // ------------------------------------------------------------------------------------ categories

    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @GetMapping("/categories")
    PageView<CategoryView> listCategories(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "" + CatalogRules.DEFAULT_PAGE_SIZE) @Min(1)
            @Max(CatalogRules.MAX_PAGE_SIZE) int size) {
        return catalog.listCategories(page, size);
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @PostMapping("/categories")
    ResponseEntity<CategoryView> createCategory(@Valid @RequestBody CategoryRequest request) {
        CategoryView created = catalog.createCategory(request);
        return ResponseEntity.created(URI.create(CATEGORIES + created.id())).body(created);
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @GetMapping("/categories/{categoryId}")
    CategoryView getCategory(@PathVariable UUID categoryId) {
        return catalog.getCategory(categoryId);
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @PutMapping("/categories/{categoryId}")
    CategoryView updateCategory(@PathVariable UUID categoryId, @Valid @RequestBody CategoryRequest request) {
        return catalog.updateCategory(categoryId, request);
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @DeleteMapping("/categories/{categoryId}")
    ResponseEntity<Void> deleteCategory(@PathVariable UUID categoryId) {
        catalog.deleteCategory(categoryId);
        return ResponseEntity.noContent().build();
    }

    // -------------------------------------------------------------------------------------- products

    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @GetMapping("/products")
    PageView<ProductView> listProducts(
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "" + CatalogRules.DEFAULT_PAGE_SIZE) @Min(1)
            @Max(CatalogRules.MAX_PAGE_SIZE) int size) {
        return catalog.listProducts(categoryId, page, size);
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @PostMapping("/products")
    ResponseEntity<ProductView> createProduct(@Valid @RequestBody ProductRequest request) {
        ProductView created = catalog.createProduct(request);
        return ResponseEntity.created(URI.create(PRODUCTS + created.id())).body(created);
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @GetMapping("/products/{productId}")
    ProductView getProduct(@PathVariable UUID productId) {
        return catalog.getProduct(productId);
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @PutMapping("/products/{productId}")
    ProductView updateProduct(@PathVariable UUID productId, @Valid @RequestBody ProductRequest request) {
        return catalog.updateProduct(productId, request);
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @DeleteMapping("/products/{productId}")
    ResponseEntity<Void> deleteProduct(@PathVariable UUID productId) {
        catalog.deleteProduct(productId);
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_AVAILABILITY_WRITE')")
    @PatchMapping("/products/{productId}/availability")
    ProductView setProductAvailability(
            @PathVariable UUID productId, @Valid @RequestBody AvailabilityRequest request) {
        return catalog.setAvailability(productId, request.available());
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_AVAILABILITY_WRITE')")
    @PostMapping("/products/{productId}/restock")
    ProductView restockProduct(@PathVariable UUID productId, @Valid @RequestBody RestockRequest request) {
        return catalog.restock(productId, request.addQuantity());
    }
}
