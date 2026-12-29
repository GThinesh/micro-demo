package com.microdemo.notifications.events;

import com.microdemo.notifications.service.NotificationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Consumes fines.events into the notification inbox. */
@Component
public class FineEventConsumer extends AbstractKafkaEventConsumer<NotificationEvent> {

    private final FineEventSchema schema;
    private final SchemaRegistryClient registry;
    private final NotificationService notificationService;

    public FineEventConsumer(
            @Value("${notifications.events.kafka-bootstrap-servers}") String bootstrapServers,
            @Value("${notifications.events.fines-topic}") String topic,
            @Value("${notifications.events.fines-group-id}") String groupId,
            @Value("${notifications.events.consumer-enabled:true}") boolean enabled,
            @Value("${notifications.events.poll-interval-ms:500}") long pollIntervalMs,
            FineEventSchema schema,
            SchemaRegistryClient registry,
            NotificationService notificationService) {
        super(bootstrapServers, topic, groupId, "notifications-fines-consumer",
                enabled, pollIntervalMs, "notifications-fines-consumer");
        this.schema = schema;
        this.registry = registry;
        this.notificationService = notificationService;
    }

    @Override
    protected NotificationEvent decode(byte[] value) {
        return schema.decode(value, registry::fetchSchema);
    }

    @Override
    protected void handle(NotificationEvent event) {
        notificationService.handleEvent(event);
    }
}
