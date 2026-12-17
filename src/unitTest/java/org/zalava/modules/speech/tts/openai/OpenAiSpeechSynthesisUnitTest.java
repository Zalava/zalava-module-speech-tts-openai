package org.zalava.modules.speech.tts.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.zalava.api.FactorySecretAccess;
import org.zalava.api.ZalavaServiceFactoryContext;
import org.zalava.api.extensions.speech.SpeechAudioFormat;
import org.zalava.api.extensions.speech.SpeechException;
import org.zalava.api.extensions.speech.SpeechSynthesis;

class OpenAiSpeechSynthesisUnitTest {

  private static final SpeechAudioFormat WAV_24K = new SpeechAudioFormat("wav", "pcm", 24_000);

  @Test
  void appliesDefaultsForNullAndEmptyContext() {
    OpenAiSpeechSynthesisConfiguration fromNull = OpenAiSpeechSynthesisConfiguration.from(null);
    assertThat(fromNull.speechEndpoint())
        .isEqualTo(URI.create("https://api.openai.com/v1/audio/speech"));
    assertThat(fromNull.apiKey()).isEmpty();
    assertThat(fromNull.model()).isEqualTo("gpt-4o-mini-tts");
    assertThat(fromNull.voice()).isEqualTo("coral");
    assertThat(fromNull.instructions())
        .contains(OpenAiSpeechSynthesisConfiguration.DEFAULT_INSTRUCTIONS);
    assertThat(fromNull.speed()).isEmpty();
    assertThat(fromNull.chunkSizeBytes()).isEqualTo(4096);
    assertThat(fromNull.maxBytes()).isEqualTo(10L * 1024 * 1024);
  }

  @Test
  void validatesBaseUrlSchemesLoopbackAndDisallowedComponents() {
    OpenAiSpeechSynthesisConfiguration trailingSlash =
        OpenAiSpeechSynthesisConfiguration.from(
            context(Map.of("baseUrl", "https://api.example.com/v1///"), key -> Optional.empty()));
    assertThat(trailingSlash.speechEndpoint())
        .isEqualTo(URI.create("https://api.example.com/v1/audio/speech"));

    OpenAiSpeechSynthesisConfiguration localhost =
        OpenAiSpeechSynthesisConfiguration.from(
            context(Map.of("baseUrl", "http://localhost:8000/v1"), key -> Optional.empty()));
    assertThat(localhost.speechEndpoint())
        .isEqualTo(URI.create("http://localhost:8000/v1/audio/speech"));

    OpenAiSpeechSynthesisConfiguration ipv6Loopback =
        OpenAiSpeechSynthesisConfiguration.from(
            context(Map.of("baseUrl", "http://[::1]:8000/v1"), key -> Optional.empty()));
    assertThat(ipv6Loopback.speechEndpoint())
        .isEqualTo(URI.create("http://[::1]:8000/v1/audio/speech"));

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("baseUrl", "http://example.com/v1"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class)
        .hasMessageContaining("loopback");

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("baseUrl", "ftp://example.com/v1"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(
                        Map.of("baseUrl", "https://user:pass@api.openai.com/v1"),
                        key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(
                        Map.of("baseUrl", "https://api.openai.com/v1?x=1"),
                        key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("baseUrl", "not a uri"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("baseUrl", "https:///v1"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);
  }

  @Test
  void validatesSpeedChunkSizeMaxBytesTextFieldsAndSecrets() {
    OpenAiSpeechSynthesisConfiguration stringValues =
        OpenAiSpeechSynthesisConfiguration.from(
            context(
                Map.of(
                    "speed", "1.25",
                    "chunkSizeBytes", "1024",
                    "maxBytes", "8192",
                    "instructions", ""),
                key -> Optional.empty()));
    assertThat(stringValues.speed()).contains(1.25);
    assertThat(stringValues.chunkSizeBytes()).isEqualTo(1024);
    assertThat(stringValues.maxBytes()).isEqualTo(8192L);
    assertThat(stringValues.instructions()).isEmpty();
    assertThat(
            OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("language", "es"), key -> Optional.empty()))
                .instructions())
        .contains(OpenAiSpeechSynthesisConfiguration.SPANISH_INSTRUCTIONS);
    assertThat(
            OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("language", "fr"), key -> Optional.empty()))
                .instructions())
        .contains("Speak clearly, naturally, and concisely in language fr.");
    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("language", "spanish"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("speed", 0.1), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("speed", 4.5), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("speed", "fast"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("speed", Boolean.TRUE), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("chunkSizeBytes", 128), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("chunkSizeBytes", "bad"), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("maxBytes", Boolean.FALSE), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(
                        Map.of(
                            "maxBytes", OpenAiSpeechSynthesisConfiguration.MAX_ALLOWED_BYTES + 1),
                        key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("voice", " "), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("instructions", 42), key -> Optional.empty())))
        .isInstanceOf(SpeechException.ConfigurationException.class);

    assertThatThrownBy(
            () ->
                OpenAiSpeechSynthesisConfiguration.from(
                    context(Map.of("apiKeyRef", "ref"), key -> Optional.of("   ".toCharArray()))))
        .isInstanceOf(SpeechException.ConfigurationException.class);
  }

  @Test
  void enforcesProviderCloseAndMapsAllSupportedSynthesisFormats() {
    OpenAiSpeechSynthesisConfiguration config =
        OpenAiSpeechSynthesisConfiguration.from(
            context(Map.of("baseUrl", "http://127.0.0.1:9999/v1"), key -> Optional.empty()));
    OpenAiSpeechSynthesis synthesis = new OpenAiSpeechSynthesis(config);
    synthesis.close();
    synthesis.close();

    assertThatThrownBy(
            () ->
                synthesis.open(
                    new SpeechSynthesis.Request(WAV_24K, "Hola", 4096, Duration.ofSeconds(5))))
        .isInstanceOf(SpeechException.ClosedSessionException.class);

    for (SupportedSynthesisFormat supported : SupportedSynthesisFormat.values()) {
      assertThat(SupportedSynthesisFormat.from(supported.format())).contains(supported);
      assertThat(supported.wireResponseFormat()).isNotBlank();
    }
    assertThat(SupportedSynthesisFormat.from(new SpeechAudioFormat("aac", "aac", 44_100)))
        .isEmpty();
  }

  private static ZalavaServiceFactoryContext context(
      Map<String, Object> configuration, FactorySecretAccess secrets) {
    return new ZalavaServiceFactoryContext(
        OpenAiSpeechSynthesisZalavaModule.MODULE_ID, Map.of(), Map.of(), configuration, secrets);
  }
}
