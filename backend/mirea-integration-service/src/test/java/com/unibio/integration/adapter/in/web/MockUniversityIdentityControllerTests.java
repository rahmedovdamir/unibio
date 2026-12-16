package com.unibio.integration.adapter.in.web;

import com.unibio.integration.adapter.out.upstream.mock.MockUniversityIdentityAdapter;
import com.unibio.integration.adapter.out.upstream.mock.MockUniversityIdentityProperties;
import com.unibio.integration.application.port.in.StartUniversityLoginCommand;
import com.unibio.integration.application.service.UniversityIdentityApplicationService;
import com.unibio.integration.domain.model.UniversityLoginStart;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MockUniversityIdentityControllerTests {

    private static final URI CALLBACK = URI.create("http://localhost:8081/api/v1/auth/mirea/callback");

    private UniversityIdentityApplicationService identityService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        MockUniversityIdentityAdapter adapter = new MockUniversityIdentityAdapter(
                new MockUniversityIdentityProperties(),
                Clock.fixed(Instant.parse("2026-12-16T08:00:00Z"), ZoneOffset.UTC));
        identityService = new UniversityIdentityApplicationService(adapter);
        mockMvc = MockMvcBuilders.standaloneSetup(new MockUniversityIdentityController(identityService)).build();
    }

    @Test
    void redirectsOnlyToRegisteredIdentityCallbackWithOneTimeAuthorizationResponse() throws Exception {
        UniversityLoginStart start = identityService.start(new StartUniversityLoginCommand("state-123", CALLBACK));
        String requestId = start.authorizationUrl().substring(start.authorizationUrl().indexOf("request=") + 8);

        mockMvc.perform(get("/mock/sso/authorize").param("request", requestId))
                .andExpect(status().isFound())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Location", startsWith(CALLBACK + "?code=")))
                .andExpect(header().string("Location", containsString("&state=state-123")));
    }

    @Test
    void unknownMockRequestReturnsProblemWithoutRedirect() throws Exception {
        mockMvc.perform(get("/mock/sso/authorize").param("request", "unknown"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MOCK_LOGIN_REQUEST_INVALID"))
                .andExpect(header().doesNotExist("Location"));
    }
}
