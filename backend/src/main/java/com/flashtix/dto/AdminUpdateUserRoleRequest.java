package com.flashtix.dto;

import jakarta.validation.constraints.NotBlank;

public record AdminUpdateUserRoleRequest(
        @NotBlank String role,
        Boolean enabled,
        Long venueId,
        Long eventId) {
}
