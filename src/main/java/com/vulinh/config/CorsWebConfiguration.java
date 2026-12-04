package com.vulinh.config;

import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.NonNull;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

/**
 * CORS for every path (MCP transports, {@code /mcp/config} and the admin API), right after {@link
 * McpOriginFilter} has rejected untrusted origins. Preflight requests are answered here, before the
 * admin token check, and error responses from later filters still carry CORS headers so browsers
 * can read them. Health checks marked by {@link HealthCheckExemptionFilter} are skipped, so the
 * method list does not apply to them.
 */
@Configuration(proxyBeanMethods = false)
public class CorsWebConfiguration {

  public static final int ORDER = McpOriginFilter.ORDER + 10;

  @Bean
  public FilterRegistrationBean<CorsFilter> corsFilter(McpProperties properties) {
    var security = properties.security();
    var settings = security.cors();

    var cors = new CorsConfiguration();
    cors.setAllowedOriginPatterns(security.allowedOriginPatterns());
    cors.setAllowedMethods(settings.allowedMethods());
    cors.setAllowedHeaders(settings.allowedHeaders());
    cors.setExposedHeaders(settings.exposedHeaders());
    cors.setAllowCredentials(false);
    cors.setMaxAge(settings.maxAge());

    var source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", cors);

    var filter =
        new CorsFilter(source) {
          @Override
          protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
            return HealthCheckExemptionFilter.isExempt(request);
          }
        };

    var registration = new FilterRegistrationBean<CorsFilter>(filter);
    registration.addUrlPatterns("/*");
    registration.setOrder(ORDER);
    return registration;
  }
}
