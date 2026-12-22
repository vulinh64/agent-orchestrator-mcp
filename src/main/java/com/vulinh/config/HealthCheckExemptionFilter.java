package com.vulinh.config;

import module java.base;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The first filter of the security chain. It marks read-only health checks ({@code GET} or {@code
 * HEAD} on {@code /actuator/health} and its groups) as exempt, so the browser-origin check ({@link
 * McpOriginFilter}) and CORS ({@link CorsWebConfiguration}) let them through whatever their method
 * or {@code Origin}. Health checks never reach the MCP endpoints or the admin API.
 */
@Component
@Order(HealthCheckExemptionFilter.ORDER)
public class HealthCheckExemptionFilter extends OncePerRequestFilter {

  /** Runs before every other security filter. */
  public static final int ORDER = Ordered.HIGHEST_PRECEDENCE;

  public static final String HEALTH_PATH = "/actuator/health";

  private static final String EXEMPT_ATTRIBUTE =
      HealthCheckExemptionFilter.class.getName() + ".EXEMPT";

  /** Whether this filter marked {@code request} as an exempt health check. */
  public static boolean isExempt(HttpServletRequest request) {
    return Boolean.TRUE.equals(request.getAttribute(EXEMPT_ATTRIBUTE));
  }

  @Override
  protected void doFilterInternal(
      @NonNull HttpServletRequest request,
      @NonNull HttpServletResponse response,
      @NonNull FilterChain filterChain)
      throws ServletException, IOException {
    if (isHealthCheck(request)) {
      request.setAttribute(EXEMPT_ATTRIBUTE, Boolean.TRUE);
    }

    filterChain.doFilter(request, response);
  }

  private static boolean isHealthCheck(HttpServletRequest request) {
    var method = request.getMethod();

    if (!HttpMethod.GET.matches(method) && !HttpMethod.HEAD.matches(method)) {
      return false;
    }

    // The container-normalized path (no "..", no path parameters), not the raw request URI.
    var path = request.getServletPath() + Objects.toString(request.getPathInfo(), "");

    return path.equals(HEALTH_PATH) || path.startsWith(HEALTH_PATH + "/");
  }
}
