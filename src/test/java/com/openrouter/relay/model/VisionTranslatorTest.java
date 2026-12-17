package com.openrouter.relay.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class VisionTranslatorTest {

    private static Message messageWithParts(ContentPart... parts) {
        return Message.builder()
                .role("user")
                .contentParts(List.of(parts))
                .build();
    }

    private static ContentPart textPart() {
        return ContentPart.builder().type("text").build();
    }

    private static ContentPart imagePart() {
        return ContentPart.builder().type("image").build();
    }

    private static ContentPart imageUrlPart() {
        return ContentPart.builder()
                .type("image_url")
                .imageUrl(ImageUrl.builder().url("https://example.com/image.png").build())
                .build();
    }

    private static ContentPart videoUrlPart() {
        return ContentPart.builder()
                .type("video_url")
                .videoUrl(ContentPart.VideoUrl.builder().url("https://example.com/video.mp4").build())
                .build();
    }

    private static ContentPart audioPart() {
        return ContentPart.builder().type("audio").build();
    }

    private static ContentPart audioUrlPart() {
        return ContentPart.builder()
                .type("audio_url")
                .audioUrl(ContentPart.AudioUrl.builder().url("https://example.com/audio.mp3").build())
                .build();
    }

    private static Message textOnlyMessage() {
        return messageWithParts(textPart());
    }

    @Test
    void replacesAllMediaContentPartsWithSingleTextPart() {
        List<ContentPart> mediaParts = List.of(
                imagePart(),
                imageUrlPart(),
                videoUrlPart(),
                audioPart(),
                audioUrlPart());

        List<Message> result = VisionTranslator.translateImages(
                List.of(messageWithParts(mediaParts.toArray(new ContentPart[0]))), "describe this media");

        assertThat(result).hasSize(1);
        Message translated = result.get(0);
        assertThat(translated.getRole()).isEqualTo("user");
        assertThat(translated.getContent()).isEqualTo("describe this media");
    }

    @Test
    void keepsMessagesWithoutMediaPartsUnchanged() {
        List<Message> input = List.of(textOnlyMessage(), Message.builder().role("user").content("plain text").build());

        List<Message> result = VisionTranslator.translateImages(input, "describe this media");

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getContentParts())
                .extracting(ContentPart::getType)
                .containsExactly("text");
        assertThat(result.get(0).getRole()).isEqualTo("user");
        assertThat(result.get(1).getContent()).isEqualTo("plain text");
    }

    @Test
    void returnsEmptyResultForEmptyMessages() {
        assertThat(VisionTranslator.translateImages(List.of(), "describe this media")).isEmpty();
    }

    @Test
    void doesNotMutateInputMessagesOnTranslate() {
        Message mediaMessage = messageWithParts(imagePart(), imageUrlPart());
        List<Message> input = List.of(mediaMessage);

        List<Message> result = VisionTranslator.translateImages(input, "describe this media");

        assertThat(result).isNotSameAs(input);
        assertThat(input.get(0).getContentParts())
                .extracting(ContentPart::getType)
                .containsExactly("image", "image_url");
    }

    @Test
    void needsTranslationReturnsTrueWhenAnyMediaPartPresent() {
        assertThat(VisionTranslator.needsTranslation(List.of(messageWithParts(imagePart()))))
                .isTrue();
    }

    @Test
    void needsTranslationReturnsFalseWhenNoMediaPartPresent() {
        assertThat(VisionTranslator.needsTranslation(List.of(textOnlyMessage())))
                .isFalse();
    }

    @Test
    void needsTranslationReturnsFalseForNullMessages() {
        assertThat(VisionTranslator.needsTranslation(null)).isFalse();
    }

    @Test
    void needsTranslationDoesNotMutateMessages() {
        List<Message> input = List.of(messageWithParts(imagePart()));

        VisionTranslator.needsTranslation(input);

        assertThat(input.get(0).getContentParts())
                .extracting(ContentPart::getType)
                .containsExactly("image");
    }
}
