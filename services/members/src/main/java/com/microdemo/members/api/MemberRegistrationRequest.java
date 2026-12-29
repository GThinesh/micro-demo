package com.microdemo.members.api;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record MemberRegistrationRequest(
        @NotBlank
        @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9._-]{1,63}$",
                message = "must be 2-64 letters, digits, dots, underscores or hyphens")
        String username,
        @NotBlank @Size(max = 255) String displayName,
        @NotBlank @Email @Size(max = 254) String email,
        @NotBlank @Pattern(regexp = "^[0-9+() .-]{7,32}$", message = "must be a valid phone number") String phone,
        @NotBlank @Size(max = 500) String address) {
}
