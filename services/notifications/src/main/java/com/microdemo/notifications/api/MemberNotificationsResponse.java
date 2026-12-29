package com.microdemo.notifications.api;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

@Schema(description = "The signed-in member's notification inbox, newest first")
public record MemberNotificationsResponse(
        UUID memberId,
        String username,
        List<NotificationResponse> notifications,
        long unreadCount) {
}
