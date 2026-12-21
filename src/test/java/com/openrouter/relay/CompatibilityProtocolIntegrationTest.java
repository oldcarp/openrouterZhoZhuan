package com.openrouter.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = RelayApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:sqlite:target/compat-protocol-test.db",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "relay.refresh.enabled=false",
                "relay.governance.enabled=false",
                "relay.governance.snapshot.enabled=false",
                "relay.rate-limit.ip-rpm=1000",
                "relay.compat.anonymous-loopback=true",
                "relay.compat.local-token=ork_integration_local_token_123456"
        })
class CompatibilityProtocolIntegrationTest {

    private static final String TOKEN = "ork_integration_local_token_123456";

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Test
    void exposesOllamaTagsAnonymouslyOnLoopbackAndRequiresKeyForExternalProtocols() {
        ResponseEntity<String> tags = rest.getForEntity(url("/api/tags"), String.class);
        assertThat(tags.getStatusCode().value()).isEqualTo(200);
        assertThat(tags.getBody()).contains("\"models\"");
        assertThat(rest.getForEntity(url("/api/version"), String.class).getStatusCode().value())
                .isEqualTo(200);

        assertThat(rest.getForEntity(url("/v1beta/models"), String.class).getStatusCode().value())
                .isEqualTo(401);
        HttpHeaders gemini = new HttpHeaders();
        gemini.set("x-goog-api-key", TOKEN);
        ResponseEntity<String> geminiModels = rest.exchange(url("/v1beta/models"), HttpMethod.GET,
                new HttpEntity<>(gemini), String.class);
        assertThat(geminiModels.getStatusCode().value()).isEqualTo(200);
        assertThat(geminiModels.getBody()).contains("models/");
    }

    @Test
    void acceptsOpenAiAnthropicAndAzureAuthenticationHeaders() {
        HttpHeaders openAi = new HttpHeaders();
        openAi.set("x-api-key", TOKEN);
        assertThat(rest.exchange(url("/v1/models"), HttpMethod.GET,
                new HttpEntity<>(openAi), String.class).getStatusCode().value()).isEqualTo(200);

        assertThat(rest.getForEntity(url("/v1/models?key=" + TOKEN), String.class)
                .getStatusCode().value()).isEqualTo(200);

        HttpHeaders anthropic = new HttpHeaders();
        anthropic.setContentType(MediaType.APPLICATION_JSON);
        anthropic.set("x-api-key", TOKEN);
        ResponseEntity<String> messages = rest.exchange(url("/v1/messages"), HttpMethod.POST,
                new HttpEntity<>("{\"model\":\"claude\",\"max_tokens\":8,\"messages\":[]}",
                        anthropic), String.class);
        assertThat(messages.getStatusCode().value()).isEqualTo(400);
        assertThat(messages.getBody()).contains("\"type\":\"error\"");

        HttpHeaders azure = new HttpHeaders();
        azure.setContentType(MediaType.APPLICATION_JSON);
        azure.set("api-key", TOKEN);
        ResponseEntity<String> chat = rest.exchange(
                url("/openai/deployments/gpt-4o/chat/completions"), HttpMethod.POST,
                new HttpEntity<>("{}", azure), String.class);
        assertThat(chat.getStatusCode().value()).isEqualTo(400);
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }
}
