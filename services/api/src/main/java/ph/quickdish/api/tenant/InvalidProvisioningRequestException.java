package ph.quickdish.api.tenant;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/** The operator's request failed validation. The message is safe to return and never contains secrets. */
public class InvalidProvisioningRequestException extends ApiProblemException {

    public InvalidProvisioningRequestException(String message) {
        super(HttpStatus.BAD_REQUEST, message);
    }
}