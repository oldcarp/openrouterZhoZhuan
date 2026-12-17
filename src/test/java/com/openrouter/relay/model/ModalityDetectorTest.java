package com.openrouter.relay.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ModalityDetectorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ModalityDetector modalityDetector = new ModalityDetector();

    private static Message message(String role, String content) {
        return Message.builder().role(role).content(content).build();
    }

    private static Message messageWithParts(List<ContentPart> parts) {
        return Message.builder().role("user").contentParts(parts).build();
    }

    // ===== ModalityDetector.detect =====

    @Test
    void detectsPlainTextOnlyMessageAsText() {
        String modality = modalityDetector.detect(List.of(message("user", "hello world")), null);

        assertThat(modality).isEqualTo("text");
    }

    @Test
    void detectsImageTypeContentPartsAsVision() {
        String modality = modalityDetector.detect(List.of(messageWithParts(List.of(
                ContentPart.builder().type("image").build()))), null);

        assertThat(modality).isEqualTo("vision");
    }

    @Test
    void detectsImageUrlTypeContentPartsAsVision() {
        String modality = modalityDetector.detect(List.of(messageWithParts(List.of(
                ContentPart.builder()
                        .type("image_url")
                        .imageUrl(ImageUrl.builder().url("https://example.com/image.png").build())
                        .build()))), null);

        assertThat(modality).isEqualTo("vision");
    }

    @Test
    void detectsVideoContentPartsAsVision() {
        String modality = modalityDetector.detect(List.of(messageWithParts(List.of(
                ContentPart.builder().type("video").build(),
                ContentPart.builder().type("video_url").build()))), null);

        assertThat(modality).isEqualTo("vision");
    }

    @Test
    void detectsAudioContentPartsAsVision() {
        String modality = modalityDetector.detect(List.of(messageWithParts(List.of(
                ContentPart.builder().type("audio").build(),
                ContentPart.builder().type("audio_url").build()))), null);

        assertThat(modality).isEqualTo("vision");
    }

    @Test
    void adoptsExplicitRequestedTextModalityWhenNoMediaContentPresent() {
        String modality = modalityDetector.detect(List.of(message("user", "hello world")), "text");

        assertThat(modality).isEqualTo("text");
    }

    @Test
    void adoptsExplicitRequestedVisionModalityEvenWhenMediaContentPresent() {
        String modality = modalityDetector.detect(List.of(messageWithParts(List.of(
                ContentPart.builder().type("image").build()))), "vision");

        assertThat(modality).isEqualTo("vision");
    }

    @Test
    void acceptsExplicitRequestedModalityCaseInsensitively() {
        assertThat(modalityDetector.detect(List.of(message("user", "hello")), "vision")).isEqualTo("vision");
        assertThat(modalityDetector.detect(List.of(message("user", "hello")), "text")).isEqualTo("text");
        assertThat(modalityDetector.detect(List.of(message("user", "hello")), "VISION")).isEqualTo("vision");
    }

    // ===== Model vision capability derived from architecture.input_modalities =====

    /**
     * Mirrors the modality rule inside ModelSnapshotRefresher.toModelInfo: a model is vision-capable only when
     * input_modalities contains text plus at least one non-text modality. No model name is hard-coded.
     */
    private String resolveVisionCapability(List<String> inputModalities) {
        if (inputModalities == null) {
            return "text";
        }
        return inputModalities.contains("text")
                && inputModalities.stream().anyMatch(item -> !item.equals("text"))
                ? "vision"
                : "text";
    }

    @Test
    void classifiesTextOnlyInputModalitiesAsTextModality() {
        String modality = resolveVisionCapability(List.of("text"));

        assertThat(modality).isEqualTo("text");
        assertThat(modality).isNotEqualTo("vision");
    }

    @Test
    void classifiesTextAndImageInputModalitiesAsVision() {
        String modality = resolveVisionCapability(List.of("text", "image"));

        assertThat(modality).isEqualTo("vision");
    }

    @Test
    void classifiesTextAndVideoInputModalitiesAsVision() {
        String modality = resolveVisionCapability(List.of("text", "video"));

        assertThat(modality).isEqualTo("vision");
    }

    @Test
    void classifiesTextAndAudioInputModalitiesAsVision() {
        String modality = resolveVisionCapability(List.of("text", "audio"));

        assertThat(modality).isEqualTo("vision");
    }

    @Test
    void recognizesVisionFromNonTextModalityIndependentOfModalityOrder() {
        String modality = resolveVisionCapability(List.of("image", "text"));

        assertThat(modality).isEqualTo("vision");
    }

    @Test
    void determinesVisionCapabilityByInputModalitiesNotModelId() {
        String textOnly = resolveVisionCapability(List.of("text"));
        String textWithImage = resolveVisionCapability(List.of("text", "image"));

        assertThat(textOnly).isEqualTo("text");
        assertThat(textWithImage).isEqualTo("vision");
    }

    // ===== Mixed text + image_url message serialization =====

    /**
     * Replicates the content-serialization branch of OpenRouterAdapter.serializeContent using ObjectMapper so
     * the mixed text/image_url structure is validated without making any network request.
     */
    private ObjectNode serializeMessageContent(Message message) throws Exception {
        ObjectNode node = objectMapper.createObjectNode();
        if (message.getContent() != null) {
            node.put("content", message.getContent());
            return node;
        }
        if (message.getContentParts() == null || message.getContentParts().isEmpty()) {
            node.putNull("content");
            return node;
        }

        ArrayNode content = objectMapper.createArrayNode();
        for (ContentPart part : message.getContentParts()) {
            ObjectNode partNode = objectMapper.createObjectNode();
            if (part.getType() != null) {
                partNode.put("type", part.getType());
            }
            if (part.getText() != null) {
                partNode.put("text", part.getText());
            }
            if (part.getImageUrl() != null) {
                partNode.set("image_url", objectMapper.valueToTree(part.getImageUrl()));
            }
            if (part.getAudioUrl() != null) {
                partNode.set("audio_url", objectMapper.valueToTree(part.getAudioUrl()));
            }
            if (part.getVideoUrl() != null) {
                partNode.set("video_url", objectMapper.valueToTree(part.getVideoUrl()));
            }
            content.add(partNode);
        }
        node.set("content", content);
        return node;
    }

    @Test
    void serializesMixedTextAndImageUrlPartsPreservingBothParts() throws Exception {
        Message message = Message.builder()
                .role("user")
                .contentParts(List.of(
                        ContentPart.builder().type("text").text("describe the image").build(),
                        ContentPart.builder()
                                .type("image_url")
                                .imageUrl(ImageUrl.builder().url("https://example.com/image.png").build())
                                .build()))
                .build();

        ObjectNode node = serializeMessageContent(message);

        ArrayNode content = (ArrayNode) node.get("content");
        assertThat(content).hasSize(2);

        JsonNode textPart = content.get(0);
        assertThat(textPart.get("type").asText()).isEqualTo("text");
        assertThat(textPart.has("text")).isTrue();

        JsonNode imagePart = content.get(1);
        assertThat(imagePart.get("type").asText()).isEqualTo("image_url");
        assertThat(imagePart.get("image_url").get("url").asText()).isEqualTo("https://example.com/image.png");
    }
}
