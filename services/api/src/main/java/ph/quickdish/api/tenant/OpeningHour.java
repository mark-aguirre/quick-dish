package ph.quickdish.api.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.data.domain.Persistable;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One published opening window of one restaurant: a weekday and two minute-of-day marks in local Asia/Manila clock
 * time. Hours are informational; they never stop ordering (the pause switch does).
 */
@Entity
@Table(name = "restaurant_opening_hours")
class OpeningHour implements TenantScoped, Persistable<UUID> {

    @Id
    private UUID id;

    @Transient
    private boolean newRow = true;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "day_of_week", nullable = false)
    private short dayOfWeek;

    @Column(name = "opens_minute", nullable = false)
    private short opensMinute;

    @Column(name = "closes_minute", nullable = false)
    private short closesMinute;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected OpeningHour() {
    }

    static OpeningHour create(TenantId tenant, OpeningHours.Window window) {
        OpeningHour hour = new OpeningHour();
        hour.id = UUID.randomUUID();
        hour.restaurantId = Objects.requireNonNull(tenant, "tenant").value();
        hour.dayOfWeek = (short) window.dayOfWeek();
        hour.opensMinute = (short) window.opensMinute();
        hour.closesMinute = (short) window.closesMinute();
        return hour;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    @PostPersist
    @PostLoad
    void markPersisted() {
        newRow = false;
    }

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return newRow;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    OpeningHours.Window window() {
        return new OpeningHours.Window(dayOfWeek, opensMinute, closesMinute);
    }
}
