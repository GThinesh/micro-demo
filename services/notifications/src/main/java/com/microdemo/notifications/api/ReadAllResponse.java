package com.microdemo.notifications.api;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Result of marking all of the signed-in member's notifications read")
public record ReadAllResponse(long updated) {
}
