package com.unibio.identity.adapter.in.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "unibio.auth-check.enabled", havingValue = "true")
class AuthCheckController {
    @GetMapping({"/auth-check", "/auth-check.js", "/auth-check.css"})
    ResponseEntity<?> page(HttpServletRequest request) {
        if (!request.isSecure()) return ResponseEntity.status(HttpStatus.UPGRADE_REQUIRED).cacheControl(CacheControl.noStore()).build();
        String suffix = request.getRequestURI().replace("/auth-check", "");
        String file = suffix.isEmpty() ? "auth-check.html" : "auth-check" + suffix;
        MediaType type = suffix.equals(".js") ? MediaType.parseMediaType("text/javascript")
                : suffix.equals(".css") ? MediaType.parseMediaType("text/css") : MediaType.TEXT_HTML;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type)
                .header("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'")
                .header("Referrer-Policy", "no-referrer")
                .body(new ClassPathResource("auth-check/" + file));
    }
}
