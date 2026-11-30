package com.example.auth.dto.user;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/** Bounded, internal lookup for accounts mentioned by a content author. */
public record ResolveMentionsRequest(
        @NotNull UUID viewerId,
        @NotNull @Size(max = 10) List<@NotNull @Pattern(regexp = "[a-zA-Z0-9._]{3,50}") String> usernames,
        @NotNull @Size(max = 10) List<@NotNull UUID> userIds
) {}
