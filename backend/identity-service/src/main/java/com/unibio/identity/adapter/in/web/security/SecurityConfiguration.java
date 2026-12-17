package com.unibio.identity.adapter.in.web.security;

import com.unibio.identity.application.port.in.ResolveSessionUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
class SecurityConfiguration {

    private final ResolveSessionUseCase sessions;
    private final SessionCookieService cookies;
    private final ProblemResponseWriter problems;

    @Bean
    SecurityFilterChain identitySecurityFilterChain(HttpSecurity http) throws Exception {
        CookieCsrfTokenRepository csrfTokens = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfTokens.setCookieName("XSRF-TOKEN");
        csrfTokens.setHeaderName("X-XSRF-TOKEN");
        csrfTokens.setCookiePath("/");
        csrfTokens.setCookieCustomizer(cookie -> cookie.secure(true).sameSite("Lax"));

        http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokens)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(
                                "/auth-check", "/auth-check.js", "/auth-check.css",
                                "/api/v1/auth/mirea/login",
                                "/api/v1/auth/mirea/mfa",
                                "/api/v1/auth/mirea/resume",
                                "/api/v1/auth/account-consent",
                                "/api/v1/auth/session",
                                "/actuator/health",
                                "/actuator/info",
                                "/actuator/prometheus").permitAll()
                        .requestMatchers("/api/v1/auth/account-consent/revoke", "/api/v1/auth/logout", "/api/v1/me",
                                "/api/v1/auth/step-up", "/api/v1/auth/step-up/mfa").authenticated()
                        .anyRequest().denyAll())
                .addFilterBefore(
                        new SessionAuthenticationFilter(sessions, cookies),
                        AuthorizationFilter.class)
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) -> problems.write(
                                response,
                                HttpStatus.UNAUTHORIZED,
                                "A valid local session is required",
                                "AUTH_REQUIRED"))
                        .accessDeniedHandler((request, response, exception) -> problems.write(
                                response,
                                HttpStatus.FORBIDDEN,
                                "Request is forbidden or its CSRF token is invalid",
                                "FORBIDDEN")));
        return http.build();
    }
}
