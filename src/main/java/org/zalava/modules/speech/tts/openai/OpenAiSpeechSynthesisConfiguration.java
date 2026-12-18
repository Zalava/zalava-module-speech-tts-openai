package org.zalava.modules.speech.tts.openai;

import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.zalava.api.ZalavaServiceFactoryContext;
import org.zalava.api.extensions.speech.SpeechException;

/** Validated scoped configuration for the OpenAI-compatible speech synthesis service. */
record OpenAiSpeechSynthesisConfiguration(
    URI speechEndpoint,
    Optional<String> apiKey,
    String model,
    String voice,
    Optional<String> instructions,
    Optional<Double> speed,
    int chunkSizeBytes,
    long maxBytes) {

  static final String KEY_BASE_URL = "baseUrl";
  static final String KEY_API_KEY_REF = "apiKeyRef";
  static final String KEY_MODEL = "model";
  static final String KEY_VOICE = "voice";
  static final String KEY_INSTRUCTIONS = "instructions";
  static final String KEY_LANGUAGE = "language";
  static final String KEY_SPEED = "speed";
  static final String KEY_CHUNK_SIZE_BYTES = "chunkSizeBytes";
  static final String KEY_MAX_BYTES = "maxBytes";

  static final String DEFAULT_BASE_URL = "https://api.openai.com/v1";
  static final String DEFAULT_MODEL = "gpt-4o-mini-tts";
  static final String DEFAULT_VOICE = "coral";
  static final String DEFAULT_LANGUAGE = "en";
  static final String DEFAULT_INSTRUCTIONS = "Speak clearly, naturally, and concisely.";
  static final String SPANISH_INSTRUCTIONS =
      "Habla en español de forma natural, cercana y concisa.";
  static final double MIN_SPEED = 0.25;
  static final double MAX_SPEED = 4.0;
  static final int MIN_CHUNK_SIZE_BYTES = 512;
  static final int DEFAULT_CHUNK_SIZE_BYTES = 4096;
  static final int MAX_CHUNK_SIZE_BYTES = 65_536;
  static final long DEFAULT_MAX_BYTES = 10L * 1024 * 1024;
  static final long MAX_ALLOWED_BYTES = 25L * 1024 * 1024;

  private static final String SPEECH_PATH = "/audio/speech";
  private static final Pattern LANGUAGE_PATTERN = Pattern.compile("^[a-z]{2}(-[A-Za-z0-9]{2,8})?$");

  static OpenAiSpeechSynthesisConfiguration from(ZalavaServiceFactoryContext context) {
    Map<String, Object> configuration =
        context == null || context.configuration() == null ? Map.of() : context.configuration();
    URI endpoint = resolveEndpoint(nonBlankText(configuration, KEY_BASE_URL, DEFAULT_BASE_URL));
    Optional<String> apiKey = resolveApiKey(context, configuration);
    String model = nonBlankText(configuration, KEY_MODEL, DEFAULT_MODEL);
    String voice = nonBlankText(configuration, KEY_VOICE, DEFAULT_VOICE);
    String language = resolveLanguage(configuration);
    Optional<String> instructions = resolveInstructions(configuration, language);
    Optional<Double> speed = resolveSpeed(configuration);
    int chunkSizeBytes = resolveChunkSizeBytes(configuration);
    long maxBytes = resolveMaxBytes(configuration);
    return new OpenAiSpeechSynthesisConfiguration(
        endpoint, apiKey, model, voice, instructions, speed, chunkSizeBytes, maxBytes);
  }

  private static URI resolveEndpoint(String rawBaseUrl) {
    URI parsed;
    try {
      parsed = URI.create(rawBaseUrl.trim());
    } catch (IllegalArgumentException exception) {
      throw new SpeechException.ConfigurationException(
          "Invalid speech synthesis baseUrl: " + exception.getMessage());
    }
    String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
    String host = parsed.getHost();
    if (host == null || host.isBlank()) {
      throw new SpeechException.ConfigurationException(
          "Speech synthesis baseUrl must include a host");
    }
    if (parsed.getUserInfo() != null
        || parsed.getRawQuery() != null
        || parsed.getRawFragment() != null) {
      throw new SpeechException.ConfigurationException(
          "Speech synthesis baseUrl must not contain userinfo, query, or fragment");
    }
    if ("http".equals(scheme)) {
      if (!isLoopbackHost(host)) {
        throw new SpeechException.ConfigurationException(
            "Plaintext HTTP baseUrl is allowed only for loopback hosts");
      }
    } else if (!"https".equals(scheme)) {
      throw new SpeechException.ConfigurationException(
          "Speech synthesis baseUrl must use https or loopback http");
    }
    String normalized = parsed.toString().replaceAll("/+$", "");
    return URI.create(normalized + SPEECH_PATH);
  }

  private static boolean isLoopbackHost(String host) {
    String lower = host.toLowerCase(Locale.ROOT);
    return "localhost".equals(lower)
        || "127.0.0.1".equals(lower)
        || "::1".equals(lower)
        || "[::1]".equals(lower);
  }

  private static Optional<String> resolveApiKey(
      ZalavaServiceFactoryContext context, Map<String, Object> configuration) {
    Optional<String> reference = optionalBlankToEmpty(configuration, KEY_API_KEY_REF);
    if (reference.isEmpty()) {
      return Optional.empty();
    }
    if (context == null || context.secrets() == null) {
      throw new SpeechException.ConfigurationException(
          "Speech synthesis secret access is unavailable for apiKeyRef");
    }
    Optional<char[]> rawSecret = context.secrets().resolve(reference.get());
    if (rawSecret.isEmpty()) {
      throw new SpeechException.ConfigurationException(
          "Configured speech synthesis secret could not be resolved");
    }
    char[] chars = rawSecret.get();
    String secret;
    try {
      secret = new String(chars).trim();
    } finally {
      Arrays.fill(chars, '\0');
    }
    if (secret.isEmpty()) {
      throw new SpeechException.ConfigurationException(
          "Configured speech synthesis secret could not be resolved");
    }
    return Optional.of(secret);
  }

  private static String resolveLanguage(Map<String, Object> configuration) {
    String language = optionalBlankToEmpty(configuration, KEY_LANGUAGE).orElse(DEFAULT_LANGUAGE);
    if (!LANGUAGE_PATTERN.matcher(language).matches()) {
      throw new SpeechException.ConfigurationException(
          "Speech synthesis language must be a valid ISO-639-1 code");
    }
    return language;
  }

  private static Optional<String> resolveInstructions(
      Map<String, Object> configuration, String language) {
    if (!configuration.containsKey(KEY_INSTRUCTIONS)) {
      return Optional.of(defaultInstructionsFor(language));
    }
    return optionalBlankToEmpty(configuration, KEY_INSTRUCTIONS);
  }

  private static String defaultInstructionsFor(String language) {
    if ("es".equals(language) || language.startsWith("es-")) {
      return SPANISH_INSTRUCTIONS;
    }
    if ("en".equals(language) || language.startsWith("en-")) {
      return DEFAULT_INSTRUCTIONS;
    }
    return "Speak clearly, naturally, and concisely in language " + language + ".";
  }

  private static Optional<Double> resolveSpeed(Map<String, Object> configuration) {
    Object raw = configuration.get(KEY_SPEED);
    if (raw == null) {
      return Optional.empty();
    }
    double value;
    if (raw instanceof Number number) {
      value = number.doubleValue();
    } else if (raw instanceof String text && !text.isBlank()) {
      try {
        value = Double.parseDouble(text.trim());
      } catch (NumberFormatException exception) {
        throw new SpeechException.ConfigurationException(
            "Speech synthesis speed must be a valid number");
      }
    } else {
      throw new SpeechException.ConfigurationException(
          "Speech synthesis speed must be a number between 0.25 and 4.0");
    }
    if (Double.isNaN(value) || value < MIN_SPEED || value > MAX_SPEED) {
      throw new SpeechException.ConfigurationException(
          "Speech synthesis speed must be between " + MIN_SPEED + " and " + MAX_SPEED);
    }
    return Optional.of(value);
  }

  private static int resolveChunkSizeBytes(Map<String, Object> configuration) {
    long value =
        resolveLong(
            configuration,
            KEY_CHUNK_SIZE_BYTES,
            DEFAULT_CHUNK_SIZE_BYTES,
            MIN_CHUNK_SIZE_BYTES,
            MAX_CHUNK_SIZE_BYTES);
    return (int) value;
  }

  private static long resolveMaxBytes(Map<String, Object> configuration) {
    return resolveLong(configuration, KEY_MAX_BYTES, DEFAULT_MAX_BYTES, 1L, MAX_ALLOWED_BYTES);
  }

  private static long resolveLong(
      Map<String, Object> configuration, String key, long defaultValue, long min, long max) {
    Object raw = configuration.get(key);
    if (raw == null) {
      return defaultValue;
    }
    long value;
    if (raw instanceof Number number) {
      value = number.longValue();
    } else if (raw instanceof String text && !text.isBlank()) {
      try {
        value = Long.parseLong(text.trim());
      } catch (NumberFormatException exception) {
        throw new SpeechException.ConfigurationException(
            "Speech synthesis " + key + " must be a valid integer");
      }
    } else {
      throw new SpeechException.ConfigurationException(
          "Speech synthesis " + key + " must be an integer");
    }
    if (value < min || value > max) {
      throw new SpeechException.ConfigurationException(
          "Speech synthesis " + key + " must be between " + min + " and " + max);
    }
    return value;
  }

  private static String nonBlankText(
      Map<String, Object> configuration, String key, String defaultValue) {
    Object raw = configuration.get(key);
    if (raw == null) {
      return defaultValue;
    }
    if (!(raw instanceof String text) || text.isBlank()) {
      throw new SpeechException.ConfigurationException(
          "Speech synthesis " + key + " must be a non-blank string");
    }
    return text.trim();
  }

  private static Optional<String> optionalBlankToEmpty(
      Map<String, Object> configuration, String key) {
    Object raw = configuration.get(key);
    if (raw == null) {
      return Optional.empty();
    }
    if (!(raw instanceof String text)) {
      throw new SpeechException.ConfigurationException(
          "Speech synthesis " + key + " must be a string");
    }
    String trimmed = text.trim();
    return trimmed.isEmpty() ? Optional.empty() : Optional.of(trimmed);
  }
}
