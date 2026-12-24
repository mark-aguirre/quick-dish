package ph.quickdish.api.shift;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.ordering.CanonicalUuidDeserializer;
import ph.quickdish.api.shift.ShiftRequests.SaveRegisterCommand;
import ph.quickdish.api.shift.ShiftViews.RegisterListView;
import ph.quickdish.api.shift.ShiftViews.RegisterView;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * The restaurant's named drawers. Transport only: the restaurant comes from the verified access token, and one
 * operation covers adding, renaming and retiring, told apart by whether the body names a register.
 *
 * <p>Nothing here is cached: the chooser has to see a drawer that was added or retired a moment ago.
 */
@RestController
@RequestMapping("/api/staff/v1/registers")
class StaffRegisterController {

    private final RegisterService registers;

    StaffRegisterController(RegisterService registers) {
        this.registers = registers;
    }

    @GetMapping
    ResponseEntity<RegisterListView> listRegisters() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(registers.list());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RegisterView> saveRegister(@RequestBody SaveRegisterBody body) {
        RegisterService.Saved saved = registers.save(body.toCommand());
        return ResponseEntity.status(saved.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(saved.register());
    }

    /** A drawer's name, and the id of the one being changed when this is not an addition. */
    record SaveRegisterBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID registerId, String name,
            Boolean active) {

        SaveRegisterCommand toCommand() {
            return new SaveRegisterCommand(clientRequestId, registerId, name, active);
        }
    }
}
