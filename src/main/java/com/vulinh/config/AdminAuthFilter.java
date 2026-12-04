package com.vulinh.config;

import module java.base;

import com.vulinh.exception.AdminException;
import com.vulinh.exception.AdminNotFoundException;
import com.vulinh.exception.AdminUnauthorizedException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Guards {@code /api/admin/**}: 404 when no admin token is configured, 401 unless the request
 * carries {@code Authorization: Bearer <token>}. Rejections are {@link AdminException}s handed to
 * Spring's handler exception resolver, so they are rendered like controller errors. Registered by
 * {@link AdminWebConfiguration}.
 */
@RequiredArgsConstructor
public class AdminAuthFilter extends OncePerRequestFilter {

  private static final String BEARER_PREFIX = "Bearer ";

  private final McpProperties.Admin properties;
  private final HandlerExceptionResolver exceptionResolver;

  @Override
  protected void doFilterInternal(
      @NonNull HttpServletRequest request,
      @NonNull HttpServletResponse response,
      @NonNull FilterChain filterChain)
      throws ServletException, IOException {
    if (!properties.enabled()) {
      reject(request, response, new AdminNotFoundException("Not found"));
      return;
    }

    if (!properties.accepts(bearerToken(request))) {
      reject(request, response, new AdminUnauthorizedException("Missing or invalid admin token"));
      return;
    }

    filterChain.doFilter(request, response);
  }

  private void reject(
      HttpServletRequest request, HttpServletResponse response, AdminException exception) {
    AdminWebConfiguration.resolve(exceptionResolver, request, response, exception);
  }

  private static String bearerToken(HttpServletRequest request) {
    var header = request.getHeader(HttpHeaders.AUTHORIZATION);

    if (header == null
        || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
      return null;
    }

    return header.substring(BEARER_PREFIX.length()).trim();
  }
}
