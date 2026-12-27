package app.configuration;

import app.repository.dao.ConfigRepository;
import app.repository.models.entity.Config;
import app.repository.models.entity.Schedule;
import app.service.cache.CacheService;
import app.service.excel.ExcelService;
import app.service.persistence.SchedulePersistenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "ACADEMY_TEST_S3", matches = "loopback")
class S3LocalIntegrationTest {
    @Test void roundTrip() throws Exception {
        var endpoint = URI.create(System.getenv("S3_ENDPOINT"));
        assertEquals("127.0.0.1", endpoint.getHost());
        assertEquals("schedule-test", System.getenv("S3_BUCKET"));
        var s3 = new S3Storage();
        try (var client = s3.s3Client(endpoint, "us-east-1", System.getenv("S3_ACCESS_KEY"),
                System.getenv("S3_SECRET_KEY"), true)) {
            var bucket = s3.s3Bucket(client, "schedule-test");
            var directory = new PublicTeacherDirectory();
            var json = new ObjectMapper();
            var sync = new S3PortfolioSync(bucket, directory, json, "https://example.org/schedule");
            sync.refresh();
            var folder = Path.of(System.getenv("ACADEMY_TEST_PORTFOLIOS"));
            var rows = json.readTree(Files.readAllBytes(folder.resolve("directory.json")));
            int photos = 0;
            for (var row : rows) {
                long id = row.get("id").asLong();
                if (!row.path("published").asBoolean()) continue;
                var profile = directory.lookup(id, row.get("label").asText());
                assertNotNull(profile);
                if (!row.hasNonNull("photo")) continue;
                String key = row.get("photo").asText();
                assertArrayEquals(Files.readAllBytes(folder.resolve(key + ".jpg")), directory.photo(id, key).bytes());
                photos++;
            }
            System.out.println("S3 verified " + rows.size() + " profiles including " + photos + " photos");
            assertTrue(photos > 0);
            var report = json.readTree(folder.resolve("report.json").toFile());
            for (var previous : report) {
                if (!"photo".equals(previous.path("status").asText())) continue;
                long id = previous.get("id").asLong();
                String label = previous.get("label").asText();
                var source = URI.create(previous.get("source").asText());
                String name = directory.lookup(id, label).fullName();
                assertNotNull(sync.previousPhoto(id, label, name, source));
                assertNull(sync.previousPhoto(id, label + "x", name, source));
                assertNull(sync.previousPhoto(id, label, name + "x", source));
                assertNull(sync.previousPhoto(id, label, name, URI.create("https://imsit.ru/other.pdf")));
                break;
            }
            var first = rows.get(0);
            var original = directory.lookup(first.get("id").asLong(), first.get("label").asText());
            sync.refresh();
            assertSame(original, directory.lookup(first.get("id").asLong(), first.get("label").asText()));
            put(bucket, "teacher-portfolio/directory.json", "broken");
            sync.refresh();
            assertSame(original, directory.lookup(first.get("id").asLong(), first.get("label").asText()));
            client.removeObject(RemoveObjectArgs.builder().bucket(bucket.name())
                    .object("teacher-portfolio/directory.json").build());
            sync.refresh();
            assertNull(directory.lookup(first.get("id").asLong(), first.get("label").asText()));
            put(bucket, "teacher-portfolio/directory.json", rows.toString());
            sync.refresh();
            assertNotNull(directory.lookup(first.get("id").asLong(), first.get("label").asText()));
            put(bucket, "teacher-portfolio/directory.json", "[]");
            sync.refresh();
            assertNull(directory.lookup(first.get("id").asLong(), first.get("label").asText()));

            put(bucket, "other/old.xlsx", "ignored");
            put(bucket, "schedule/daily/~$lock.xls", "ignored");
            String key = "schedule/daily/ОФО 1 курс тест.xlsx";
            put(bucket, key, "first");
            assertEquals(List.of(key), bucket.workbooks().stream().map(i -> i.objectName()).toList());
            var excel = mock(ExcelService.class);
            var persistence = mock(SchedulePersistenceService.class);
            var config = mock(ConfigRepository.class);
            var cache = mock(CacheService.class);
            var tx = mock(TransactionTemplate.class);
            doAnswer(inv -> {
                inv.<Consumer<org.springframework.transaction.TransactionStatus>>getArgument(0).accept(null);
                return null;
            }).when(tx).executeWithoutResult(any());
            var last = new AtomicReference<Config>();
            when(config.findAllByKey(anyString())).thenAnswer(inv -> Optional.ofNullable(last.get()));
            doAnswer(inv -> {
                var marker = new Config();
                marker.setValue(inv.getArgument(1));
                last.set(marker);
                return null;
            }).when(persistence).setConfig(anyString(), anyString());
            var lessons = List.of(new Schedule());
            when(excel.parseWorkbook(eq("ОФО 1 курс тест.xlsx"), any())).thenReturn(lessons);
            var jobs = new S3WorkbookSync(bucket, excel, persistence, config, cache, tx);
            jobs.refresh();
            jobs.refresh();
            verify(persistence, times(1)).persistSchedule(lessons);
            put(bucket, key, "second");
            jobs.refresh();
            verify(persistence, times(2)).persistSchedule(lessons);
        }
    }

    private void put(S3Storage.Bucket bucket, String key, String value) throws Exception {
        var bytes = value.getBytes(StandardCharsets.UTF_8);
        bucket.client().putObject(PutObjectArgs.builder().bucket(bucket.name()).object(key)
                .stream(new ByteArrayInputStream(bytes), bytes.length, -1).build());
    }
}
