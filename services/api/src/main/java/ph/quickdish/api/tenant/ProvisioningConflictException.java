package ph.quickdish.api.tenant;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/** The request conflicts with existing state (taken slug, idempotency key reused for a different request). */
public class ProvisioningConflictException extends ApiProblemException {

    public ProvisioningConflictException(String message) {
        super(HttpStatus.CONFLICT, message);
    }
}