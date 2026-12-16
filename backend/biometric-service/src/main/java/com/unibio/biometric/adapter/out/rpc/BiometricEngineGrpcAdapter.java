package com.unibio.biometric.adapter.out.rpc;

import com.google.protobuf.ByteString;
import com.unibio.biometric.application.port.BiometricEnginePort;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.engine.grpc.contract.BiometricEngineGrpc;
import com.unibio.engine.grpc.contract.CompareRequest;
import com.unibio.engine.grpc.contract.EngineSource;
import com.unibio.engine.grpc.contract.ExtractRequest;
import com.unibio.engine.grpc.contract.GetModelInfoRequest;
import com.unibio.engine.grpc.contract.PresentationRequest;
import com.unibio.engine.grpc.contract.VersionedEmbedding;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import static com.unibio.biometric.domain.BiometricException.Code.*;

@Component
@RequiredArgsConstructor
public class BiometricEngineGrpcAdapter implements BiometricEnginePort {
    private final BiometricEngineGrpc.BiometricEngineBlockingStub stub;
    @Override public ModelInfo modelInfo() {
        return call(() -> {
            var value = client().getModelInfo(GetModelInfoRequest.getDefaultInstance());
            if (!value.getReady()) throw new BiometricException(DEPENDENCY_UNAVAILABLE);
            return new ModelInfo(value.getModelVersion(), value.getPadModelVersion(), value.getEmbeddingDimension(), source(value.getSource()));
        });
    }
    @Override public Extracted extract(byte[] image, String version) {
        return call(() -> {
            var value = client().extract(ExtractRequest.newBuilder().setImage(ByteString.copyFrom(image)).setModelVersion(version).build());
            float[] vector = new float[value.getEmbeddingCount()];
            for (int i = 0; i < vector.length; i++) vector[i] = value.getEmbedding(i);
            return new Extracted(vector, value.getQualityPassed(), value.getModelVersion(), source(value.getSource()));
        });
    }
    @Override public Presentation evaluate(List<byte[]> frames, String context, String version) {
        return call(() -> {
            var builder = PresentationRequest.newBuilder().setChallengeContext(context).setPadModelVersion(version);
            frames.forEach(frame -> builder.addFrames(ByteString.copyFrom(frame)));
            var value = client().evaluatePresentation(builder.build());
            String decision = switch (value.getDecision()) {
                case DECISION_PASS -> "PASS";
                case DECISION_FAIL -> "FAIL";
                default -> "INCONCLUSIVE";
            };
            return new Presentation(decision, value.getPadModelVersion(), source(value.getSource()));
        });
    }
    @Override public Comparison compare(float[] reference, float[] probe, String version, String source) {
        return call(() -> {
            var value = client().compare(CompareRequest.newBuilder().setReference(vector(reference, version, source))
                    .setProbe(vector(probe, version, source)).build());
            return new Comparison(value.getSimilarity(), value.getModelVersion(), source(value.getSource()));
        });
    }
    private BiometricEngineGrpc.BiometricEngineBlockingStub client() { return stub.withDeadlineAfter(3, TimeUnit.SECONDS); }
    private static VersionedEmbedding vector(float[] values, String version, String source) {
        var builder = VersionedEmbedding.newBuilder().setModelVersion(version).setSource(switch (source) {
            case "MOCK" -> EngineSource.ENGINE_SOURCE_MOCK;
            case "LOCAL_TEST" -> EngineSource.ENGINE_SOURCE_LOCAL_TEST;
            default -> throw new BiometricException(MODEL_MISMATCH);
        });
        for (float value : values) builder.addValues(value);
        return builder.build();
    }
    private static String source(EngineSource source) {
        return switch (source) {
            case ENGINE_SOURCE_MOCK -> "MOCK";
            case ENGINE_SOURCE_LOCAL_TEST -> "LOCAL_TEST";
            default -> throw new BiometricException(MODEL_MISMATCH);
        };
    }
    private static <T> T call(Supplier<T> request) {
        try { return request.get(); }
        catch (StatusRuntimeException exception) {
            throw new BiometricException(exception.getStatus().getCode() == Status.Code.FAILED_PRECONDITION
                    ? MODEL_MISMATCH : DEPENDENCY_UNAVAILABLE);
        }
    }
}
