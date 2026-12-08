package org.zalava.modules.speech.tts.openai;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.zalava.api.extensions.speech.SpeechAudioFormat;

/** Supported synthesis formats mapped to OpenAI /audio/speech response_format wire values. */
enum SupportedSynthesisFormat {
  WAV_PCM_24000(new SpeechAudioFormat("wav", "pcm", 24_000), "wav"),
  WAV_PCM_S16LE_24000(new SpeechAudioFormat("wav", "pcm_s16le", 24_000), "wav"),
  MP3_24000(new SpeechAudioFormat("mp3", "mp3", 24_000), "mp3"),
  OPUS_24000(new SpeechAudioFormat("ogg", "opus", 24_000), "opus"),
  PCM_24000(new SpeechAudioFormat("pcm", "pcm_s16le", 24_000), "pcm");

  private static final Map<SpeechAudioFormat, SupportedSynthesisFormat> BY_FORMAT =
      Arrays.stream(values())
          .collect(
              Collectors.toUnmodifiableMap(SupportedSynthesisFormat::format, Function.identity()));

  private static final Set<SpeechAudioFormat> ALL_FORMATS = Set.copyOf(BY_FORMAT.keySet());

  private final SpeechAudioFormat format;
  private final String wireResponseFormat;

  SupportedSynthesisFormat(SpeechAudioFormat format, String wireResponseFormat) {
    this.format = format;
    this.wireResponseFormat = wireResponseFormat;
  }

  SpeechAudioFormat format() {
    return format;
  }

  String wireResponseFormat() {
    return wireResponseFormat;
  }

  static Set<SpeechAudioFormat> allFormats() {
    return ALL_FORMATS;
  }

  static Optional<SupportedSynthesisFormat> from(SpeechAudioFormat format) {
    return Optional.ofNullable(BY_FORMAT.get(format));
  }
}
