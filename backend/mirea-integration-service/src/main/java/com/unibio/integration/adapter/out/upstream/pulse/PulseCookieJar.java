package com.unibio.integration.adapter.out.upstream.pulse;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.integration.domain.exception.UniversityIdentityException;

import java.net.HttpCookie;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

final class PulseCookieJar {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final List<Cookie> cookies = new ArrayList<>();
    record Cookie(String name, String value, String domain, String path, boolean hostOnly, boolean secure, long expires) {
        @Override public String toString() { return "Cookie[REDACTED]"; }
    }
    static PulseCookieJar restore(String encoded) {
        var jar = new PulseCookieJar();
        if (encoded == null) return jar;
        try { jar.cookies.addAll(JSON.readValue(encoded, new TypeReference<List<Cookie>>() {})); }
        catch (Exception invalid) { throw new UniversityIdentityException(); }
        if (jar.cookies.size() > 64) throw new UniversityIdentityException();
        return jar;
    }
    void accept(URI origin, List<String> headers, Instant now) {
        for (String header : headers) {
            if (header.length() > 16 * 1024) throw new UniversityIdentityException();
            for (HttpCookie parsed : HttpCookie.parse(header)) {
                String host = origin.getHost().toLowerCase(Locale.ROOT);
                boolean hostOnly = parsed.getDomain() == null;
                String domain = hostOnly ? host : parsed.getDomain().replaceFirst("^\\.", "").toLowerCase(Locale.ROOT);
                if (!host.equals(domain) && !(domain.equals("mirea.ru") && host.endsWith(".mirea.ru"))) throw new UniversityIdentityException();
                String path = parsed.getPath();
                if (path == null || !path.startsWith("/")) {
                    String current = origin.getPath(); int slash = current.lastIndexOf('/');
                    path = slash <= 0 ? "/" : current.substring(0, slash);
                }
                if (parsed.getValue().length() > 8192 || parsed.getValue().chars().anyMatch(c -> c < 32 || c == 127 || c == ';')) throw new UniversityIdentityException();
                String selectedPath = path;
                cookies.removeIf(c -> c.name().equals(parsed.getName()) && c.domain().equals(domain) && c.path().equals(selectedPath));
                if (parsed.getMaxAge() != 0) {
                    long expires = parsed.getMaxAge() < 0 ? Long.MAX_VALUE : now.plusSeconds(Math.min(parsed.getMaxAge(), 86400L * 366)).getEpochSecond();
                    cookies.add(new Cookie(parsed.getName(), parsed.getValue(), domain, path, hostOnly, parsed.getSecure(), expires));
                }
            }
        }
        cookies.removeIf(c -> c.expires() <= now.getEpochSecond());
        if (cookies.size() > 64) throw new UniversityIdentityException();
    }
    private List<Cookie> matching(URI uri, Instant now) {
        return cookies.stream().filter(c -> c.expires() > now.getEpochSecond()
                && (!c.secure() || "https".equals(uri.getScheme()))
                && (uri.getHost().equals(c.domain()) || (!c.hostOnly() && uri.getHost().endsWith("." + c.domain())))
                && (uri.getPath().equals(c.path()) || uri.getPath().startsWith(c.path().endsWith("/") ? c.path() : c.path() + "/")))
                .sorted(Comparator.comparingInt((Cookie c) -> c.path().length()).reversed()).toList();
    }
    String header(URI uri, Instant now) {
        String header = matching(uri, now).stream().map(c -> c.name() + "=" + c.value()).collect(Collectors.joining("; "));
        if (header.length() > 32768) throw new UniversityIdentityException();
        return header;
    }
    boolean authenticated(URI uri, Instant now) {
        return matching(uri, now).stream().anyMatch(c -> c.name().equals("Pulse.Auth.Cookie") || c.name().equals(".AspNetCore.Cookies"));
    }
    boolean correlation(URI callback, Instant now) { return matching(callback, now).stream().anyMatch(c -> c.name().startsWith(".AspNetCore.Correlation.")); }
    String snapshot() {
        try { return JSON.writeValueAsString(cookies); }
        catch (Exception invalid) { throw new UniversityIdentityException(); }
    }
    Map<String, String> session(URI pulse, Instant now) {
        var scoped = new PulseCookieJar();
        scoped.cookies.addAll(matching(pulse, now).stream().filter(c -> authName(c.name()) || c.name().startsWith("__ddg")).toList());
        var result = scoped.cookies.stream().collect(Collectors.toMap(Cookie::name, Cookie::value, (first, second) -> first));
        result.put("__pulse_cookie_jar", scoped.snapshot());
        Instant until = now.plusSeconds(8 * 3600);
        for (Cookie cookie : scoped.cookies) if (authName(cookie.name()) && cookie.expires() < until.getEpochSecond()) until = Instant.ofEpochSecond(cookie.expires());
        result.put("__pulse_expires", until.toString());
        return result;
    }
    private static boolean authName(String name) {
        return name.matches("(?:Pulse\\.Auth\\.Cookie|\\.AspNetCore\\.Cookies)(?:C[0-9]+)?");
    }
}
