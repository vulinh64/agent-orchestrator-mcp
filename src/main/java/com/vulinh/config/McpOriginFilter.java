package com.vulinh.config;

import module java.base;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.filter.OncePerRequestFilter;

/** Rejects browser requests whose {@code Origin} is not allowed (MCP Streamable HTTP rule). */
@Component
public class McpOriginFilter extends OncePerRequestFilter {

  private final CorsConfiguration allowedOrigins = new CorsConfiguration();

  public McpOriginFilter(McpSecurityProperties properties) {
    allowedOrigins.setAllowedOriginPatterns(properties.allowedOriginPatterns());
  }

  public boolean isAllowed(String origin) {
    return origin == null || allowedOrigins.checkOrigin(origin) != null;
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
