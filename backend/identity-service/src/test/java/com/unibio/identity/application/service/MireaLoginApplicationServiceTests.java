package com.unibio.identity.application.service;

import com.unibio.identity.AbstractIdentityComponentTest;
import com.unibio.identity.application.model.AuthenticatedUser;
import com.unibio.identity.application.port.in.CompleteMireaLoginUseCase.CompleteMireaLoginCommand;
import com.unibio.identity.application.port.in.CompleteMireaLoginUseCase.MireaLoginCompletion;
import com.unibio.identity.application.port.in.StartMireaLoginUseCase.MireaLoginStart;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

class MireaLoginApplicationServiceTests extends AbstractIdentityComponentTest {

    @Autowired
    private MireaLoginApplicationService loginService;

    @Autowired
    private SessionApplicationService sessionService;

    @Test
    void repeatedExternalLoginKeepsInternalUuidAndRotatesSession() {
        registerMockCode("first-code", "mock.issuer", "stable-subject", "Mock Student");
        registerMockCode("second-code", "mock.issuer", "stable-subject", "Mock Student");

        MireaLoginCompletion first = complete("first-code");
        AuthenticatedUser firstUser = sessionService.resolve(first.sessionToken()).orElseThrow();
        MireaLoginCompletion second = complete("second-code");
        AuthenticatedUser secondUser = sessionService.resolve(second.sessionToken()).orElseThrow();

        assertThat(secondUser.user().id()).isEqualTo(firstUser.user().id());
        assertThat(second.sessionToken()).isNotEqualTo(first.sessionToken());
        assertThat(sessionService.resolve(first.sessionToken())).isEmpty();
    }

    @Test
    void differentIssuerSubjectPairsCreateDifferentInternalUuids() {
        registerMockCode("first-code", "mock.issuer", "subject-one", "First Student");
        registerMockCode("second-code", "mock.issuer", "subject-two", "Second Student");
        registerMockCode("third-code", "other.issuer", "subject-one", "Third Student");

        AuthenticatedUser first = sessionService.resolve(complete("first-code").sessionToken()).orElseThrow();
        AuthenticatedUser second = sessionService.resolve(complete("second-code").sessionToken()).orElseThrow();
        AuthenticatedUser third = sessionService.resolve(complete("third-code").sessionToken()).orElseThrow();

        assertThat(first.user().id()).isNotIn(second.user().id(), third.user().id());
        assertThat(second.user().id()).isNotEqualTo(third.user().id());
    }

    private MireaLoginCompletion complete(String code) {
        MireaLoginStart start = loginService.start();
        return loginService.complete(new CompleteMireaLoginCommand(
                lastState.get(), code, start.browserBinding()));
    }
}
