package com.unibio.integration.adapter.in.grpc;

import com.unibio.integration.application.port.in.CompleteUniversityLoginCommand;
import com.unibio.integration.application.port.in.GetUniversityProfileQuery;
import com.unibio.integration.application.port.in.StartUniversityLoginCommand;
import com.unibio.integration.domain.model.IntegrationSource;
import com.unibio.integration.domain.model.UniversityLoginStart;
import com.unibio.integration.domain.model.UniversityProfile;
import com.unibio.integration.domain.model.VerifiedUniversityIdentity;
import com.unibio.integration.grpc.contract.CompleteLoginRequest;
import com.unibio.integration.grpc.contract.CompleteLoginResponse;
import com.unibio.integration.grpc.contract.GetVerifiedProfileRequest;
import com.unibio.integration.grpc.contract.GetVerifiedProfileResponse;
import com.unibio.integration.grpc.contract.StartLoginRequest;
import com.unibio.integration.grpc.contract.StartLoginResponse;
import com.unibio.integration.grpc.contract.UniversityIdentitySource;

import java.net.URI;

final class UniversityIdentityGrpcMapper {

    private UniversityIdentityGrpcMapper() {
    }

    static StartUniversityLoginCommand toCommand(StartLoginRequest request) {
        return new StartUniversityLoginCommand(request.getState(), URI.create(request.getRedirectUri()));
    }

    static CompleteUniversityLoginCommand toCommand(CompleteLoginRequest request) {
        return new CompleteUniversityLoginCommand(
                request.getAuthorizationCode(), request.getState(), URI.create(request.getRedirectUri()));
    }

    static GetUniversityProfileQuery toQuery(GetVerifiedProfileRequest request) {
        return new GetUniversityProfileQuery(
                request.getProfileReference(), request.getIssuer(), request.getExternalSubject());
    }

    static StartLoginResponse toProto(UniversityLoginStart result) {
        return StartLoginResponse.newBuilder()
                .setAuthorizationUrl(result.authorizationUrl())
                .setExpiresAtUnix(result.expiresAt().getEpochSecond())
                .build();
    }

    static CompleteLoginResponse toProto(VerifiedUniversityIdentity result) {
        return CompleteLoginResponse.newBuilder()
                .setIssuer(result.issuer())
                .setExternalSubject(result.externalSubject())
                .setProfileReference(result.profileReference())
                .setSource(toProto(result.source()))
                .build();
    }

    static GetVerifiedProfileResponse toProto(UniversityProfile result) {
        return GetVerifiedProfileResponse.newBuilder()
                .setDisplayName(result.displayName())
                .setSource(toProto(result.source()))
                .build();
    }

    private static UniversityIdentitySource toProto(IntegrationSource source) {
        if (source == IntegrationSource.MOCK) {
            return UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK;
        }
        throw new IllegalArgumentException("Only mock university identity is implemented");
    }
}
