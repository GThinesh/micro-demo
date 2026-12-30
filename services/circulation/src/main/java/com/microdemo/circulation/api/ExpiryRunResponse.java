package com.microdemo.circulation.api;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Result of a hold-expiry run as of a chosen instant")
public record ExpiryRunResponse(
        @Schema(description = "READY holds that expired and released their reserved copy")
        int holdsExpired,
        @Schema(description = "WAITING holds promoted to READY for the next copy")
        int holdsReady) {
}
