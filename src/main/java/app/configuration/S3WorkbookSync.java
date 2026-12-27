package app.configuration;

import app.repository.dao.ConfigRepository;
import app.service.cache.CacheService;
import app.service.excel.ExcelService;
import app.service.persistence.SchedulePersistenceService;
import io.minio.messages.Item;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;

/** Poll a dedicated inbox. No notification configuration or bucket admin privileges needed. */
@Slf4j
@Component
@ConditionalOnProperty(name = "schedule.s3.enabled", havingValue = "true")
public class S3WorkbookSync {
    private final S3Storage.Bucket bucket;
    private final ExcelService excel;
    private final SchedulePersistenceService persistence;
    private final ConfigRepository config;
    private final CacheService caches;
    private final TransactionTemplate transaction;
    private final AtomicBoolean running = new AtomicBoolean();

    S3WorkbookSync(S3Storage.Bucket bucket, ExcelService excel, SchedulePersistenceService persistence,
                   ConfigRepository config, CacheService caches, TransactionTemplate transaction) {
        this.bucket = bucket;
        this.excel = excel;
        this.persistence = persistence;
        this.config = config;
        this.caches = caches;
        this.transaction = transaction;
    }

    @Async("taskExecutor")
    @Scheduled(fixedDelayString = "${schedule.s3.workbook-delay:60000}")
    public void refresh() {
        if (!running.compareAndSet(false, true)) return;
        try {
            for (var item : bucket.workbooks()) {
                try {
                    importVersion(item);
                } catch (Exception e) {
                    log.warn("Schedule workbook import failed ({}), will retry", e.getClass().getSimpleName());
                }
            }
        } catch (Exception e) {
            log.warn("S3 workbook listing failed ({})", e.getClass().getSimpleName());
        } finally {
            running.set(false);
        }
    }

    void importVersion(Item item) throws Exception {
        String key = item.objectName();
        byte[] identity = (bucket.name() + "/" + key).getBytes(StandardCharsets.UTF_8);
        String marker = "workbook:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity));
        String revision = item.etag();
        if (config.findAllByKey(marker).filter(c -> revision.equals(c.getValue())).isPresent()) return;
        byte[] bytes = bucket.read(key, revision, 32 * 1024 * 1024);
        var lessons = excel.parseWorkbook(key.substring(key.lastIndexOf('/') + 1), new ByteArrayInputStream(bytes));
        if (lessons.isEmpty()) throw new IllegalArgumentException("Workbook contains no lessons");
        transaction.executeWithoutResult(status -> {
            persistence.persistSchedule(lessons);
            persistence.setConfig(marker, revision);
        });
        caches.clearAllCaches();
    }
}
