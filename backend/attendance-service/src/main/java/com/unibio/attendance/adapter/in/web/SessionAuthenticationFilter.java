package com.unibio.attendance.adapter.in.web;

import com.unibio.attendance.application.port.SessionIdentityPort;
import com.unibio.attendance.domain.AttendanceException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

@RequiredArgsConstructor
class SessionAuthenticationFilter extends OncePerRequestFilter {
    private final SessionIdentityPort identity;
    private final ProblemResponses problems;
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-store");
        var cookies = request.getCookies();
        var tokens = cookies == null ? List.<String>of() : Arrays.stream(cookies)
                .filter(cookie -> "__Host-unibio".equals(cookie.getName())).map(jakarta.servlet.http.Cookie::getValue).toList();
        try {
            if (tokens.size() == 1 && tokens.getFirst() != null && tokens.getFirst().matches("[A-Za-z0-9_-]{43}")) {
                identity.resolve(tokens.getFirst()).ifPresent(actor -> SecurityContextHolder.getContext()
                        .setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor, null, List.of())));
            }
        } catch (AttendanceException exception) {
            problems.write(response, HttpStatus.SERVICE_UNAVAILABLE, exception.code().name());
            return;
        }
        chain.doFilter(request, response);
    }
}
