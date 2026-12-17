import time

import grpc
import jwt

from unibio_engine.config import Settings


class ServiceIdentityInterceptor(grpc.ServerInterceptor):
    def __init__(self, settings: Settings) -> None:
        self.settings = settings

    def intercept_service(self, continuation, handler_call_details):
        handler = continuation(handler_call_details)
        if handler is None:
            return None
        metadata = handler_call_details.invocation_metadata

        def authenticated(request, context):
            subject = self.settings.subject
            if self.settings.mtls is not None:
                names = context.auth_context().get("x509_subject_alternative_name", ())
                if b"spiffe://unibio.mock/biometric-service" in names:
                    subject = "biometric-service"
                elif (
                    b"spiffe://unibio.mock/biometric-engine-probe" in names
                    and handler_call_details.method == "/unibio.engine.v1.BiometricEngine/GetModelInfo"
                ):
                    subject = "biometric-engine-probe"
                else:
                    context.abort(grpc.StatusCode.PERMISSION_DENIED, "TLS peer is not authorized")
            values = [value for key, value in metadata if key == "authorization"]
            if len(values) != 1 or not values[0].startswith("Bearer "):
                context.abort(grpc.StatusCode.UNAUTHENTICATED, "Service identity is required")
            try:
                claims = jwt.decode(
                    values[0][7:],
                    self.settings.signing_key,
                    algorithms=["HS256"],
                    issuer=self.settings.issuer,
                    audience=self.settings.audience,
                    options={"require": ["iss", "aud", "sub", "iat", "exp"]},
                )
                issued, expires = claims["iat"], claims["exp"]
                if (
                    type(issued) is not int
                    or type(expires) is not int
                    or not 0 < expires - issued <= 60
                    or issued > time.time()
                ):
                    raise jwt.InvalidTokenError()
            except (jwt.InvalidTokenError, TypeError, ValueError):
                context.abort(grpc.StatusCode.UNAUTHENTICATED, "Service identity is invalid")
            if claims["sub"] != subject:
                context.abort(grpc.StatusCode.PERMISSION_DENIED, "Service is not authorized")
            remaining = context.time_remaining()
            if remaining is None or remaining > 30:
                context.abort(
                    grpc.StatusCode.INVALID_ARGUMENT, "A deadline of at most 30 seconds is required"
                )
            if not context.is_active():
                context.abort(grpc.StatusCode.DEADLINE_EXCEEDED, "Deadline expired")
            return handler.unary_unary(request, context)

        return grpc.unary_unary_rpc_method_handler(
            authenticated,
            request_deserializer=handler.request_deserializer,
            response_serializer=handler.response_serializer,
        )
