package com.microdemo.notifications.service;

import com.microdemo.notifications.api.ApiException;
import com.microdemo.notifications.api.MemberNotificationsResponse;
import com.microdemo.notifications.api.NotificationResponse;
import com.microdemo.notifications.api.ReadAllResponse;
import com.microdemo.notifications.config.JwtRoles;
import com.microdemo.notifications.domain.EmailStatus;
import com.microdemo.notifications.domain.NotificationContent;
import com.microdemo.notifications.domain.NotificationRecord;
import com.microdemo.notifications.events.NotificationEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * Inbox application service: consumes domain events idempotently, maps them to
 * notifications, records the inbox row and sends the email through Mailpit
 * using the member's contact email resolved from Members over the mesh.
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private static final int MAX_ERROR_LENGTH = 500;

    private final NotificationRepository repository;
    private final NotificationRenderer renderer;
    private final TransactionTemplate transactions;
    private final MembersClient members;
    private final NotificationMailer mailer;
    private final Clock clock;

    public NotificationService(NotificationRepository repository, NotificationRenderer renderer,
                               TransactionTemplate transactions, MembersClient members,
                               NotificationMailer mailer, Clock clock) {
        this.repository = repository;
        this.renderer = renderer;
        this.transactions = transactions;
        this.members = members;
        this.mailer = mailer;
        this.clock = clock;
    }

    /**
     * Handles one delivered domain event. Duplicate deliveries of the same
     * eventId are ignored via processed_event and the unique source_event_id
     * constraint, so they produce exactly one inbox row and one email.
     */
    public void handleEvent(NotificationEvent event) {
        if (event == null || event.eventId() == null || event.eventId().isBlank()) {
            log.warn("Ignoring notification event without an eventId");
            return;
        }
        NotificationContent content = renderer.render(event);
        UUID memberId = parseUuid(event.memberId());
        if (content == null || memberId == null) {
            log.debug("Ignoring event {} of type {} without a supported mapping or memberId",
                    event.eventId(), event.eventType());
            return;
        }
        NotificationRecord created = transactions.execute(status -> {
            Instant now = now();
            if (!repository.markProcessed(event.eventId(), event.eventType(), now)) {
                return null;
            }
            NotificationRecord record = new NotificationRecord(
                    UUID.randomUUID(),
                    memberId,
                    event.eventType(),
                    content.title(),
                    content.body(),
                    event.eventId(),
                    EmailStatus.PENDING,
                    0,
                    null,
                    now,
                    null);
            repository.insert(record);
            return record;
        });
        if (created == null) {
            log.info("Duplicate delivery of event {} ignored", event.eventId());
            return;
        }
        deliverEmail(created);
    }

    public MemberNotificationsResponse getMemberNotifications(Jwt jwt) {
        MembersClient.MemberIdentity member = resolveMember(jwt);
        List<NotificationResponse> notifications = repository.listByMember(member.id()).stream()
                .map(NotificationResponse::from)
                .toList();
        long unread = notifications.stream().filter(NotificationResponse::unread).count();
        return new MemberNotificationsResponse(member.id(), member.username(), notifications, unread);
    }

    public ReadAllResponse markAllRead(Jwt jwt) {
        MembersClient.MemberIdentity member = resolveMember(jwt);
        int updated = repository.markAllRead(member.id(), now());
        return new ReadAllResponse(updated);
    }

    public NotificationResponse markRead(UUID id, Jwt jwt) {
        NotificationRecord record = repository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Notification " + id + " not found"));
        if (!JwtRoles.hasAny(jwt, "librarian", "admin")) {
            MembersClient.MemberIdentity member = resolveMember(jwt);
            if (!record.memberId().equals(member.id())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "You can only access your own notifications");
            }
        }
        if (record.readAt() == null) {
            Instant now = now();
            repository.markRead(id, now);
            record = record.markedRead(now);
        }
        return NotificationResponse.from(record);
    }

    private void deliverEmail(NotificationRecord record) {
        String email;
        try {
            MembersClient.MemberContact contact = members.fetchContact(record.memberId());
            email = contact.email();
            if (email == null || email.isBlank()) {
                log.warn("Member {} has no contact email; inbox notification {} kept without email",
                        record.memberId(), record.id());
                recordEmailFailure(record, 0, "member contact has no email");
                return;
            }
        } catch (RuntimeException error) {
            log.warn("Could not resolve contact email for member {} (notification {}): {}",
                    record.memberId(), record.id(), error.getMessage());
            recordEmailFailure(record, 0, "contact lookup failed: " + error.getMessage());
            return;
        }
        try {
            mailer.send(email, record.title(), record.body());
            repository.updateEmail(record.id(), EmailStatus.SENT, 1, null);
            log.info("Sent notification email for {} to {}", record.eventType(), email);
        } catch (RuntimeException error) {
            log.warn("Email delivery failed for notification {} to {}: {}",
                    record.id(), email, error.getMessage());
            recordEmailFailure(record, 1, error.getMessage());
        }
    }

    private void recordEmailFailure(NotificationRecord record, int attempts, String message) {
        try {
            repository.updateEmail(record.id(), EmailStatus.FAILED, attempts, truncate(message));
        } catch (RuntimeException error) {
            log.warn("Could not record email failure for notification {}: {}", record.id(), error.getMessage());
        }
    }

    private MembersClient.MemberIdentity resolveMember(Jwt jwt) {
        String username = JwtRoles.username(jwt);
        if (username == null || username.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "The token carries no username");
        }
        try {
            return members.fetchIdentity(username);
        } catch (MembersClient.MemberNotFoundException error) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No member profile is linked to this account");
        } catch (MembersClient.MembersUnavailableException error) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Members service is unavailable");
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private static String truncate(String message) {
        if (message == null) {
            return "unknown error";
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}
