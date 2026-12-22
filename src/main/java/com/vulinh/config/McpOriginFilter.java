package com.vulinh.config;

import module java.base;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects browser requests whose {@code Origin} is not allowed (MCP Streamable HTTP rule). Health
 * checks marked by {@link HealthCheckExemptionFilter} are skipped.
 */
@Component
@Order(McpOriginFilter.ORDER)
public class McpOriginFilter extends OncePerRequestFilter {

  /** Runs after the health check exemption and before the CORS and admin authentication filters. */
  public static final int ORDER = HealthCheckExemptionFilter.ORDER + 10;

  private final CorsConfiguration allowedOrigins = new CorsConfiguration();

  public McpOriginFilter(McpProperties properties) {
    allowedOrigins.setAllowedOriginPatterns(properties.security().allowedOriginPatterns());
  }

  public boolean isAllowed(String origin) {
    return origin == null || allowedOrigins.checkOrigin(origin) != null;
  }

  @Override
  protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
    return HealthCheckExemptionFilter.isExempt(request);
  }

  @Override
  protected void doFilterInternal(
      @NonNull HttpServletRequest request,
      @NonNull HttpServletResponse response,
      @NonNull FilterChain filterChain)
      throws ServletException, IOException {
    if (!isAllowed(request.getHeader(HttpHeaders.ORIGIN))) {
      response.sendError(HttpServletResponse.SC_FORBIDDEN, "Origin not allowed");
      return;
    }

    filterChain.doFilter(request, response);
  }
}
