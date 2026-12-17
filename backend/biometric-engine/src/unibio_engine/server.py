import logging
import signal
import threading
from concurrent.futures import ThreadPoolExecutor

import grpc

from com.unibio.engine.v1 import biometric_engine_pb2_grpc as rpc
from unibio_engine.config import Settings
from unibio_engine.opencv_model import OpenCvModel
from unibio_engine.pipeline import MAX_REQUEST_BYTES, Pipeline
from unibio_engine.security import ServiceIdentityInterceptor
from unibio_engine.service import EngineService
from unibio_engine.synthetic import SyntheticModel


def create_server(settings: Settings) -> grpc.Server:
    model = (
        OpenCvModel(settings.model_dir, pad_enabled=settings.pad_provider == "minifasnet")
        if settings.provider == "opencv"
        else SyntheticModel()
    )
    pipeline = Pipeline(model)
    server = grpc.server(
        ThreadPoolExecutor(max_workers=settings.workers, thread_name_prefix="engine"),
        interceptors=[ServiceIdentityInterceptor(settings)],
        maximum_concurrent_rpcs=settings.workers,
        options=[
            ("grpc.max_receive_message_length", MAX_REQUEST_BYTES),
            ("grpc.max_send_message_length", 64 * 1024),
            ("grpc.max_metadata_size", 8 * 1024),
        ],
    )
    rpc.add_BiometricEngineServicer_to_server(EngineService(pipeline), server)
    return server


def bind_server(server: grpc.Server, settings: Settings) -> int:
    if settings.mtls is None:
        return server.add_insecure_port(settings.bind_address)
    material = settings.mtls
    credentials = grpc.ssl_server_credentials(
        [(material.key, material.certificate)], root_certificates=material.ca, require_client_auth=True
    )
    return server.add_secure_port(settings.bind_address, credentials)


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    settings = Settings.from_env()
    server = create_server(settings)
    if bind_server(server, settings) == 0:
        raise RuntimeError("Engine could not bind its private gRPC port")
    shutdown = threading.Event()
    for signum in (signal.SIGTERM, signal.SIGINT):
        signal.signal(signum, lambda *_: shutdown.set())
    server.start()
    logging.info("Engine ready: provider=%s; inference target=CPU", settings.provider)
    shutdown.wait()
    server.stop(grace=5).wait()


if __name__ == "__main__":
    main()
