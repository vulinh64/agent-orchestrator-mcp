package com.vulinh.config;

import module java.base;

import com.vulinh.exception.AdminException;
import com.vulinh.exception.AdminNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.HttpRequestHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;

/**
 * The admin token check for {@code /api/admin/**}. It runs after {@link McpOriginFilter} and the
 * CORS filter ({@link CorsWebConfiguration}), so preflight requests never need the token.
 *
 * <p>Also the fallback route for unknown admin paths, which answers with the admin 404 shape. It is
 * a handler mapping ordered after the controllers and before static resources, so a known path with
 * a wrong method or {@code Accept} still gets Spring's 405 or 406.
 */
@Configuration(proxyBeanMethods = false)
public class AdminWebConfiguration {

  public static final String ADMIN_PATH = "/api/admin";
  public static final int AUTH_ORDER = CorsWebConfiguration.ORDER + 10;

  /** After the annotated controllers and router functions, before static resources. */
  public static final int FALLBACK_ORDER = Ordered.LOWEST_PRECEDENCE - 2;

  private static final String ADMIN_URL_PATTERN = ADMIN_PATH + "/*";

  /**
   * Renders {@code exception} through Spring's resolver chain without a handler, so the global
   * {@code AdminExceptionHandler} applies.
   */
  public static void resolve(
      HandlerExceptionResolver exceptionResolver,
      HttpServletRequest request,
      HttpServletResponse response,
      AdminException exception) {
    // AdminExceptionHandler handles every AdminException; reaching this means it is missing.
    if (exceptionResolver.resolveException(request, response, null, exception) == null) {
      throw new IllegalStateException("No handler for " + exception.getClass().getName());
    }
  }

  @Bean
  public FilterRegistrationBean<AdminAuthFilter> adminAuthFilter(
      McpProperties properties,
      // Spring MVC's composite resolver; Boot's ErrorAttributes is also a HandlerExceptionResolver.
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
    var registration =
        new FilterRegistrationBean<>(new AdminAuthFilter(properties.admin(), exceptionResolver));
    registration.addUrlPatterns(ADMIN_URL_PATTERN);
    registration.setOrder(AUTH_ORDER);
    return registration;
  }

  @Bean
  public SimpleUrlHandlerMapping adminFallbackHandlerMapping(
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
    HttpRequestHandler notFound =
        (request, response) ->
            resolve(exceptionResolver, request, response, new AdminNotFoundException("Not found"));

    return new SimpleUrlHandlerMapping(
        Map.of(ADMIN_PATH, notFound, ADMIN_PATH + "/**", notFound), FALLBACK_ORDER);
  }
}
