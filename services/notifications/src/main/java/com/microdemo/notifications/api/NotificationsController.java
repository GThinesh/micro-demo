package com.microdemo.notifications.api;

import com.microdemo.notifications.service.NotificationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@Tag(name = "Notifications", description = "Member notification inbox fed by fines and circulation events")
@SecurityRequirement(name = "bearerAuth")
public class NotificationsController {

    private final NotificationService notificationService;

    public NotificationsController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping("/me")
    @Operation(summary = "List the signed-in member's notifications",
            description = "Resolves the caller through Members and returns their inbox newest first with an "
                    + "unread count. Any member, librarian or admin role.")
    public MemberNotificationsResponse myNotifications(@AuthenticationPrincipal Jwt jwt) {
        return notificationService.getMemberNotifications(jwt);
    }

    @PostMapping("/me/read-all")
    @Operation(summary = "Mark all of the signed-in member's notifications read",
            description = "Idempotently sets readAt on every unread notification for the caller.")
    public ReadAllResponse markAllRead(@AuthenticationPrincipal Jwt jwt) {
        return notificationService.markAllRead(jwt);
    }

    @PostMapping("/{id}/read")
    @Operation(summary = "Mark one notification read",
            description = "Owner or librarian/admin only. Idempotent when already read.")
    public NotificationResponse markRead(@PathVariable UUID id,
                                         @AuthenticationPrincipal Jwt jwt) {
        return notificationService.markRead(id, jwt);
    }
}
