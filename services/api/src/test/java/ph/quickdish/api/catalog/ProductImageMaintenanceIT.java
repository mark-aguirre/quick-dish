package ph.quickdish.api.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.storage.ObjectStorage;
import ph.quickdish.api.common.storage.ObjectStorageException;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "quickdish.credential.master-key=1:MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "quickdish.security.jwt.secret=YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXpBQkNERUY=",
        "quickdish.customer-base-url=http://localhost:3000",
        "quickdish.payment.environment=TEST",
        "quickdish.payment.webhook.scheduling=false",
        "quickdish.storage.access-key=test-access",
        "quickdish.storage.secret-key=test-secret",
        "spring.task.scheduling.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
class ProductImageMaintenanceIT {
    private static final Instant NOW = Instant.parse("2030-01-01T00:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @MockitoBean
    private ObjectStorage storage;

    @BeforeEach
    void resetDatabase() {
        jdbc.execute("truncate table object_deletion_jobs, restaurants cascade");
        reset(storage);
    }

    @Test
    void serializesQuotaByTenantDuringConcurrentUploads() throws Exception {
        UUID tenantA = restaurant("quota-a");
        UUID tenantB = restaurant("quota-b");
        ProductImageQuota quota = new ProductImageQuota(jdbc, 1, 10);
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            List<Future<Boolean>> attempts = List.of(
                    executor.submit(() -> attemptUpload(transactions, quota, tenantA, ready, start)),
                    executor.submit(() -> attemptUpload(transactions, quota, tenantA, ready, start)));
            ready.await();
            start.countDown();

            assertThat(attempts).extracting(Future::get).containsExactlyInAnyOrder(true, false);
        }

        transactions.executeWithoutResult(status -> {
            quota.requireCapacity(tenantB, 5);
            image(tenantB, UUID.randomUUID(), 5, NOW.minus(Duration.ofHours(1)));
        });
        assertThat(imageCount(tenantA)).isEqualTo(1);
        assertThat(imageCount(tenantB)).isEqualTo(1);
    }

    @Test
    void sweepsOnlyStaleUnattachedImagesAndRetriesDurableDeletionInBoundedBatches() {
        UUID tenantA = restaurant("cleanup-a");
        UUID tenantB = restaurant("cleanup-b");
        UUID staleA = UUID.randomUUID();
        UUID staleB = UUID.randomUUID();
        UUID attached = UUID.randomUUID();
        UUID fresh = UUID.randomUUID();
        image(tenantA, staleA, 2, NOW.minus(Duration.ofHours(72)));
        image(tenantB, staleB, 2, NOW.minus(Duration.ofHours(48)));
        image(tenantA, attached, 2, NOW.minus(Duration.ofHours(96)));
        image(tenantB, fresh, 2, NOW.minus(Duration.ofHours(1)));
        attachImage(tenantA, attached);

        ProductImageMaintenanceJob sweep = new ProductImageMaintenanceJob(
                jdbc, Clock.fixed(NOW, ZoneOffset.UTC), 1, Duration.ofHours(24));

        assertThat(sweep.sweepOnce()).isEqualTo(1);
        assertThat(sweep.sweepOnce()).isEqualTo(1);
        assertThat(sweep.sweepOnce()).isZero();
        assertThat(imageIds()).containsExactlyInAnyOrder(attached, fresh);
        assertThat(jdbc.queryForObject("select count(*) from object_deletion_jobs", Integer.class)).isEqualTo(2);

        String keyA = key(tenantA, staleA);
        String keyB = key(tenantB, staleB);
        doThrow(new ObjectStorageException("temporary", new IllegalStateException()))
                .doNothing().when(storage).delete(keyA);
        ObjectDeletionQueue firstPass = new ObjectDeletionQueue(
                jdbc, storage, Clock.fixed(NOW, ZoneOffset.UTC), 1);

        assertThat(firstPass.runOnce()).isEqualTo(1);
        assertThat(firstPass.runOnce()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from object_deletion_jobs", Integer.class)).isEqualTo(1);

        ObjectDeletionQueue retry = new ObjectDeletionQueue(
                jdbc, storage, Clock.fixed(NOW.plus(Duration.ofHours(2)), ZoneOffset.UTC), 1);
        assertThat(retry.runOnce()).isEqualTo(1);
        assertThat(retry.runOnce()).isZero();
        assertThat(jdbc.queryForObject("select count(*) from object_deletion_jobs", Integer.class)).isZero();
        verify(storage).delete(keyB);
        verify(storage, org.mockito.Mockito.times(2)).delete(keyA);
    }

    @Test
    void anImageARestaurantUsesAsItsLogoSurvivesTheSweepUntilTheLogoIsCleared() {
        UUID tenant = restaurant("logo-a");
        UUID logo = UUID.randomUUID();
        UUID unattached = UUID.randomUUID();
        image(tenant, logo, 2, NOW.minus(Duration.ofHours(72)));
        image(tenant, unattached, 2, NOW.minus(Duration.ofHours(72)));
        jdbc.update("update restaurants set logo_image_id = ? where id = ?", logo, tenant);
        ProductImageMaintenanceJob sweep = new ProductImageMaintenanceJob(
                jdbc, Clock.fixed(NOW, ZoneOffset.UTC), 10, Duration.ofHours(24));

        assertThat(sweep.sweepOnce()).as("only the image nothing refers to").isEqualTo(1);
        assertThat(imageIds()).containsExactly(logo);

        jdbc.update("update restaurants set logo_image_id = null where id = ?", tenant);

        assertThat(sweep.sweepOnce()).as("a released logo is collectable like any other upload").isEqualTo(1);
        assertThat(imageIds()).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from object_deletion_jobs", Integer.class)).isEqualTo(2);
    }

    private boolean attemptUpload(TransactionTemplate transactions, ProductImageQuota quota, UUID tenant,
            CountDownLatch ready, CountDownLatch start) throws InterruptedException {
        ready.countDown();
        start.await();
        try {
            transactions.executeWithoutResult(status -> {
                quota.requireCapacity(tenant, 5);
                image(tenant, UUID.randomUUID(), 5, NOW);
            });
            return true;
        } catch (ImageQuotaExceededException expected) {
            return false;
        }
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants(id,slug,name) values(?,?,?)", id, slug, slug);
        return id;
    }

    private void image(UUID tenant, UUID id, long bytes, Instant createdAt) {
        jdbc.update("""
                insert into product_images(id,restaurant_id,object_key,content_type,size_bytes,created_at)
                values(?,?,?,'image/png',?,?)
                """, id, tenant, key(tenant, id), bytes, java.time.OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
    }

    private void attachImage(UUID tenant, UUID imageId) {
        UUID categoryId = UUID.randomUUID();
        jdbc.update("insert into categories(id,restaurant_id,name,display_position) values(?,?,?,1)",
                categoryId, tenant, "Attached");
        jdbc.update("""
                insert into products(id,restaurant_id,category_id,name,price_centavos,display_position,image_id)
                values(?,?,?,?,100,1,?)
                """, UUID.randomUUID(), tenant, categoryId, "Attached product", imageId);
    }

    private int imageCount(UUID tenant) {
        return jdbc.queryForObject("select count(*) from product_images where restaurant_id=?", Integer.class, tenant);
    }

    private List<UUID> imageIds() {
        return jdbc.queryForList("select id from product_images order by id", UUID.class);
    }

    private static String key(UUID tenant, UUID imageId) {
        return "restaurants/%s/products/%s.png".formatted(tenant, imageId);
    }
}
