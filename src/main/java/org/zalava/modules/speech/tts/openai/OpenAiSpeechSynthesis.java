package org.zalava.modules.speech.tts.openai;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.zalava.api.extensions.speech.SpeechCapabilities;
import org.zalava.api.extensions.speech.SpeechException;
import org.zalava.api.extensions.speech.SpeechSynthesis;
import tools.jackson.databind.json.JsonMapper;

/**
 * Streaming OpenAI-compatible {@link SpeechSynthesis} provider backed by JDK {@link HttpClient}.
 */
final class OpenAiSpeechSynthesis implements SpeechSynthesis, AutoCloseable {

  private static final String HEADER_AUTHORIZATION = "Authorization";
  private static final String HEADER_CONTENT_TYPE = "Content-Type";
  private static final String BEARER_PREFIX = "Bearer ";
  private static final String APPLICATION_JSON = "application/json";
  private static final String FIELD_MODEL = "model";
  private static final String FIELD_VOICE = "voice";
  private static final String FIELD_INPUT = "input";
  private static final String FIELD_RESPONSE_FORMAT = "response_format";
  private static final String FIELD_INSTRUCTIONS = "instructions";
  private static final String FIELD_SPEED = "speed";
  private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
  private static final long RETRY_MIN_REMAINING_NANOS = Duration.ofMillis(600).toNanos();
  private static final long RETRY_BACKOFF_MILLIS = 150L;
  private static final Set<Integer> RETRYABLE_STATUSES = Set.of(429, 502, 503, 504);

  private final OpenAiSpeechSynthesisConfiguration configuration;
  private final SpeechCapabilities capabilities;
  private final HttpClient httpClient;
  private final JsonMapper jsonMapper;
  private final AtomicBoolean closed = new AtomicBoolean(false);

  OpenAiSpeechSynthesis(OpenAiSpeechSynthesisConfiguration configuration) {
    this(
        configuration,
        HttpClient.newBuilder().connectTimeout(DEFAULT_CONNECT_TIMEOUT).build(),
        new JsonMapper());
  }

  OpenAiSpeechSynthesis(
      OpenAiSpeechSynthesisConfiguration configuration,
      HttpClient httpClient,
      JsonMapper jsonMapper) {
    this.configuration = Objects.requireNonNull(configuration, "configuration");
    this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
    this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    this.capabilities =
        new SpeechCapabilities(
            SupportedSynthesisFormat.allFormats(), true, configuration.maxBytes());
  }

  @Override
  public SpeechCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public SynthesisSession open(Request request) {
    if (closed.get()) {
      throw new SpeechException.ClosedSessionException("Speech synthesis provider is closed");
    }
    Objects.requireNonNull(request, "request");
    SupportedSynthesisFormat selectedFormat =
        SupportedSynthesisFormat.from(request.format())
            .orElseThrow(
                () ->
                    new SpeechException.UnsupportedFormatException(
                        "Unsupported synthesis format: " + request.format().key()));
    if (request.maxBytes() > capabilities.maxBytes()) {
      throw new SpeechException.LimitExceededException(
          "Requested byte bound exceeds provider maximum of " + capabilities.maxBytes());
    }
    return new OpenAiSynthesisSession(request, selectedFormat);
  }

  @Override
  public void close() {
    if (closed.compareAndSet(false, true)) {
      httpClient.close();
    }
  }

  private byte[] buildRequestJson(Request request, SupportedSynthesisFormat format) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put(FIELD_MODEL, configuration.model());
    payload.put(FIELD_VOICE, configuration.voice());
    payload.put(FIELD_INPUT, request.text());
    payload.put(FIELD_RESPONSE_FORMAT, format.wireResponseFormat());
    configuration.instructions().ifPresent(value -> payload.put(FIELD_INSTRUCTIONS, value));
    configuration.speed().ifPresent(value -> payload.put(FIELD_SPEED, value));
    return jsonMapper.writeValueAsBytes(payload);
  }

  private final class OpenAiSynthesisSession implements SynthesisSession {

    private final Request request;
    private final long deadlineNanos;
    private final HttpRequest httpRequest;
    private final Object stateLock = new Object();

    private CompletableFuture<HttpResponse<InputStream>> responseFuture;
    private InputStream audioStream;
    private boolean streamOpened;
    private boolean streamExhausted;
    private long producedBytes;
    private boolean cancelled;
    private boolean sessionClosed;

    private OpenAiSynthesisSession(Request request, SupportedSynthesisFormat selectedFormat) {
      this.request = request;
      this.deadlineNanos = System.nanoTime() + request.deadline().toNanos();
      byte[] body = buildRequestJson(request, selectedFormat);
      HttpRequest.Builder builder =
          HttpRequest.newBuilder(configuration.speechEndpoint())
              .timeout(request.deadline())
              .header(HEADER_CONTENT_TYPE, APPLICATION_JSON)
              .POST(HttpRequest.BodyPublishers.ofByteArray(body));
      configuration
          .apiKey()
          .ifPresent(key -> builder.header(HEADER_AUTHORIZATION, BEARER_PREFIX + key));
      this.httpRequest = builder.build();
      this.responseFuture =
          httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
    }

    @Override
    public byte[] nextChunk() {
      InputStream stream = ensureAudioStream();
      if (stream == null) {
        return null;
      }
      remainingDeadlineNanos();
      byte[] buffer = new byte[configuration.chunkSizeBytes()];
      int read;
      try {
        read = stream.read(buffer);
      } catch (IOException exception) {
        if (isCancelledOrClosed()) {
          throw cancellationOrClosedException();
        }
        closeStreamQuietly();
        throw new SpeechException("Could not read speech synthesis audio stream", exception);
      }
      synchronized (stateLock) {
        ensureActive();
        remainingDeadlineNanos();
        if (read == -1) {
          streamExhausted = true;
          closeStreamLocked();
          if (producedBytes == 0) {
            throw new SpeechException("Speech synthesis returned empty audio");
          }
          return null;
        }
        if (producedBytes + read > request.maxBytes()) {
          closeStreamLocked();
          throw new SpeechException.LimitExceededException(
              "Synthesis output exceeds requested byte bound of " + request.maxBytes());
        }
        producedBytes += read;
        return read == buffer.length ? buffer : Arrays.copyOf(buffer, read);
      }
    }

    @Override
    public Completion awaitCompletion() {
      synchronized (stateLock) {
        ensureActive();
        remainingDeadlineNanos();
      }
      while (nextChunk() != null) {
        // Drain remaining bounded audio stream until completion.
      }
      synchronized (stateLock) {
        ensureActive();
        return new Completion(request.format().key(), producedBytes);
      }
    }

    @Override
    public void cancel() {
      InputStream toClose;
      CompletableFuture<HttpResponse<InputStream>> futureToCancel;
      synchronized (stateLock) {
        if (sessionClosed) {
          throw new SpeechException.ClosedSessionException("Synthesis session is closed");
        }
        cancelled = true;
        toClose = audioStream;
        audioStream = null;
        futureToCancel = responseFuture;
      }
      futureToCancel.cancel(true);
      closeQuietly(toClose);
    }

    @Override
    public void close() {
      InputStream toClose;
      CompletableFuture<HttpResponse<InputStream>> futureToCancel;
      synchronized (stateLock) {
        sessionClosed = true;
        toClose = audioStream;
        audioStream = null;
        futureToCancel = responseFuture;
      }
      futureToCancel.cancel(true);
      closeQuietly(toClose);
    }

    private InputStream ensureAudioStream() {
      long remainingNanos;
      CompletableFuture<HttpResponse<InputStream>> currentFuture;
      synchronized (stateLock) {
        ensureActive();
        if (streamExhausted) {
          return null;
        }
        if (streamOpened) {
          return audioStream;
        }
        remainingNanos = remainingDeadlineNanos();
        currentFuture = responseFuture;
      }
      HttpResponse<InputStream> response = awaitResponseWithRetry(currentFuture, remainingNanos);
      synchronized (stateLock) {
        if (sessionClosed || cancelled) {
          closeQuietly(response.body());
          throw cancellationOrClosedException();
        }
        audioStream = response.body();
        streamOpened = true;
        return audioStream;
      }
    }

    private HttpResponse<InputStream> awaitResponseWithRetry(
        CompletableFuture<HttpResponse<InputStream>> initialFuture, long initialRemainingNanos) {
      CompletableFuture<HttpResponse<InputStream>> currentFuture = initialFuture;
      long remainingNanos = initialRemainingNanos;
      for (int attempt = 0; ; attempt++) {
        try {
          HttpResponse<InputStream> response = awaitResponse(currentFuture, remainingNanos);
          int status = response.statusCode();
          if (status >= 200 && status < 300) {
            return response;
          }
          closeQuietly(response.body());
          if (attempt == 0 && RETRYABLE_STATUSES.contains(status) && prepareRetry()) {
            currentFuture = reissueRequest();
            remainingNanos = remainingDeadlineNanos();
            continue;
          }
          if (status == 401 || status == 403) {
            throw new SpeechException.ConfigurationException(
                "Speech synthesis authentication failed with HTTP " + status);
          }
          if (status == 413) {
            throw new SpeechException.LimitExceededException(
                "Speech synthesis request was rejected as too large (HTTP 413)");
          }
          throw new SpeechException("Speech synthesis endpoint failed with HTTP " + status);
        } catch (SpeechException exception) {
          if (attempt == 0
              && exception.getCause() instanceof IOException
              && !(exception instanceof SpeechException.DeadlineExceededException)
              && prepareRetry()) {
            currentFuture = reissueRequest();
            remainingNanos = remainingDeadlineNanos();
            continue;
          }
          throw exception;
        }
      }
    }

    private CompletableFuture<HttpResponse<InputStream>> reissueRequest() {
      synchronized (stateLock) {
        ensureActive();
        CompletableFuture<HttpResponse<InputStream>> nextFuture =
            httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        responseFuture = nextFuture;
        return nextFuture;
      }
    }

    private boolean prepareRetry() {
      long remaining = deadlineNanos - System.nanoTime();
      if (isCancelledOrClosed() || remaining <= RETRY_MIN_REMAINING_NANOS) {
        return false;
      }
      try {
        Thread.sleep(Math.min(RETRY_BACKOFF_MILLIS, TimeUnit.NANOSECONDS.toMillis(remaining) / 4));
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new SpeechException("Synthesis request retry was interrupted", interrupted);
      }
      return !isCancelledOrClosed();
    }

    private HttpResponse<InputStream> awaitResponse(
        CompletableFuture<HttpResponse<InputStream>> future, long remainingNanos) {
      try {
        return future.get(remainingNanos, TimeUnit.NANOSECONDS);
      } catch (CancellationException exception) {
        throw cancellationOrClosedException();
      } catch (TimeoutException exception) {
        future.cancel(true);
        throw new SpeechException.DeadlineExceededException("Synthesis deadline exceeded");
      } catch (InterruptedException exception) {
        Thread.currentThread().interrupt();
        future.cancel(true);
        throw new SpeechException("Synthesis request was interrupted", exception);
      } catch (ExecutionException exception) {
        Throwable cause = exception.getCause();
        if (isCancelledOrClosed()) {
          throw cancellationOrClosedException();
        }
        if (cause instanceof HttpTimeoutException) {
          throw new SpeechException.DeadlineExceededException("Synthesis deadline exceeded");
        }
        throw new SpeechException("Speech synthesis upstream request failed", cause);
      }
    }

    private void ensureActive() {
      if (sessionClosed) {
        throw new SpeechException.ClosedSessionException("Synthesis session is closed");
      }
      if (cancelled) {
        throw new SpeechException.CancelledException("Synthesis session was cancelled");
      }
    }

    private boolean isCancelledOrClosed() {
      synchronized (stateLock) {
        return cancelled || sessionClosed;
      }
    }

    private SpeechException cancellationOrClosedException() {
      synchronized (stateLock) {
        if (sessionClosed) {
          return new SpeechException.ClosedSessionException("Synthesis session is closed");
        }
        return new SpeechException.CancelledException("Synthesis session was cancelled");
      }
    }

    private long remainingDeadlineNanos() {
      long remaining = deadlineNanos - System.nanoTime();
      if (remaining <= 0) {
        closeStreamQuietly();
        throw new SpeechException.DeadlineExceededException("Synthesis deadline exceeded");
      }
      return remaining;
    }

    private void closeStreamQuietly() {
      InputStream toClose;
      synchronized (stateLock) {
        toClose = audioStream;
        audioStream = null;
      }
      closeQuietly(toClose);
    }

    private void closeStreamLocked() {
      InputStream toClose = audioStream;
      audioStream = null;
      closeQuietly(toClose);
    }

    private static void closeQuietly(InputStream stream) {
      if (stream != null) {
        try {
          stream.close();
        } catch (IOException ignored) {
          // Best-effort cleanup of upstream audio stream.
        }
      }
    }
  }
}
