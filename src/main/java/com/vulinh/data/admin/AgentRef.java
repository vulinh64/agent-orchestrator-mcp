package com.vulinh.data.admin;

import module java.base;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.With;

/** Public reference to an agent: id, name and, where the contract includes it, role. */
@Builder
@With
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AgentRef(UUID id, String name, String role) {}
