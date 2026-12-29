package com.microdemo.members.events;

import com.microdemo.members.domain.Member;
import com.microdemo.members.domain.MemberStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Component
public class OutboxWriter {

    private final OutboxRepository repository;
    private final RequestMetadata metadata;
    private final ObjectMapper json;
    private final Clock clock;
    private final String topic;

    public OutboxWriter(OutboxRepository repository, RequestMetadata metadata, ObjectMapper json,
                        Clock clock, @Value("${members.events.topic}") String topic) {
        this.repository = repository;
        this.metadata = metadata;
        this.json = json;
        this.clock = clock;
        this.topic = topic;
    }

    /**
     * Records a member lifecycle event. The payload deliberately carries no PII:
     * only identifiers, display name and status transition.
     */
    public void recordMemberEvent(String eventType, Member member, MemberStatus previousStatus) {
        ObjectNode payload = json.createObjectNode();
        payload.put("eventType", eventType);
        payload.put("memberId", member.getId().toString());
        payload.put("username", member.getUsername());
        payload.put("displayName", member.getDisplayName());
        payload.put("status", member.getStatus().name());
        if (previousStatus != null) {
            payload.put("previousStatus", previousStatus.name());
        }
        insert(eventType, "member", member.getId(), payload);
    }

    private void insert(String eventType, String aggregateType, UUID aggregateId, ObjectNode payload) {
        Instant now = clock.instant();
        repository.insert(new OutboxEvent(
                UUID.randomUUID(),
                topic,
                eventType,
                aggregateType,
                aggregateId,
                json.writeValueAsString(payload),
                now,
                metadata.actor(),
                metadata.correlationId(),
                metadata.traceparent(),
                MemberEventSchema.SCHEMA_VERSION,
                0,
                null,
                null));
    }
}
