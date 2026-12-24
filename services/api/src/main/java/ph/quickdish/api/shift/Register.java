package ph.quickdish.api.shift;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One named drawer of a restaurant. It is not a device: the terminal, the printer and the person are attached to it
 * elsewhere, and what this row carries is the name a report, a shift and a Z-read attribute money to.
 *
 * <p>A register is retired rather than deleted, because a retired drawer still names the shifts, payments and
 * Z-reads it took and deleting it would orphan them. Its name stays reserved for the same reason: reusing it would
 * make two different drawers read as one.
 */
@Entity
@Table(name = "registers")
class Register implements TenantScoped {

    /** The name every restaurant's first drawer is given, by V41's backfill and by the default resolution. */
    static final String DEFAULT_NAME = "Main register";

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(nullable = false, length = 60)
    private String name;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Register() {
    }

    static Register create(TenantId tenant, String name, Instant now) {
        Register register = new Register();
        register.id = UUID.randomUUID();
        register.restaurantId = tenant.value();
        register.name = name;
        register.active = true;
        register.createdAt = now;
        return register;
    }

    void rename(String name) {
        this.name = name;
    }

    void retire() {
        this.active = false;
    }

    void restore() {
        this.active = true;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    String getName() {
        return name;
    }

    boolean isActive() {
        return active;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
