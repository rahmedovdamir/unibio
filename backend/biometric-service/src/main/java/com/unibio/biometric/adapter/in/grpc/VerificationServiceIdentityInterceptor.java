package com.unibio.biometric.adapter.in.grpc;

import io.grpc.Metadata;
import io.grpc.Grpc;
import io.grpc.Context;
import io.grpc.Contexts;
import javax.net.ssl.SSLSession;
import java.security.cert.X509Certificate;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import org.springframework.beans.factory.annotation.Value;
import com.unibio.verification.grpc.contract.VerificationServiceGrpc;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

import javax.crypto.spec.SecretKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;

@Component
public class VerificationServiceIdentityInterceptor implements ServerInterceptor {
    static final Context.Key<String> DISPATCH_TRACE = Context.key("unibio-dispatch-traceparent");
    private static final Metadata.Key<String> TRACEPARENT = Metadata.Key.of("traceparent", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    public static final String MOCK_AUTHORIZER_KEY = "bG9jYWwtZGlzcGF0Y2gtYXV0aG9yaXplci1rZXktMzItYnl0ZXM=";
    public static final String MOCK_ATTENDANCE_KEY = "bG9jYWwtYmlvbWV0cmljLXNlcnZpY2UtaWRlbnRpdHkta2V5LTMyLWJ5dGVz";
    private final boolean requireMtls;
    private final JwtDecoder attendance;
    private final JwtDecoder integration;

    public VerificationServiceIdentityInterceptor(@Value("${biometric.internal.signing-key}") String attendanceKey,
                                                 @Value("${biometric.internal.authorizer-key}") String integrationKey,
                                                 @Value("${biometric.internal.mtls-required:false}") boolean requireMtls,
                                                 Clock clock) {
        this.requireMtls = requireMtls;
        if (requireMtls && (usesMockKey(attendanceKey) || usesMockKey(integrationKey))) {
            throw new IllegalArgumentException("Verification mTLS requires non-default caller keys");
        }
        if (java.security.MessageDigest.isEqual(Base64.getDecoder().decode(attendanceKey), Base64.getDecoder().decode(integrationKey))) {
            throw new IllegalArgumentException("Verification callers require different keys");
        }
        attendance = decoder(attendanceKey, clock, "biometric-service", null);
        integration = decoder(integrationKey, clock, "biometric-dispatch", "attendance.finalize");
    }

    private static boolean usesMockKey(String encoded) {
        byte[] key = Base64.getDecoder().decode(encoded);
        return java.security.MessageDigest.isEqual(key, Base64.getDecoder().decode(MOCK_ATTENDANCE_KEY))
                || java.security.MessageDigest.isEqual(key, Base64.getDecoder().decode(MOCK_AUTHORIZER_KEY));
    }

    private static JwtDecoder decoder(String encodedKey, Clock clock, String audience, String purpose) {
        byte[] key = Base64.getDecoder().decode(encodedKey);
        if (key.length < 32) throw new IllegalArgumentException("Service identity key is too short");
        var tokens = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256")).macAlgorithm(MacAlgorithm.HS256).build();
        tokens.setJwtValidator(jwt -> {
            Instant now = Instant.now(clock), issued = jwt.getIssuedAt(), expires = jwt.getExpiresAt();
            boolean valid = "unibio-internal".equals(jwt.getClaimAsString("iss"))
                    && java.util.List.of(audience).equals(jwt.getAudience()) && issued != null && expires != null
                    && (purpose == null || purpose.equals(jwt.getClaimAsString("purpose")))
                    && !issued.isAfter(now) && now.isBefore(expires) && expires.isAfter(issued)
                    && !expires.isAfter(issued.plusSeconds(60));
            return valid ? OAuth2TokenValidatorResult.success() : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        });
        return tokens;
    }
    @Override public <Q, S> ServerCall.Listener<Q> interceptCall(ServerCall<Q, S> call, Metadata headers, ServerCallHandler<Q, S> next) {
        String method = call.getMethodDescriptor().getFullMethodName();
        boolean finalizing = VerificationServiceGrpc.getAuthorizeDispatchMethod().getFullMethodName().equals(method);
        boolean attendanceMethod = VerificationServiceGrpc.getCreateChallengeMethod().getFullMethodName().equals(method)
                || VerificationServiceGrpc.getConsumeGrantMethod().getFullMethodName().equals(method);
        String subject;
        try {
            var values = headers.getAll(AUTHORIZATION);
            if (values == null) throw new IllegalArgumentException();
            var iterator = values.iterator();
            String value = iterator.next();
            if (iterator.hasNext() || !value.startsWith("Bearer ")) throw new IllegalArgumentException();
            if (value.length() > 4096) throw new IllegalArgumentException();
            subject = (finalizing ? integration : attendance).decode(value.substring(7)).getSubject();
        } catch (RuntimeException exception) {
            call.close(Status.UNAUTHENTICATED.withDescription("Service identity is invalid"), new Metadata());
            return new ServerCall.Listener<>() {};
        }
        if (!(finalizing ? "mirea-integration-service".equals(subject)
                : attendanceMethod && "attendance-service".equals(subject))) {
            call.close(Status.PERMISSION_DENIED.withDescription("Service is not authorized"), new Metadata());
            return new ServerCall.Listener<>() {};
        }
        if (requireMtls && !peerMatches(call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION), subject)) {
            call.close(Status.PERMISSION_DENIED.withDescription("TLS peer does not match service identity"), new Metadata());
            return new ServerCall.Listener<>() {};
        }
        if (finalizing) {
            String trace = traceparent(headers);
            if (trace != null) return Contexts.interceptCall(Context.current().withValue(DISPATCH_TRACE, trace), call, headers, next);
        }
        return next.startCall(call, headers);
    }

    public static String traceparent(Metadata headers) {
        var all = headers.getAll(TRACEPARENT);
        if (all == null) return null;
        var values = all.iterator();
        if (!values.hasNext()) return null;
        String value = values.next();
        if (values.hasNext() || !value.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
                || value.substring(3, 35).equals("0".repeat(32))
                || value.substring(36, 52).equals("0".repeat(16))) return null;
        return value;
    }

    private static boolean peerMatches(SSLSession tls, String caller) {
        if (tls == null) return false;
        try {
            var cert = (X509Certificate) tls.getPeerCertificates()[0];
            var sans = cert.getSubjectAlternativeNames();
            if (sans == null) return false;
            String name = "spiffe://unibio.mock/" + caller;
            return sans.stream().filter(san -> Integer.valueOf(6).equals(san.getFirst()))
                    .map(san -> san.get(1)).toList().equals(java.util.List.of(name));
        } catch (Exception invalid) {
            return false;
        }
    }
}
