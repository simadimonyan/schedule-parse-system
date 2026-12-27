package app.configuration;

import app.controller.webhook.WebhookController;
import app.service.storage.StorageService;
import io.minio.MinioClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class S3ConfigurationTest {
    @Test void remoteS3NeedsNoLocalServiceOrWebhook() {
        new ApplicationContextRunner().withUserConfiguration(S3Storage.class, StorageConfiguration.class,
                        StorageService.class, WebhookController.class)
                .withPropertyValues("schedule.s3.enabled=true", "S3_ENDPOINT=https://s3.example.org", "S3_BUCKET=schedule-test",
                        "S3_ACCESS_KEY=fixture", "S3_SECRET_KEY=fixture-secret")
                .run(context -> {
                    assertThat(context).hasSingleBean(MinioClient.class).hasSingleBean(StorageService.class)
                            .hasSingleBean(S3Storage.Bucket.class).doesNotHaveBean(WebhookController.class)
                            .doesNotHaveBean(StorageConfiguration.class);
                });
    }

    @Test void refusePlainHttpAndMissingCredentialsInProduction() {
        var config = new S3Storage();
        assertThrows(IllegalArgumentException.class, () -> config.s3Client(
                URI.create("http://example.org"), "ru1", "fixture", "fixture-secret", false));
        assertThrows(IllegalArgumentException.class, () -> config.s3Client(
                URI.create("https://example.org"), "ru1", "", "", false));
    }
}
