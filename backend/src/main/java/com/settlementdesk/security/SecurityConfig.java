package com.settlementdesk.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.http.HttpStatus;

@Configuration
class SecurityConfig {
    @Bean
    UserDetailsService users(@Value("${app.operator-password}") String operatorPassword,
                             @Value("${app.reviewer-password}") String reviewerPassword) {
        if (operatorPassword.isBlank() || reviewerPassword.isBlank()) {
            throw new IllegalArgumentException("Demo credentials must be configured.");
        }
        var encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
        return new InMemoryUserDetailsManager(
            User.withUsername("operator").password(encoder.encode(operatorPassword)).roles("OPERATOR").build(),
            User.withUsername("reviewer").password(encoder.encode(reviewerPassword)).roles("REVIEWER").build());
    }

    @Bean
    SecurityFilterChain applicationSecurity(HttpSecurity http) {
        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/health", "/api/v1/auth/csrf", "/api/v1/auth/login", "/error").permitAll()
                .requestMatchers("/actuator/**").hasRole("REVIEWER")
                .requestMatchers(HttpMethod.POST, "/api/v1/cases/*/decisions", "/api/v1/review-cases/*/decisions",
                    "/api/v1/bank-cases/*/decisions", "/api/v1/bank-imports/*/retry", "/api/v1/bank-runs/*/retry",
                    "/api/v1/imports/*/retry", "/api/v1/runs/*/retry", "/api/v1/reconciliation-runs/*/retry")
                    .hasRole("REVIEWER")
                .requestMatchers(HttpMethod.POST, "/api/v1/imports", "/api/v1/runs", "/api/v1/reconciliation-runs",
                    "/api/v1/bank-imports", "/api/v1/bank-runs", "/api/v1/integrations/**").hasAnyRole("OPERATOR", "REVIEWER")
                .requestMatchers("/api/v1/**").authenticated()
                .anyRequest().denyAll())
            .csrf(csrf -> csrf.csrfTokenRepository(new HttpSessionCsrfTokenRepository()))
            .requestCache(cache -> cache.disable())
            .formLogin(login -> login.loginProcessingUrl("/api/v1/auth/login")
                .successHandler((request, response, authentication) -> response.setStatus(204))
                .failureHandler((request, response, exception) -> response.sendError(401)))
            .logout(logout -> logout.logoutUrl("/api/v1/auth/logout")
                .logoutSuccessHandler((request, response, auth) -> response.setStatus(204)))
            .exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)));
        return http.build();
    }
}
