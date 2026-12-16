import logging

import grpc

from com.unibio.engine.v1 import biometric_engine_pb2 as pb
from com.unibio.engine.v1 import biometric_engine_pb2_grpc as rpc
from unibio_engine.pipeline import (
    MAX_FRAMES,
    MAX_IMAGE_BYTES,
    MAX_REQUEST_BYTES,
    IncompatibleModel,
    InvalidInput,
    Pipeline,
    PresentationDecision,
)

logger = logging.getLogger(__name__)


class EngineService(rpc.BiometricEngineServicer):
    def __init__(self, pipeline: Pipeline) -> None:
        self.pipeline = pipeline
        self.model = pipeline.model
        self.source = {"MOCK": pb.ENGINE_SOURCE_MOCK, "LOCAL_TEST": pb.ENGINE_SOURCE_LOCAL_TEST}[
            self.model.source
        ]

    def Extract(self, request, context):
        def extract():
            result = self.pipeline.extract(request.image, request.model_version)
            return pb.ExtractResponse(
                embedding=result.embedding,
                model_version=self.model.model_version,
                quality_score=result.quality_score,
                quality_passed=result.quality_passed,
                source=self.source,
            )

        return self._call(context, extract)

    def EvaluatePresentation(self, request, context):
        def evaluate():
            result = self.pipeline.evaluate_presentation(
                request.frames, request.challenge_context, request.pad_model_version
            )
            decisions = {
                PresentationDecision.PASS: pb.PresentationResponse.DECISION_PASS,
                PresentationDecision.FAIL: pb.PresentationResponse.DECISION_FAIL,
                PresentationDecision.INCONCLUSIVE: pb.PresentationResponse.DECISION_INCONCLUSIVE,
            }
            return pb.PresentationResponse(
                decision=decisions[result], pad_model_version=self.model.pad_model_version, source=self.source
            )

        return self._call(context, evaluate)

    def Compare(self, request, context):
        def compare():
            if request.reference.source != self.source or request.probe.source != self.source:
                raise IncompatibleModel("Embedding source is incompatible with the selected provider")
            score = self.pipeline.compare(
                request.reference.values,
                request.probe.values,
                request.reference.model_version,
                request.probe.model_version,
            )
            return pb.CompareResponse(
                similarity=score, model_version=self.model.model_version, source=self.source
            )

        return self._call(context, compare)

    def GetModelInfo(self, request, context):
        return pb.GetModelInfoResponse(
            ready=True,
            model_version=self.model.model_version,
            pad_model_version=self.model.pad_model_version,
            embedding_dimension=self.model.dimension,
            source=self.source,
            max_request_bytes=MAX_REQUEST_BYTES,
            max_frames=MAX_FRAMES,
            max_image_bytes=MAX_IMAGE_BYTES,
            pad_available=self.model.pad_available,
            provider=self.model.provider,
        )

    @staticmethod
    def _call(context, action):
        try:
            result = action()
        except InvalidInput as exception:
            context.abort(grpc.StatusCode.INVALID_ARGUMENT, str(exception))
        except IncompatibleModel as exception:
            context.abort(grpc.StatusCode.FAILED_PRECONDITION, str(exception))
        except Exception as exception:
            logger.error("Engine computation failed: type=%s", type(exception).__name__)
            context.abort(grpc.StatusCode.INTERNAL, "Computation failed")
        if not context.is_active():
            context.abort(grpc.StatusCode.DEADLINE_EXCEEDED, "Deadline expired")
        return result
