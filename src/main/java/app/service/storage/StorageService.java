package app.service.storage;

import io.minio.*;
import io.minio.messages.EventType;
import io.minio.messages.Item;
import io.minio.messages.NotificationConfiguration;
import io.minio.messages.QueueConfiguration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.util.LinkedList;
import java.util.List;

@Slf4j
@Service
public class StorageService {

    private final MinioClient client;
    private final String bucket;

    @Autowired
    public StorageService(MinioClient client, @Value("${schedule.s3.enabled:false}") boolean s3Enabled,
                          @Value("${S3_BUCKET:schedule}") String bucket) {
        this.client = client;
        this.bucket = s3Enabled ? bucket : "schedule";
        if (!s3Enabled) setupWebhook();
    }

    public InputStream getObjectByName(String fileName) {
        try {
            return client.getObject(GetObjectArgs.builder()
                    .bucket(bucket).object(fileName).build());
        } catch (Exception e) {
            System.out.println("Exception occurred while downloading: " + e);
            return null;
        }
    }

    private void setupWebhook() {
        try {
            NotificationConfiguration notification = new NotificationConfiguration();

            // MinIO SQS (Simple Queue Service) query
            List<QueueConfiguration> queueConfigurationList = new LinkedList<>();
            QueueConfiguration queueConfiguration = new QueueConfiguration();
            queueConfiguration.setQueue("arn:minio:sqs::1:webhook");

            List<EventType> eventTypeList = new LinkedList<>();
            eventTypeList.add(EventType.OBJECT_CREATED_ANY);
            queueConfiguration.setEvents(eventTypeList);
            queueConfiguration.setPrefixRule("schedule");
            queueConfiguration.setSuffixRule("xlsx");

            queueConfigurationList.add(queueConfiguration);
            notification.setQueueConfigurationList(queueConfigurationList);

            client.setBucketNotification(
                SetBucketNotificationArgs.builder()
                    .bucket("schedule")
                    .config(notification)
                    .build()
            );
        }
        catch (Exception e) {
            log.error(e.toString());
        }

    }

}
