package com.unibio.attendance.adapter.in.web;

import com.unibio.attendance.application.port.SessionIdentityPort;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

@Configuration
@RequiredArgsConstructor
class SecurityConfiguration {
    private final SessionIdentityPort identity;
    private final ProblemResponses problems;
    @org.springframework.beans.factory.annotation.Value("${ATTENDANCE_READ_ONLY:false}")
    private boolean readOnly;
    @Bean SecurityFilterChain attendanceSecurity(HttpSecurity http) throws Exception {
        var csrf = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrf.setCookieCustomizer(cookie -> cookie.secure(true).path("/").sameSite("Lax"));
        http.csrf(config -> config.csrfTokenRepository(csrf).csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .sessionManagement(config -> config.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(config -> config.disable()).httpBasic(config -> config.disable()).logout(config -> config.disable())
                .authorizeHttpRequests(config -> {
                    if (readOnly) {
                        config.requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/attendance/**").denyAll();
                        config.requestMatchers(org.springframework.http.HttpMethod.PUT, "/api/v1/attendance/**").denyAll();
                        config.requestMatchers(org.springframework.http.HttpMethod.PATCH, "/api/v1/attendance/**").denyAll();
                        config.requestMatchers(org.springframework.http.HttpMethod.DELETE, "/api/v1/attendance/**").denyAll();
                    }
                    config.requestMatchers("/actuator/health").permitAll()
                        .requestMatchers("/api/v1/attendance/**", "/api/v1/schedule").authenticated().anyRequest().denyAll();
                })
                // Разрешение cookie на каждом запросе не должно считаться новым входом в SessionManagementFilter.
                .addFilterBefore(new SessionAuthenticationFilter(identity, problems), AuthorizationFilter.class)
                .exceptionHandling(config -> config
                        .authenticationEntryPoint((request, response, error) -> problems.write(response, HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED"))
                        .accessDeniedHandler((request, response, error) -> problems.write(response, HttpStatus.FORBIDDEN, "FORBIDDEN")));
        return http.build();
    }
}
