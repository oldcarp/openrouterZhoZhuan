package com.openrouter.relay.adapter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.adapter.impl.OpenRouterAdapter;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class OpenRouterAdapterProvenanceTest {

    @Test
    void doesNotForwardAssistantModelProvenanceToUpstream() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        AtomicReference<String> upstreamBody = new AtomicReference<>();
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    Request request = chain.request();
                    Buffer buffer = new Buffer();
                    request.body().writeTo(buffer);
                    upstreamBody.set(buffer.readUtf8());
                    String responseJson = "{\"model\":\"provider-model\",\"choices\":[{\"index\":0,"
                            + "\"message\":{\"role\":\"assistant\",\"content\":\"ok\"},"
                            + "\"finish_reason\":\"stop\"}],"
                            + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":2,\"total_tokens\":3}}";
                    return new Response.Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ResponseBody.create(responseJson, MediaType.get("application/json")))
                            .build();
                })
                .build();
        RelayProperties properties = new RelayProperties();
        OpenRouterAdapter adapter = new OpenRouterAdapter(client, objectMapper, properties.getUpstream());
        ChatRequest request = ChatRequest.builder()
                .messages(List.of(Message.builder().role("assistant").content("previous")
                        .model("relay-alias").upstreamModel("provider-model").build()))
                .build();
        ModelInfo model = ModelInfo.builder().id("relay-alias").build();

        adapter.chat(model, request);

        JsonNode body = objectMapper.readTree(upstreamBody.get());
        JsonNode forwarded = body.path("messages").get(0);
        assertThat(forwarded.path("content").asText()).isEqualTo("previous");
        assertThat(forwarded.has("model")).isFalse();
        assertThat(forwarded.has("upstream_model")).isFalse();
    }
}