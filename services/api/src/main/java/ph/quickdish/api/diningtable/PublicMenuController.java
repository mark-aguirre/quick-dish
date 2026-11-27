package ph.quickdish.api.diningtable;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.ServletWebRequest;
import ph.quickdish.api.catalog.PublicImage;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.common.web.PublicRateLimitFilter;

/**
 * The two unauthenticated customer routes behind a table's QR code. Everything starts from the {@code scene} path
 * value, which {@link SceneTokenService} turns into a tenant; nothing else in the request can choose a restaurant.
 *
 * <p>Every way a lookup can fail (malformed or unknown scene, expired, replaced, table or restaurant switched off,
 * unknown or foreign image, image object gone) answers the same {@code 404} problem, so a caller learns nothing about
 * which part was wrong. A failed <em>scene</em> lookup is reported to {@link PublicRateLimitFilter}, which throttles
 * repeated failures per client address and per token. The scene value is never logged.
 */
@RestController
@RequestMapping("/api/public/v1/tables/{scene}")
class PublicMenuController {

    private static final String NOT_FOUND_DETAIL = "The requested resource was not found.";
    private static final String IMMUTABLE_IMAGE_CACHE = "public,max-age=31536000,immutable";

    private final SceneTokenService scenes;
    private final PublicMenuService menus;

    PublicMenuController(SceneTokenService scenes, PublicMenuService menus) {
        this.scenes = scenes;
        this.menus = menus;
    }

    @GetMapping("/menu")
    ResponseEntity<?> menu(@PathVariable String scene, HttpServletRequest request,
            HttpServletResponse response) {
        Optional<TableResolution> active = scenes.resolve(scene);
        if (active.isEmpty()) {
            Optional<TableResolution> disabled = scenes.resolveDisabled(scene);
            if (disabled.isPresent()) {
                PublicRateLimitFilter.recordSceneResolved(request);
                TableResolution context = disabled.get();
                return ResponseEntity.status(423).cacheControl(org.springframework.http.CacheControl.noStore())
                        .header("X-QuickDish-Table-Label", encodedLabel(context.tableLabel()))
                        .header("X-QuickDish-Chair-Label", encodedLabel(context.chairLabel()))
                        .body(PublicOrderingUnavailableView.of(context));
            }
        }
        TableResolution table = active.orElseGet(() -> missing(request));
        PublicRateLimitFilter.recordSceneResolved(request);
        PublicMenuService.PublicMenu menu = menus.menu(table, scene);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        if (new ServletWebRequest(request, response).checkNotModified(menu.etag())) {
            return null; // 304: checkNotModified already wrote the status and the ETag
        }
        return ResponseEntity.ok().body(menu.view());
    }

    @GetMapping("/product-images/{imageId}")
    ResponseEntity<InputStreamResource> image(@PathVariable String scene, @PathVariable String imageId,
            HttpServletRequest request) {
        TableResolution table = resolve(scene, request);
        // No Content-Length: the stored size is database metadata that can disagree with the object actually read,
        // and a wrong length corrupts the response. The body streams chunked, so a mismatch cannot malform it.
        PublicImage image = parse(imageId).flatMap(id -> menus.image(table, id)).orElseThrow(
                PublicMenuController::notFound);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(image.contentType()))
                .header(HttpHeaders.CACHE_CONTROL, IMMUTABLE_IMAGE_CACHE)
                .header("X-Content-Type-Options", "nosniff")
                .body(new InputStreamResource(image.content()));
    }

    private TableResolution missing(HttpServletRequest request) {
        PublicRateLimitFilter.recordSceneFailure(request);
        throw notFound();
    }

    private TableResolution resolve(String scene, HttpServletRequest request) {
        Optional<TableResolution> table = scenes.resolve(scene);
        if (table.isEmpty()) {
            PublicRateLimitFilter.recordSceneFailure(request);
            throw notFound();
        }
        PublicRateLimitFilter.recordSceneResolved(request);
        return table.get();
    }

    private static String encodedLabel(String label) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(label.getBytes(StandardCharsets.UTF_8));
    }

    private static Optional<UUID> parse(String imageId) {
        try {
            return Optional.of(UUID.fromString(imageId));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** The one 404 of this controller. Its text must not vary with the reason. */
    private static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL);
    }
}
