package com.unibio.integration.adapter.out.upstream.pulse;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.integration.application.port.out.PulseLoginFlow;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import static com.unibio.integration.application.port.in.CredentialLoginUseCase.Status;

@Component
@ConditionalOnProperty(prefix = "unibio.integration.identity", name = "mode", havingValue = "pulse")
public class PulseHttpLoginFlow implements PulseLoginFlow {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PulseHttpLoginFlow.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_HTML = 1024 * 1024;
    private final PulseLoginProperties properties;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    public PulseHttpLoginFlow(PulseLoginProperties properties, Clock clock) {
        this.properties = properties; this.clock = clock;
        if (properties.getTimeout().isNegative() || properties.getTimeout().isZero()
                || properties.getTimeout().compareTo(Duration.ofSeconds(20)) > 0) throw new IllegalArgumentException("Invalid Pulse flow timeout");
        validateOrigin(properties.getPulse()); validateOrigin(properties.getSso());
        if (!properties.getCallbackPath().matches("/[A-Za-z0-9/_-]+")) throw new IllegalArgumentException("Invalid Pulse callback path");
    }
    @Override public Result login(String login, String password) {
        var session = new Session(new PulseCookieJar(), new LinkedHashMap<>());
        URI start = properties.getPulse().resolve("/api/auth/login?redirectUri=" + encode(properties.getPulse().resolve("/").toString()) + "&rememberMe=False");
        var page = session.request(start, null);
        var form = parse(page);
        if (!sameOrigin(page.uri(), properties.getSso()) || !Set.of("login", "qr-login").contains(form.pageId())) return required();
        var data = new LinkedHashMap<>(form.fields());
        data.put("username", login); data.put("password", password); data.put("credentialId", "");
        return finish(session, session.request(form.action(), data));
    }
    @Override public Result complete(Map<String, String> continuation, String code) {
        try {
            var session = new Session(PulseCookieJar.restore(continuation.get("jar")), new LinkedHashMap<>(continuation));
            URI action = URI.create(continuation.get("action"));
            requireSsoAction(action);
            var data = JSON.readValue(continuation.get("fields"), new TypeReference<LinkedHashMap<String, String>>() {});
            String field = continuation.get("field");
            if (!Set.of("otp", "code", "emailCode").contains(field)) throw new UniversityIdentityException();
            data.put(field, code);
            return finish(session, session.request(action, data));
        } catch (IOException invalid) { throw new UniversityIdentityException(); }
    }
    public java.util.List<com.unibio.integration.application.port.out.UniversitySchedulePort.Lesson> lessons(
            com.unibio.integration.domain.model.ExternalSession external, java.time.LocalDate from, java.time.LocalDate to) {
        var session = new Session(PulseCookieJar.restore(external.credentials().get("__pulse_cookie_jar")), new LinkedHashMap<>(), 31);
        var lessons = new LinkedHashMap<java.util.UUID, com.unibio.integration.application.port.out.UniversitySchedulePort.Lesson>();
        for (var date = from; !date.isAfter(to); date = date.plusDays(1)) {
            var request = com.unibio.integration.adapter.out.upstream.pulse.wire.PulseLessonsWire.Request.newBuilder()
                    .setDate(com.unibio.integration.adapter.out.upstream.pulse.wire.PulseLessonsWire.Date.newBuilder()
                            .setYear(date.getYear()).setMonth(date.getMonthValue()).setDay(date.getDayOfMonth())).build();
            var reply = session.send(properties.getPulse().resolve("/rtu_tc.attendance.api.LessonService/GetAvailableLessonsOfVisitingLogs"),
                    com.unibio.integration.adapter.out.upstream.pulse.grpc.GrpcWebCodec.frame(request.toByteArray()),
                    "application/grpc-web+proto", 1024 * 1024);
            if (reply.status() != 200 || !reply.type().startsWith("application/grpc-web")) throw new UniversityIdentityException();
            try {
                var result = com.unibio.integration.adapter.out.upstream.pulse.wire.PulseLessonsWire.Response.parseFrom(
                        com.unibio.integration.adapter.out.upstream.pulse.grpc.GrpcWebCodec.strictUnary(reply.body()));
                if (result.getStudentLessonInfoCount() > 100) throw new UniversityIdentityException();
                for (var info : result.getStudentLessonInfoList()) {
                    if (!info.hasLessonCompact()) throw new UniversityIdentityException();
                    var value = info.getLessonCompact();
                    if (value.getWasAttemptedToBeDeleted()) continue;
                    var id = java.util.UUID.fromString(value.getId());
                    var start = Instant.ofEpochSecond(value.getStart().getSeconds(), value.getStart().getNanos())
                            .atOffset(java.time.ZoneOffset.ofHours(3));
                    var end = Instant.ofEpochSecond(value.getEnd().getSeconds(), value.getEnd().getNanos())
                            .atOffset(java.time.ZoneOffset.ofHours(3));
                    String title = value.getDiscipline().getTitle();
                    if (value.getIsPreview() && !title.isBlank()) title += " · Предварительно";
                    if (!value.hasStart() || !value.hasEnd() || !end.isAfter(start) || !start.toLocalDate().equals(date)
                            || title.isBlank() || title.length() > 500) throw new UniversityIdentityException();
                    lessons.put(id, new com.unibio.integration.application.port.out.UniversitySchedulePort.Lesson(id, start, end, title));
                }
            } catch (IOException invalid) { throw new UniversityIdentityException(); }
        }
        return lessons.values().stream().sorted(java.util.Comparator.comparing(
                com.unibio.integration.application.port.out.UniversitySchedulePort.Lesson::startsAt)).toList();
    }

    public byte[] enrollmentPhoto(com.unibio.integration.domain.model.ExternalSession external) {
        var session = new Session(PulseCookieJar.restore(external.credentials().get("__pulse_cookie_jar")), new LinkedHashMap<>());
        var profile = new PulseProfileClient(bytes -> {
            var reply = session.send(properties.getPulse().resolve("/rtu_tc.rtu_attend.app.UserService/GetMeInfo"),
                    bytes, "application/grpc-web+proto", PulseProfileClient.MAX_BYTES);
            return new PulseProfileClient.Reply(reply.status(), reply.type().split(";", 2)[0].strip(), reply.body());
        }).getMeInfo().orElseThrow(UniversityIdentityException::new);
        if (!profile.externalSubject().equals(external.credentials().get("__pulse_user_id"))) throw new UniversityIdentityException();
        URI photo = URI.create(profile.photoUrl());
        if (!sameOrigin(photo, properties.getPulse()) || photo.getUserInfo() != null || photo.getFragment() != null
                || !photo.getPath().equals("/s3/b-photos/" + profile.externalSubject())) throw new UniversityIdentityException();
        var response = session.send(photo, null, "", 1024 * 1024);
        // Хранилище может отдавать фото как файл без графического Content-Type.
        byte[] image = response.body();
        boolean jpeg = image.length >= 3 && image[0] == (byte) 0xff && image[1] == (byte) 0xd8 && image[2] == (byte) 0xff;
        boolean png = image.length >= 8 && ByteBuffer.wrap(image).getLong() == 0x89504e470d0a1a0aL;
        if (response.status() != 200 || !(jpeg || png)) throw new UniversityIdentityException();
        LOG.info("Pulse photo accepted format={} imageHeader={}", jpeg ? "jpeg" : "png", response.type().startsWith("image/"));
        return image;
    }

    private Result finish(Session session, Page page) {
        for (int step = 0; step < 5; step++) {
            if (page.status() != 200) return page.status() == 401 ? failed() : required();
            if (sameOrigin(page.uri(), properties.getPulse())) {
                if (!session.jar.authenticated(properties.getPulse().resolve("/"), clock.instant())) return failed();
                var client = new PulseProfileClient(bytes -> {
                    var reply = session.send(properties.getPulse().resolve("/rtu_tc.rtu_attend.app.UserService/GetMeInfo"), bytes, "application/grpc-web+proto", PulseProfileClient.MAX_BYTES);
                    return new PulseProfileClient.Reply(reply.status(), reply.type().split(";", 2)[0].strip(), reply.body());
                });
                LOG.info("Pulse session cookie verified, reading profile");
                var profile = client.getMeInfo().orElse(null);
                if (profile == null) return failed();
                var credentials = new LinkedHashMap<>(session.jar.session(properties.getPulse().resolve("/"), clock.instant()));
                credentials.put("__pulse_display_name", profile.displayName());
                credentials.put("__pulse_email", profile.email());
                // Подписанный адрес остаётся в памяти ответа. При загрузке фото нужен свежий профиль.
                return new Result(Status.AUTHENTICATED, credentials, profile.externalSubject());
            }
            var form = parse(page);
            String field = switch (form.pageId()) {
                case "login-otp" -> "otp";
                case "login-max-otp" -> "code";
                case "email-code-form" -> "emailCode";
                default -> "";
            };
            if (!field.isEmpty()) {
                if (booleanValue(page.text(), "isEnrollment") || booleanValue(page.text(), "phoneNotRegistered")
                        || booleanValue(page.text(), "noPhoneNumber")) return required();
                LOG.info("Pulse MFA requested again={}", session.context.containsKey("field"));
                requireSsoAction(form.action());
                var data = new LinkedHashMap<>(form.fields());
                if (!field.equals("otp")) data.put("login", "true");
                var context = new LinkedHashMap<>(session.context);
                context.put("jar", session.jar.snapshot()); context.put("action", form.action().toString());
                context.put("field", field);
                try { context.put("fields", JSON.writeValueAsString(data)); }
                catch (IOException invalid) { throw new UniversityIdentityException(); }
                return new Result(Status.CHALLENGE_REQUIRED, context, "");
            }
            // form_post завершает только OAuth callback Pulse; настройки аккаунта не подтверждаем.
            if (form.pageId().isEmpty() && form.action() != null && sameOrigin(form.action(), properties.getPulse())
                    && form.action().getPath().equals(properties.getCallbackPath()) && form.fields().containsKey("code")) {
                String expected = session.context.get("state");
                if (expected == null || expected.isBlank() || !expected.equals(form.fields().get("state")) || !session.jar.correlation(form.action(), clock.instant())) throw new UniversityIdentityException();
                page = session.request(form.action(), form.fields());
                continue;
            }
            boolean rejected = Set.of("login", "qr-login").contains(form.pageId());
            LOG.info("Pulse form outcome={}", rejected ? "credentials_rejected" : "required_action");
            return rejected ? failed() : required();
        }
        return required();
    }
    private Form parse(Page page) {
        String id = stringValue(page.text(), "pageId").replaceFirst("\\.ftl$", "");
        var document = Jsoup.parse(page.text(), page.uri().toString());
        var form = document.selectFirst("form[method=post][action]");
        var fields = new LinkedHashMap<String, String>();
        URI action = null;
        if (form != null) {
            action = page.uri().resolve(form.attr("action"));
            if (id.isEmpty() && form.selectFirst("input[name=username]") != null
                    && form.selectFirst("input[type=password][name=password]") != null) id = "login";
            for (Element input : form.select("input[type=hidden][name]")) {
                if (fields.putIfAbsent(input.attr("name"), input.attr("value")) != null) throw new UniversityIdentityException();
            }
        } else {
            String value = stringValue(page.text(), "loginAction");
            if (!value.isEmpty()) action = page.uri().resolve(value);
        }
        if (fields.size() > 40 || fields.entrySet().stream().anyMatch(e -> e.getKey().length() > 100 || e.getValue().length() > 8192)) throw new UniversityIdentityException();
        return new Form(id, action, fields);
    }
    private void requireSsoAction(URI uri) {
        if (uri == null || !sameOrigin(uri, properties.getSso()) || !uri.getPath().startsWith("/realms/mirea/login-actions/")) throw new UniversityIdentityException();
        validate(uri);
    }
    private void validateOrigin(URI uri) {
        boolean loopback = properties.isAllowLoopbackHttp() && "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost());
        if ((!"https".equals(uri.getScheme()) && !loopback) || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || uri.getHost() == null || (!loopback && uri.getPort() != -1 && uri.getPort() != 443)
                || (uri.getPath() != null && !uri.getPath().isEmpty() && !uri.getPath().equals("/"))) throw new IllegalArgumentException("Invalid login origin");
    }
    private void validate(URI uri) {
        if (uri.getUserInfo() != null || uri.getFragment() != null || !uri.normalize().equals(uri)
                || (!sameOrigin(uri, properties.getPulse()) && !sameOrigin(uri, properties.getSso()))
                || uri.toString().length() > 16384) throw new UniversityIdentityException();
        String path = uri.getPath();
        if (sameOrigin(uri, properties.getSso()) ? !path.startsWith("/realms/mirea/") :
                !(path.equals("/") || path.equals("/services") || path.equals("/api/auth/login")
                        || path.equals("/rtu_tc.attendance.api.LessonService/GetAvailableLessonsOfVisitingLogs") || path.startsWith("/s3/b-photos/") || path.equals(properties.getCallbackPath()) || path.equals("/rtu_tc.rtu_attend.app.UserService/GetMeInfo"))) throw new UniversityIdentityException();
    }
    private static boolean sameOrigin(URI first, URI second) {
        return first != null && second.getScheme().equals(first.getScheme()) && second.getHost().equals(first.getHost())
                && port(first) == port(second);
    }
    private static int port(URI uri) { return uri.getPort() != -1 ? uri.getPort() : "https".equals(uri.getScheme()) ? 443 : 80; }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static String stringValue(String html, String key) {
        var match = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(\"(?:\\\\.|[^\"\\\\])*\")").matcher(html);
        if (!match.find()) return "";
        try { return JSON.readValue(match.group(1), String.class); }
        catch (IOException invalid) { throw new UniversityIdentityException(); }
    }
    private static boolean booleanValue(String html, String key) {
        return Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*true\\b").matcher(html).find();
    }
    private static Result required() { return new Result(Status.REQUIRED_ACTION, Map.of(), ""); }
    private static Result failed() { return new Result(Status.FAILED, Map.of(), ""); }
    private record Form(String pageId, URI action, Map<String, String> fields) {}
    private record Page(URI uri, int status, String type, byte[] body) {
        String text() { return new String(body, StandardCharsets.UTF_8); }
        @Override public String toString() { return "PulsePage[REDACTED]"; }
    }
    private final class Session {
        private final PulseCookieJar jar;
        private final Map<String, String> context;
        private final Instant deadline = clock.instant().plus(properties.getTimeout());
        private int requests;
        private final int requestLimit;
        Session(PulseCookieJar jar, Map<String, String> context) { this(jar, context, 20); }
        Session(PulseCookieJar jar, Map<String, String> context, int requestLimit) {
            this.jar = jar; this.context = context; this.requestLimit = requestLimit;
        }
        Page request(URI uri, Map<String, String> fields) {
            if (fields != null && !sameOrigin(uri, properties.getPulse())) requireSsoAction(uri);
            for (int hop = 0; hop < 12; hop++) {
                if (sameOrigin(uri, properties.getPulse()) && uri.getPath().equals(properties.getCallbackPath()) && fields == null) {
                    var query = new LinkedHashMap<String, String>();
                    for (String item : (uri.getRawQuery() == null ? "" : uri.getRawQuery()).split("&")) {
                        String[] pair = item.split("=", 2);
                        if (pair.length == 2) query.put(pair[0], URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
                    }
                    if (!query.containsKey("code") || !query.getOrDefault("state", "").equals(context.get("state"))
                            || !jar.correlation(uri, clock.instant())) throw new UniversityIdentityException();
                }
                rememberState(uri);
                byte[] bytes = fields == null ? null : fields.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                        .collect(java.util.stream.Collectors.joining("&")).getBytes(StandardCharsets.UTF_8);
                Page page = send(uri, bytes, "application/x-www-form-urlencoded", MAX_HTML);
                if (!Set.of(301, 302, 303, 307, 308).contains(page.status())) return page;
                // Location сохраняется отдельно, в ответе нет тела для перехода.
                String next = context.remove("location");
                if (next == null || (fields != null && (page.status() == 307 || page.status() == 308))) throw new UniversityIdentityException();
                uri = uri.resolve(next); fields = null;
            }
            throw new UniversityIdentityException();
        }
        Page send(URI uri, byte[] data, String type, int limit) {
            validate(uri);
            if (++requests > requestLimit || !clock.instant().isBefore(deadline)) throw new UniversityIdentityException();
            Duration timeout = Duration.between(clock.instant(), deadline);
            boolean schedule = uri.getPath().endsWith("/GetAvailableLessonsOfVisitingLogs");
            var builder = HttpRequest.newBuilder(uri).timeout(schedule ? timeout : timeout.compareTo(Duration.ofSeconds(8)) < 0 ? timeout : Duration.ofSeconds(8))
                    .header("Accept", "*/*");
            String cookie = jar.header(uri, clock.instant());
            if (!cookie.isEmpty()) builder.header("Cookie", cookie);
            if (data == null) builder.GET();
            else {
                builder.header("Content-Type", type).POST(HttpRequest.BodyPublishers.ofByteArray(data));
                URI source = URI.create(context.getOrDefault("referer", uri.toString()));
                validate(source);
                builder.header("Origin", source.getScheme() + "://" + source.getRawAuthority()).header("Referer", source.toString());
                if (type.equals("application/grpc-web+proto")) builder.header("X-Grpc-Web", "1").header("X-Requested-With", "XMLHttpRequest");
            }
            var pending = http.sendAsync(builder.build(), info -> new LimitedBody(limit));
            try {
                var response = pending.get(Math.max(1, Duration.between(clock.instant(), deadline).toMillis()), TimeUnit.MILLISECONDS);
                String route = uri.getPath().contains("GetMeInfo") ? "profile"
                        : sameOrigin(uri, properties.getSso()) ? "sso" : "pulse";
                LOG.info("Pulse upstream route={} status={}", route, response.statusCode());
                jar.accept(uri, response.headers().allValues("set-cookie"), clock.instant());
                context.put("referer", uri.toString());
                response.headers().firstValue("location").ifPresent(value -> context.put("location", value));
                return new Page(uri, response.statusCode(), response.headers().firstValue("content-type").orElse(""), response.body());
            } catch (ExecutionException | TimeoutException failure) {
                Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                LOG.warn("Pulse upstream request failed schedule={} kind={}", schedule, cause.getClass().getSimpleName());
                pending.cancel(true); throw new UniversityIdentityException();
            } catch (InterruptedException stopped) {
                pending.cancel(true); Thread.currentThread().interrupt(); throw new UniversityIdentityException();
            }
        }

        private void rememberState(URI uri) {
            validate(uri);
            if (!sameOrigin(uri, properties.getSso())) return;
            String query = uri.getRawQuery();
            if (query == null) return;
            for (String entry : query.split("&")) {
                String[] pair = entry.split("=", 2);
                if (pair.length != 2) continue;
                String value = URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
                if (pair[0].equals("state")) context.putIfAbsent("state", value);
                if (pair[0].equals("client_data")) {
                    try {
                        var metadata = JSON.readTree(Base64.getUrlDecoder().decode(value));
                        if (!properties.getPulse().resolve(properties.getCallbackPath()).equals(URI.create(metadata.path("ru").asText()))) throw new UniversityIdentityException();
                        String state = metadata.path("st").asText();
                        if (!state.isBlank()) context.putIfAbsent("state", state);
                    } catch (IOException | IllegalArgumentException invalid) { throw new UniversityIdentityException(); }
                }
            }
        }
    }
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int limit;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private Flow.Subscription subscription;
        LimitedBody(int limit) { this.limit = limit; }
        @Override public CompletionStage<byte[]> getBody() { return result; }
        @Override public void onSubscribe(Flow.Subscription value) { subscription = value; value.request(1); }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > limit - bytes.size()) {
                    subscription.cancel(); result.completeExceptionally(new UniversityIdentityException()); return;
                }
                byte[] part = new byte[buffer.remaining()]; buffer.get(part); bytes.writeBytes(part);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { result.completeExceptionally(new UniversityIdentityException()); }
        @Override public void onComplete() { result.complete(bytes.toByteArray()); }
    }

}
