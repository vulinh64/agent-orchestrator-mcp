package com.vulinh.data.admin;

import module java.base;

import lombok.Builder;
import lombok.With;

/**
 * Admin view of a registered agent. {@code evictsAt} is when idle eviction becomes due; the
 * scheduled cleanup removes the agent at its next run after that instant.
 */
@Builder
@With
public record AdminAgent(
    UUID id,
    String name,
    String role,
    Instant lastActivity,
    Instant evictsAt,
    int pendingIncoming,
    int pendingOutgoing) {}
