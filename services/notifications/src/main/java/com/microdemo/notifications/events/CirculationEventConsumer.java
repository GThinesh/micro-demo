package com.microdemo.notifications.events;

import com.microdemo.notifications.service.NotificationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Consumes circulation.events into the notification inbox. */
@Component
public class CirculationEventConsumer extends AbstractKafkaEventConsumer<NotificationEvent> {

    private final CirculationEventSchema schema;
    private final SchemaRegistryClient registry;
    private final NotificationService notificationService;

    public CirculationEventConsumer(
            @Value("${notifications.events.kafka-bootstrap-servers}") String bootstrapServers,
            @Value("${notifications.events.circulation-topic}") String topic,
            @Value("${notifications.events.circulation-group-id}") String groupId,
            @Value("${notifications.events.consumer-enabled:true}") boolean enabled,
            @Value("${notifications.events.poll-interval-ms:500}") long pollIntervalMs,
            CirculationEventSchema schema,
            SchemaRegistryClient registry,
            NotificationService notificationService) {
        super(bootstrapServers, topic, groupId, "notifications-circulation-consumer",
                enabled, pollIntervalMs, "notifications-circulation-consumer");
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
