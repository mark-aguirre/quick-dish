package ph.quickdish.api.identity;

import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.identity.StaffDirectoryRequests.InviteRequest;
import ph.quickdish.api.identity.StaffDirectoryRequests.RolesRequest;
import ph.quickdish.api.identity.StaffDirectoryViews.StaffMemberPageView;
import ph.quickdish.api.identity.StaffDirectoryViews.StaffMemberView;

/**
 * HTTP transport for a restaurant's own team. Restaurant administrators (ADMIN) only: a cook has no action to
 * take on this list, and showing it to them would publish every colleague's email address to the least-privileged
 * role. The restaurant comes from the access token alone; nothing in a request can select another one.
 *
 * <p>No response is cached, because every payload carries staff email addresses.
 */
@RestController
@RequestMapping("/api/staff/v1/staff")
// Writing access is the owner's alone, and it is the class default so a method added later fails closed. Reading
// the team is the shift lead's too, which the two read methods below say for themselves.
@PreAuthorize("hasAuthority('PERM_STAFF_WRITE')")
class StaffDirectoryController {

    private final StaffDirectoryService staff;

    StaffDirectoryController(StaffDirectoryService staff) {
        this.staff = staff;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('PERM_STAFF_READ')")
    ResponseEntity<StaffMemberPageView> list(@RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return noStore(staff.list(page, size));
    }

    @GetMapping("/{staffId}")
    @PreAuthorize("hasAuthority('PERM_STAFF_READ')")
    ResponseEntity<StaffMemberView> get(@PathVariable UUID staffId) {
        return noStore(staff.get(staffId));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<StaffMemberView> invite(@Valid @RequestBody InviteRequest request) {
        StaffMemberView member = staff.invite(request);
        return ResponseEntity.created(URI.create("/api/staff/v1/staff/" + member.id()))
                .cacheControl(CacheControl.noStore())
                .body(member);
    }

    @PostMapping("/{staffId}/invitation")
    ResponseEntity<StaffMemberView> resendInvitation(@PathVariable UUID staffId) {
        return noStore(staff.resendInvitation(staffId));
    }

    @PutMapping(path = "/{staffId}/roles", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<StaffMemberView> setRoles(@PathVariable UUID staffId, @Valid @RequestBody RolesRequest request) {
        return noStore(staff.setRoles(staffId, request.roles()));
    }

    @PostMapping("/{staffId}/deactivate")
    ResponseEntity<StaffMemberView> deactivate(@PathVariable UUID staffId) {
        return noStore(staff.deactivate(staffId));
    }

    @PostMapping("/{staffId}/reactivate")
    ResponseEntity<StaffMemberView> reactivate(@PathVariable UUID staffId) {
        return noStore(staff.reactivate(staffId));
    }

    @PostMapping("/{staffId}/password-reset")
    ResponseEntity<StaffMemberView> sendPasswordReset(@PathVariable UUID staffId) {
        return noStore(staff.sendPasswordReset(staffId));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
