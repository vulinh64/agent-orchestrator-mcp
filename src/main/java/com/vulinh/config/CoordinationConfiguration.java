package com.vulinh.config;

import module java.base;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class CoordinationConfiguration {

  @Bean
  public Clock clock() {
    return Clock.systemUTC();
  }
}
