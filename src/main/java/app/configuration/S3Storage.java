package app.configuration;

import io.minio.GetObjectArgs;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.StatObjectArgs;
import io.minio.PutObjectArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.Item;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.Map;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "schedule.s3.enabled", havingValue = "true")
public class S3Storage {
    @Bean
    MinioClient s3Client(@Value("${S3_ENDPOINT:https://s3.ru1.storage.beget.cloud}") URI endpoint,
                         @Value("${S3_REGION:ru1}") String region,
                         @Value("${S3_ACCESS_KEY}") String accessKey,
                         @Value("${S3_SECRET_KEY}") String secretKey,
                         @Value("${schedule.s3.local:false}") boolean local) {
        if (endpoint.getHost() == null || !("https".equals(endpoint.getScheme())
                || local && "http".equals(endpoint.getScheme()))
                || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null
                || !endpoint.getPath().matches("/?") || region.isBlank() || accessKey.isBlank() || secretKey.isBlank()) {
            throw new IllegalArgumentException("Check the S3 endpoint, region and credentials");
        }
        var client = MinioClient.builder().endpoint(endpoint.toString()).region(region)
                .credentials(accessKey, secretKey).build();
        client.setTimeout(4000, 10000, 15000);
        return client;
    }

    @Bean
    Bucket s3Bucket(MinioClient client, @Value("${S3_BUCKET}") String name) {
        if (name.isBlank() || name.contains("/")) throw new IllegalArgumentException("Missing or invalid S3 bucket");
        return new Bucket(client, name);
    }

    record Bucket(MinioClient client, String name) {
        String etag(String key) throws Exception {
            return client.statObject(StatObjectArgs.builder().bucket(name).object(key).build()).etag();
        }

        byte[] read(String key, String etag, int limit) throws IOException {
            var request = GetObjectArgs.builder().bucket(name).object(key);
            if (etag != null) request.matchETag(etag);
            try (var stream = client.getObject(request.build())) {
                byte[] data = stream.readNBytes(limit + 1);
                if (data.length > limit) throw new IOException("S3 object exceeds size limit");
                return data;
            } catch (Exception e) {
                throw new IOException("Cannot read S3 object", e);
            }
        }

        String putVerified(String key, byte[] data, String contentType) throws Exception {
            var put = PutObjectArgs.builder().bucket(name).object(key)
                    .contentType(contentType).stream(new ByteArrayInputStream(data), data.length, -1);
            if (contentType.equals("image/jpeg")) {
                String sha = key.substring(key.lastIndexOf('/') + 1, key.length() - 4);
                try {
                    var stat = client.statObject(StatObjectArgs.builder().bucket(name).object(key).build());
                    if (stat.size() == data.length && sha.equals(stat.userMetadata().get("sha256"))) return stat.etag();
                } catch (ErrorResponseException e) {
                    if (e.response().code() != 404) throw e;
                }
                put.userMetadata(Map.of("sha256", sha));
            }
            var write = client.putObject(put.build());
            if (!Arrays.equals(data, read(key, write.etag(), data.length))) throw new IOException("S3 read-back mismatch");
            return write.etag();
        }

        List<Item> workbooks() throws Exception {
            List<Item> list = new ArrayList<>();
            var request = ListObjectsArgs.builder().bucket(name).prefix("schedule/").recursive(true).build();
            for (var result : client.listObjects(request)) {
                var item = result.get();
                String key = item.objectName();
                String file = key.substring(key.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                if (!item.isDir() && !file.startsWith("~$") && (file.endsWith(".xls") || file.endsWith(".xlsx"))) {
                    list.add(item);
                }
            }
            list.sort(Comparator.comparing(Item::lastModified).thenComparing(Item::objectName));
            return list;
        }
    }
}
