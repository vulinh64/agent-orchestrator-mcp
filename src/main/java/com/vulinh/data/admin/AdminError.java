package com.vulinh.data.admin;

import lombok.Builder;
import lombok.With;

/**
 * Error body of the admin API; {@code error} is bad_request, unauthorized, not_found or
 * too_many_requests.
 */
@Builder
@With
public record AdminError(String error, String message) {}
