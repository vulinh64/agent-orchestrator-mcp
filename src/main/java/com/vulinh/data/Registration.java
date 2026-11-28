package com.vulinh.data;

import module java.base;

import lombok.Builder;
import lombok.With;

/**
 * Registration result. The token is a private credential returned only to the registering caller;
 * the id is public and appears in {@code list_agents}.
 */
@Builder
@With
public record Registration(UUID id, String name, String role, Instant lastActivity, UUID token) {}
