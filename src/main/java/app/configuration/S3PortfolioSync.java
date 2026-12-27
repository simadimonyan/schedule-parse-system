package app.configuration;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.minio.errors.ErrorResponseException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Component
@ConditionalOnProperty(name = "schedule.s3.enabled", havingValue = "true")
public class S3PortfolioSync {
    private static final String PREFIX = "teacher-portfolio/";
    private static final String MANIFEST = PREFIX + "directory.json";
    private final S3Storage.Bucket bucket;
    private final PublicTeacherDirectory directory;
    private final ObjectMapper json;
    private final String base;
    private final AtomicBoolean running = new AtomicBoolean();
    private String revision;

    S3PortfolioSync(S3Storage.Bucket bucket, PublicTeacherDirectory directory, ObjectMapper json,
                    @Value("${schedule.portfolio.public-base:https://api.myimsit.ru/schedule}") String base) {
        this.bucket = bucket;
        this.directory = directory;
        this.json = json;
        this.base = base;
    }

    @Async("taskExecutor")
    @Scheduled(fixedDelayString = "${schedule.s3.portfolio-delay:300000}")
    public void refresh() {
        if (!running.compareAndSet(false, true)) return;
        try {
            refreshNow();
        } catch (Exception e) {
            log.warn("S3 portfolio refresh failed ({})", e.getClass().getSimpleName());
        } finally {
            running.set(false);
        }
    }

    // A manual import must wait for a scheduled read and surface failures to the job.
    public synchronized void refreshNow() throws Exception {
        String etag;
        try {
            etag = bucket.etag(MANIFEST);
        } catch (ErrorResponseException ex) {
            // Removing the manifest withdraws the import. Network errors leave it intact.
            if ("NoSuchKey".equals(ex.errorResponse().code())) {
                directory.replaceImport(Map.of());
                revision = null;
            }
            throw ex;
        }
        if (etag.equals(revision)) return;
        byte[] data = bucket.read(MANIFEST, etag, 2 * 1024 * 1024);
        var snapshot = ImportedTeacherPortfolios.read(json, data, base, this::photo);
        directory.replaceImport(snapshot);
        revision = etag;
        log.info("Loaded {} teacher profiles from S3", snapshot.size());
    }

    /** Reuse only the exact published asset. Never match on initials or filename alone. */
    public synchronized byte[] previousPhoto(long id, String label, String fullName, java.net.URI source) throws IOException {
        var profile = directory.lookup(id, label);
        if (source == null || profile == null || profile.photoUrl() == null || !fullName.equals(profile.fullName())) return null;
        String prefix = base.replaceFirst("/+$", "") + PublicTeacherDirectory.PHOTO_PATH + id + "/";
        String url = profile.photoUrl();
        if (!url.startsWith(prefix) || !url.endsWith(".jpg")) return null;
        String hash = url.substring(prefix.length(), url.length() - 4);
        var portrait = directory.photo(id, hash);
        if (portrait == null || !label.equals(portrait.label())) return null;
        var report = json.readTree(bucket.read(PREFIX + "report.json", null, 4 * 1024 * 1024));
        for (var row : report) {
            if (row.path("id").asLong() == id && label.equals(row.path("label").asText())
                    && "photo".equals(row.path("status").asText()) && source.toString().equals(row.path("source").asText()))
                return portrait.bytes();
        }
        return null;
    }

    /** Write immutable portraits first. The directory is the commit point for all readers. */
    public synchronized void publish(byte[] manifest, byte[] report, Map<String, byte[]> photos) throws Exception {
        if (manifest.length > 2 * 1024 * 1024 || report.length > 4 * 1024 * 1024 || photos.isEmpty())
            throw new IOException("Invalid portfolio snapshot");
        for (var item : photos.entrySet()) {
            if (item.getValue().length > ImportedTeacherPortfolios.MAX_PHOTO
                    || ImportedTeacherPortfolios.verifyPhoto(item.getKey(), item.getValue()) == null)
                throw new IOException("Invalid portfolio JPEG");
            bucket.putVerified(PREFIX + item.getKey() + ".jpg", item.getValue(), "image/jpeg");
        }
        var snapshot = ImportedTeacherPortfolios.read(json, manifest, base, this::photo);
        if (snapshot.isEmpty()) throw new IOException("Empty portfolio directory");
        bucket.putVerified(PREFIX + "report.json", report, "application/json");
        String etag = bucket.putVerified(MANIFEST, manifest, "application/json");
        directory.replaceImport(snapshot);
        revision = etag;
    }

    private byte[] photo(String hash) throws IOException {
        var data = bucket.read(PREFIX + hash + ".jpg", null, ImportedTeacherPortfolios.MAX_PHOTO);
        if (ImportedTeacherPortfolios.verifyPhoto(hash, data) == null) throw new IOException("Invalid S3 JPEG");
        return data;
    }
}
