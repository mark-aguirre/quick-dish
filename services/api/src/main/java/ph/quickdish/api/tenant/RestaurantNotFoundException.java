package ph.quickdish.api.tenant;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/** No restaurant has the requested id. */
public class RestaurantNotFoundException extends ApiProblemException {

    public RestaurantNotFoundException() {
        super(HttpStatus.NOT_FOUND, "Restaurant not found.");
    }
}