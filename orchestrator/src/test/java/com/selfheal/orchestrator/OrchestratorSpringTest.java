package com.selfheal.orchestrator;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Starts the whole application (without Docker, records database or mail server) and
 * checks the wiring and the access rules of config/SecurityConfig.
 */
@SpringBootTest(properties = {
        "selfheal.security.admin-password=test-admin-password",
        "selfheal.security.control-token=test-control-token-0123456789",
        "selfheal.security.api-token=test-api-token-0123456789",
        "selfheal.records.enabled=false",
        "selfheal.docker.url=http://127.0.0.1:1",
        "selfheal.gateway.control-url=http://127.0.0.1:1",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration"
})
@AutoConfigureMockMvc
class OrchestratorSpringTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void statusApiNeedsALoginOrAToken() throws Exception {
        mvc.perform(get("/api/v1/health")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/health").header("X-Api-Token", "wrong")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/health").header("X-Api-Token", "test-api-token-0123456789"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").exists())
                .andExpect(jsonPath("$.shared_failure_brake.engaged").value(false));
    }

    @Test
    void apiTokenIsReadOnly() throws Exception {
        mvc.perform(post("/api/v1/brake/resume").header("X-Api-Token", "test-api-token-0123456789"))
                .andExpect(status().isForbidden());
    }

    @Test
    void viewerCannotUseChaos() throws Exception {
        mvc.perform(post("/api/v1/chaos/crash/selfheal-x-1").with(user("viewer").roles("VIEWER")).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void chaosIsOffByDefault() throws Exception {
        mvc.perform(post("/api/v1/chaos/crash/selfheal-x-1").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().isConflict());
    }

    @Test
    void unknownServiceIs404() throws Exception {
        mvc.perform(get("/api/v1/services/nope").with(user("viewer").roles("VIEWER")))
                .andExpect(status().isNotFound());
    }

    @Test
    void metricsEndpointNeedsTheControlToken() throws Exception {
        String body = "{\"window_ms\":2000,\"instances\":[{\"id\":\"selfheal-x-1\",\"requests\":3,\"errors\":0,\"total_ms\":30,\"max_ms\":12}]}";
        mvc.perform(post("/internal/metrics").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/metrics").header("X-Control-Token", "test-control-token-0123456789")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(1));
    }

    @Test
    void dashboardRedirectsToLoginAndLoginPageIsOpen() throws Exception {
        mvc.perform(get("/")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/login.html")).andExpect(status().isOk());
    }

    @Test
    void securityHeadersAreSent() throws Exception {
        mvc.perform(get("/login.html"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Content-Security-Policy", org.hamcrest.Matchers.containsString("default-src 'self'")));
    }
}
