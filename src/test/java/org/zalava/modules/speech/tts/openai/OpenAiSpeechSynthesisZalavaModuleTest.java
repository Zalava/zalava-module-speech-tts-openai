package org.zalava.modules.speech.tts.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.zalava.api.ZalavaServiceFactory;
import org.zalava.api.extensions.speech.SpeechAudioFormat;
import org.zalava.api.extensions.speech.SpeechCapabilities;
import org.zalava.api.extensions.speech.SpeechException;
import org.zalava.api.extensions.speech.SpeechSynthesis;
import org.zalava.api.testing.ConfigFixture;
import org.zalava.api.testing.ModuleContractKit;
import org.zalava.api.testing.ServiceFixture;

/**
 * Built-JAR contract acceptance tests exercising {@code zalava-module-speech-tts-openai} through
 * {@link ModuleContractKit} and {@link ServiceFixture}.
 */
class OpenAiSpeechSynthesisZalavaModuleTest {

  private static final String MODULE_ID = "zalava-module-speech-tts-openai";
  private static final SpeechAudioFormat WAV_24K = new SpeechAudioFormat("wav", "pcm", 24_000);
  private static final SpeechAudioFormat MP3_24K = new SpeechAudioFormat("mp3", "mp3", 24_000);
  private static final SpeechAudioFormat UNSUPPORTED_FLAC =
      new SpeechAudioFormat("flac", "flac", 48_000);

  private ModuleContractKit kit;
  private HttpServer server;
  private ExecutorService serverExecutor;

  @BeforeEach
  void setUp() throws IOException {
    kit =
        ModuleContractKit.load(
            Path.of(System.getProperty("module.artifact")),
            List.of(),
            MODULE_ID,
            System.getProperty("module.version"));
    serverExecutor = Executors.newCachedThreadPool();
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(serverExecutor);
    server.start();
  }

  @AfterEach
  void tearDown() throws Exception {
    if (server != null) {
      server.stop(0);
    }
    if (serverExecutor != null) {
      serverExecutor.shutdownNow();
    }
    if (kit != null) {
      kit.close();
    }
  }

  @Test
  void loadsTheModuleFromTheBuiltArtifact() {
    assertThat(kit.module().getClass().getClassLoader()).isNotSameAs(getClass().getClassLoader());
    assertThat(
            kit.module().getClass().getProtectionDomain().getCodeSource().getLocation().toString())
        .endsWith(".jar");
  }

  @Test
  void exposesDescriptorConfigurationSchemaAndSpeechSynthesisContract() {
    assertThat(kit.moduleId()).isEqualTo(MODULE_ID);
    assertThat(kit.version()).isEqualTo(System.getProperty("module.version"));
    assertThat(kit.module().providerFactories()).isEmpty();

    List<ZalavaServiceFactory<?>> factories = kit.module().serviceFactories();
    assertThat(factories).hasSize(1);
    assertThat(factories.getFirst().contract()).isEqualTo(SpeechSynthesis.CONTRACT);
    assertThat(factories.getFirst().descriptor().serviceId()).isEqualTo("speech-synthesis");
    assertThat(factories.getFirst().descriptor().moduleId()).isEqualTo(MODULE_ID);

    Map<String, Object> schema = kit.module().configuration().jsonSchema();
    Map<?, ?> properties = (Map<?, ?>) schema.get("properties");
    Map<?, ?> services = (Map<?, ?>) properties.get("services");
    Map<?, ?> fields = (Map<?, ?>) services.get("properties");
    assertThat(fields.keySet().stream().map(Object::toString).toList())
        .contains(
            "baseUrl",
            "apiKeyRef",
            "model",
            "voice",
            "instructions",
            "language",
            "speed",
            "chunkSizeBytes",
            "maxBytes");

    try (ServiceFixture serviceFixture = kit.services()) {
      SpeechSynthesis synthesis = serviceFixture.service(SpeechSynthesis.CONTRACT);
      SpeechCapabilities capabilities = synthesis.capabilities();
      assertThat(capabilities.formats()).contains(WAV_24K, MP3_24K);
      assertThat(capabilities.streaming()).isTrue();
      assertThat(capabilities.maxBytes()).isEqualTo(10L * 1024 * 1024);
    }
  }

  @Test
  void streamsSpanishWavChunksWithBearerSecretInstructionsAndSpeed() {
    byte[] syntheticWav = syntheticAudio(2_300);
    AtomicReference<String> observedAuth = new AtomicReference<>();
    AtomicReference<String> observedBody = new AtomicReference<>();

    server.createContext(
        "/v1/audio/speech",
        exchange -> {
          observedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
          observedBody.set(
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          exchange.getResponseHeaders().add("Content-Type", "audio/wav");
          exchange.sendResponseHeaders(200, syntheticWav.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(syntheticWav);
          }
        });

    ConfigFixture configuration =
        ConfigFixture.empty()
            .serviceConfiguration(
                MODULE_ID,
                Map.of(
                    "baseUrl",
                    baseUrl(),
                    "apiKeyRef",
                    "openai-tts-key",
                    "model",
                    "gpt-4o-mini-tts",
                    "voice",
                    "coral",
                    "instructions",
                    "Habla en español de España de forma natural.",
                    "speed",
                    1.05,
                    "chunkSizeBytes",
                    512,
                    "maxBytes",
                    65536))
            .secrets(
                MODULE_ID,
                ref ->
                    "openai-tts-key".equals(ref)
                        ? Optional.of("sk-tts-secret-value".toCharArray())
                        : Optional.empty());

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechSynthesis synthesis = services.service(SpeechSynthesis.CONTRACT);
      try (SpeechSynthesis.SynthesisSession session =
          synthesis.open(
              new SpeechSynthesis.Request(
                  WAV_24K, "He encendido la luz del salón.", 4096, Duration.ofSeconds(5)))) {
        ByteArrayOutputStream received = new ByteArrayOutputStream();
        int chunkCount = 0;
        byte[] chunk;
        while ((chunk = session.nextChunk()) != null) {
          assertThat(chunk.length).isLessThanOrEqualTo(512);
          received.writeBytes(chunk);
          chunkCount++;
        }
        assertThat(chunkCount).isGreaterThanOrEqualTo(4);
        assertThat(received.toByteArray()).containsExactly(syntheticWav);
        SpeechSynthesis.Completion completion = session.awaitCompletion();
        assertThat(completion.formatKey()).isEqualTo(WAV_24K.key());
        assertThat(completion.totalBytes()).isEqualTo(syntheticWav.length);
      }
    }

    assertThat(observedAuth.get()).isEqualTo("Bearer sk-tts-secret-value");
    assertThat(observedBody.get())
        .contains("\"model\":\"gpt-4o-mini-tts\"")
        .contains("\"voice\":\"coral\"")
        .contains("\"input\":\"He encendido la luz del salón.\"")
        .contains("\"response_format\":\"wav\"")
        .contains("\"instructions\":\"Habla en español de España de forma natural.\"")
        .contains("\"speed\":1.05");
  }

  @Test
  void supportsLoopbackWithoutApiKeyOmitsBlankInstructionsAndDrainsInAwaitCompletion() {
    byte[] syntheticMp3 = syntheticAudio(1_200);
    AtomicReference<String> observedAuth = new AtomicReference<>("unset");
    AtomicReference<String> observedBody = new AtomicReference<>();

    server.createContext(
        "/v1/audio/speech",
        exchange -> {
          observedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
          observedBody.set(
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          exchange.getResponseHeaders().add("Content-Type", "audio/mpeg");
          exchange.sendResponseHeaders(200, syntheticMp3.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(syntheticMp3);
          }
        });

    ConfigFixture configuration =
        ConfigFixture.empty()
            .serviceConfiguration(
                MODULE_ID,
                Map.of("baseUrl", baseUrl(), "instructions", "   ", "chunkSizeBytes", 512));

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechSynthesis synthesis = services.service(SpeechSynthesis.CONTRACT);
      try (SpeechSynthesis.SynthesisSession session =
          synthesis.open(
              new SpeechSynthesis.Request(
                  MP3_24K,
                  "He añadido dos litros de leche a la lista de la compra.",
                  4096,
                  Duration.ofSeconds(5)))) {
        SpeechSynthesis.Completion completion = session.awaitCompletion();
        assertThat(completion.formatKey()).isEqualTo(MP3_24K.key());
        assertThat(completion.totalBytes()).isEqualTo(syntheticMp3.length);
        assertThat(session.nextChunk()).isNull();
      }
    }

    assertThat(observedAuth.get()).isNull();
    assertThat(observedBody.get())
        .contains("\"response_format\":\"mp3\"")
        .doesNotContain("\"instructions\"")
        .doesNotContain("\"speed\"");
  }

  @Test
  void failsClosedWhenConfiguredSecretReferenceCannotBeResolved() {
    ConfigFixture configuration =
        ConfigFixture.empty()
            .serviceConfiguration(
                MODULE_ID, Map.of("baseUrl", baseUrl(), "apiKeyRef", "missing-secret"));

    assertThatThrownBy(() -> kit.services(configuration))
        .isInstanceOf(SpeechException.ConfigurationException.class)
        .hasMessageContaining("secret");
  }

  @Test
  void rejectsUnsupportedFormatOversizeRequestAndOversizeStreamOutput() {
    byte[] oversizedAudio = syntheticAudio(1_500);
    server.createContext(
        "/v1/audio/speech",
        exchange -> {
          exchange.sendResponseHeaders(200, oversizedAudio.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(oversizedAudio);
          }
        });

    ConfigFixture configuration =
        ConfigFixture.empty()
            .serviceConfiguration(
                MODULE_ID, Map.of("baseUrl", baseUrl(), "chunkSizeBytes", 512, "maxBytes", 2048));

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechSynthesis synthesis = services.service(SpeechSynthesis.CONTRACT);

      assertThatThrownBy(
              () ->
                  synthesis.open(
                      new SpeechSynthesis.Request(
                          UNSUPPORTED_FLAC, "Hola", 1024, Duration.ofSeconds(5))))
          .isInstanceOf(SpeechException.UnsupportedFormatException.class);

      assertThatThrownBy(
              () ->
                  synthesis.open(
                      new SpeechSynthesis.Request(WAV_24K, "Hola", 4096, Duration.ofSeconds(5))))
          .isInstanceOf(SpeechException.LimitExceededException.class);

      try (SpeechSynthesis.SynthesisSession bounded =
          synthesis.open(
              new SpeechSynthesis.Request(WAV_24K, "Hola", 800, Duration.ofSeconds(5)))) {
        assertThatThrownBy(bounded::awaitCompletion)
            .isInstanceOf(SpeechException.LimitExceededException.class);
      }
    }
  }

  @Test
  void enforcesMidStreamCancellationAndUseAfterClose() {
    CountDownLatch releaseServer = new CountDownLatch(1);
    server.createContext(
        "/v1/audio/speech",
        exchange -> {
          exchange.sendResponseHeaders(200, 0);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(syntheticAudio(600));
            out.flush();
            releaseServer.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException | IOException ignored) {
            Thread.currentThread().interrupt();
          }
        });

    ConfigFixture configuration =
        ConfigFixture.empty()
            .serviceConfiguration(MODULE_ID, Map.of("baseUrl", baseUrl(), "chunkSizeBytes", 512));

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechSynthesis synthesis = services.service(SpeechSynthesis.CONTRACT);

      SpeechSynthesis.SynthesisSession session =
          synthesis.open(
              new SpeechSynthesis.Request(WAV_24K, "Hola salón", 4096, Duration.ofSeconds(5)));
      byte[] firstChunk = session.nextChunk();
      assertThat(firstChunk).isNotEmpty();

      session.cancel();
      assertThatThrownBy(session::nextChunk).isInstanceOf(SpeechException.CancelledException.class);
      assertThatThrownBy(session::awaitCompletion)
          .isInstanceOf(SpeechException.CancelledException.class);

      session.close();
      session.close();
      assertThatThrownBy(session::nextChunk)
          .isInstanceOf(SpeechException.ClosedSessionException.class);
      assertThatThrownBy(session::cancel)
          .isInstanceOf(SpeechException.ClosedSessionException.class);
    } finally {
      releaseServer.countDown();
    }
  }

  @Test
  void enforcesDeadlineWhenEndpointStalls() {
    CountDownLatch releaseServer = new CountDownLatch(1);
    server.createContext(
        "/v1/audio/speech",
        exchange -> {
          try {
            releaseServer.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
          }
          exchange.sendResponseHeaders(200, 4);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(new byte[] {1, 2, 3, 4});
          }
        });

    ConfigFixture configuration =
        ConfigFixture.empty().serviceConfiguration(MODULE_ID, Map.of("baseUrl", baseUrl()));

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechSynthesis synthesis = services.service(SpeechSynthesis.CONTRACT);
      try (SpeechSynthesis.SynthesisSession session =
          synthesis.open(
              new SpeechSynthesis.Request(WAV_24K, "Hola", 4096, Duration.ofMillis(120)))) {
        assertThatThrownBy(session::nextChunk)
            .isInstanceOf(SpeechException.DeadlineExceededException.class);
      }
    } finally {
      releaseServer.countDown();
    }
  }

  @Test
  void mapsHttpAuthLimitServerAndEmptyAudioErrorsWithoutLeakingSecrets() {
    AtomicInteger statusCode = new AtomicInteger(401);
    server.createContext(
        "/v1/audio/speech",
        exchange -> {
          int status = statusCode.get();
          if (status == 200) {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            return;
          }
          byte[] err = "{\"error\":\"failed\"}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(status, err.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(err);
          }
        });

    String secretValue = "sk-never-leak-tts-secret";
    ConfigFixture configuration =
        ConfigFixture.empty()
            .serviceConfiguration(
                MODULE_ID, Map.of("baseUrl", baseUrl(), "apiKeyRef", "openai-tts-key"))
            .secrets(
                MODULE_ID,
                ref ->
                    "openai-tts-key".equals(ref)
                        ? Optional.of(secretValue.toCharArray())
                        : Optional.empty());

    try (ServiceFixture services = kit.services(configuration)) {
      SpeechSynthesis synthesis = services.service(SpeechSynthesis.CONTRACT);

      assertThatThrownBy(() -> runSingle(synthesis))
          .isInstanceOf(SpeechException.ConfigurationException.class)
          .hasMessageNotContaining(secretValue);

      statusCode.set(413);
      assertThatThrownBy(() -> runSingle(synthesis))
          .isInstanceOf(SpeechException.LimitExceededException.class);

      statusCode.set(502);
      assertThatThrownBy(() -> runSingle(synthesis))
          .isInstanceOf(SpeechException.class)
          .hasMessageContaining("502")
          .hasMessageNotContaining(secretValue);

      statusCode.set(200);
      assertThatThrownBy(() -> runSingle(synthesis))
          .isInstanceOf(SpeechException.class)
          .hasMessageContaining("empty");
    }
  }

  @Test
  void mapsUnreachableEndpointMidFlightCancelCloseAndStreamDeadlineExpiry() throws Exception {
    // 1. Unreachable local port maps connection failure to SpeechException.
    int closedPort;
    try (ServerSocket ephemeral = new ServerSocket(0)) {
      closedPort = ephemeral.getLocalPort();
    }
    ConfigFixture unreachableConfig =
        ConfigFixture.empty()
            .serviceConfiguration(
                MODULE_ID, Map.of("baseUrl", "http://127.0.0.1:" + closedPort + "/v1"));
    try (ServiceFixture services = kit.services(unreachableConfig)) {
      SpeechSynthesis synthesis = services.service(SpeechSynthesis.CONTRACT);
      assertThatThrownBy(() -> runSingle(synthesis))
          .isInstanceOf(SpeechException.class)
          .hasMessageContaining("upstream");
    }

    // 2. Mid-flight cancel and close while awaiting response headers, plus mid-stream deadline.
    CountDownLatch headerLatch = new CountDownLatch(1);
    CountDownLatch chunkDelayLatch = new CountDownLatch(1);
    server.createContext(
        "/v1/slow-headers/audio/speech",
        exchange -> {
          try {
            headerLatch.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
          }
          exchange.sendResponseHeaders(200, 4);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(new byte[] {1, 2, 3, 4});
          } catch (IOException ignored) {
            // Client already cancelled/closed.
          }
        });
    server.createContext(
        "/v1/slow-body/audio/speech",
        exchange -> {
          exchange.sendResponseHeaders(200, 0);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(syntheticAudio(512));
            out.flush();
            chunkDelayLatch.await(5, TimeUnit.SECONDS);
            out.write(syntheticAudio(512));
            out.flush();
          } catch (InterruptedException | IOException ignored) {
            Thread.currentThread().interrupt();
          }
        });

    ConfigFixture slowHeadersConfig =
        ConfigFixture.empty()
            .serviceConfiguration(MODULE_ID, Map.of("baseUrl", baseUrl() + "/slow-headers"));
    try (ServiceFixture services = kit.services(slowHeadersConfig)) {
      SpeechSynthesis synthesis = services.service(SpeechSynthesis.CONTRACT);

      SpeechSynthesis.SynthesisSession cancelledInFlight =
          synthesis.open(new SpeechSynthesis.Request(WAV_24K, "Hola", 4096, Duration.ofSeconds(5)));
      ExecutorService caller = Executors.newSingleThreadExecutor();
      try {
        var future = caller.submit(cancelledInFlight::nextChunk);
        Thread.sleep(40);
        cancelledInFlight.cancel();
        assertThatThrownBy(() -> future.get(3, TimeUnit.SECONDS))
            .hasCauseInstanceOf(SpeechException.CancelledException.class);
      } finally {
        caller.shutdownNow();
        cancelledInFlight.close();
      }

      SpeechSynthesis.SynthesisSession closedInFlight =
          synthesis.open(new SpeechSynthesis.Request(WAV_24K, "Hola", 4096, Duration.ofSeconds(5)));
      ExecutorService caller2 = Executors.newSingleThreadExecutor();
      try {
        var future = caller2.submit(closedInFlight::nextChunk);
        Thread.sleep(40);
        closedInFlight.close();
        assertThatThrownBy(() -> future.get(3, TimeUnit.SECONDS))
            .hasCauseInstanceOf(SpeechException.ClosedSessionException.class);
      } finally {
        caller2.shutdownNow();
      }
    } finally {
      headerLatch.countDown();
    }

    ConfigFixture slowBodyConfig =
        ConfigFixture.empty()
            .serviceConfiguration(
                MODULE_ID, Map.of("baseUrl", baseUrl() + "/slow-body", "chunkSizeBytes", 512));
    try (ServiceFixture services = kit.services(slowBodyConfig)) {
      SpeechSynthesis synthesis = services.service(SpeechSynthesis.CONTRACT);
      try (SpeechSynthesis.SynthesisSession session =
          synthesis.open(
              new SpeechSynthesis.Request(WAV_24K, "Hola", 4096, Duration.ofMillis(150)))) {
        assertThat(session.nextChunk()).isNotEmpty();
        Thread.sleep(170);
        assertThatThrownBy(session::nextChunk)
            .isInstanceOf(SpeechException.DeadlineExceededException.class);
      }
    } finally {
      chunkDelayLatch.countDown();
    }
  }

  @Test
  void defaultsToEnglishSupportsLanguageOptionAndRetriesTransient503Once() {
    byte[] syntheticWav = syntheticAudio(640);
    AtomicInteger attempts = new AtomicInteger();
    AtomicInteger firstStatus = new AtomicInteger(503);
    AtomicReference<String> lastBody = new AtomicReference<>();
    server.createContext(
        "/v1/audio/speech",
        exchange -> {
          int attempt = attempts.incrementAndGet();
          lastBody.set(
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          if (attempt == 1 && firstStatus.get() != 200) {
            byte[] err = "{\"error\":\"busy\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(firstStatus.get(), err.length);
            try (OutputStream out = exchange.getResponseBody()) {
              out.write(err);
            }
            return;
          }
          exchange.getResponseHeaders().add("Content-Type", "audio/wav");
          exchange.sendResponseHeaders(200, syntheticWav.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(syntheticWav);
          }
        });

    ConfigFixture englishDefaultConfig =
        ConfigFixture.empty().serviceConfiguration(MODULE_ID, Map.of("baseUrl", baseUrl()));
    try (ServiceFixture services = kit.services(englishDefaultConfig)) {
      SpeechSynthesis synthesis = services.service(SpeechSynthesis.CONTRACT);
      try (SpeechSynthesis.SynthesisSession session =
          synthesis.open(
              new SpeechSynthesis.Request(
                  WAV_24K, "Light turned on.", 4096, Duration.ofSeconds(5)))) {
        assertThat(session.awaitCompletion().totalBytes()).isEqualTo(syntheticWav.length);
      }
      assertThat(attempts.get()).isEqualTo(2);
      assertThat(lastBody.get())
          .contains(
              "\"instructions\":\""
                  + OpenAiSpeechSynthesisConfiguration.DEFAULT_INSTRUCTIONS
                  + "\"");

      attempts.set(0);
      firstStatus.set(401);
      assertThatThrownBy(() -> runSingle(synthesis))
          .isInstanceOf(SpeechException.ConfigurationException.class);
      assertThat(attempts.get()).isEqualTo(1);
    }

    attempts.set(0);
    firstStatus.set(200);
    ConfigFixture spanishConfig =
        ConfigFixture.empty()
            .serviceConfiguration(MODULE_ID, Map.of("baseUrl", baseUrl(), "language", "es"));
    try (ServiceFixture services = kit.services(spanishConfig)) {
      runSingle(services.service(SpeechSynthesis.CONTRACT));
      assertThat(lastBody.get())
          .contains(
              "\"instructions\":\""
                  + OpenAiSpeechSynthesisConfiguration.SPANISH_INSTRUCTIONS
                  + "\"");
    }
  }

  private static void runSingle(SpeechSynthesis synthesis) {
    try (SpeechSynthesis.SynthesisSession session =
        synthesis.open(new SpeechSynthesis.Request(WAV_24K, "Hola", 4096, Duration.ofSeconds(5)))) {
      session.awaitCompletion();
    }
  }

  private String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
  }

  private static byte[] syntheticAudio(int length) {
    byte[] data = new byte[length];
    for (int i = 0; i < length; i++) {
      data[i] = (byte) (i % 251);
    }
    return data;
  }
}
