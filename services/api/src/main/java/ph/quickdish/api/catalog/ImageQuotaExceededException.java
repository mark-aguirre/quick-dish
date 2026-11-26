package ph.quickdish.api.catalog;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/** The restaurant has reached its configured product-image storage allowance. */
final class ImageQuotaExceededException extends ApiProblemException {
    ImageQuotaExceededException() {
        super(HttpStatus.CONFLICT, "The restaurant product-image storage quota has been reached.");
    }
}
