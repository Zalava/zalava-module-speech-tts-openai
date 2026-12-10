# Zalava OpenAI-Compatible Speech Synthesis Module

Official Zalava external module implementing the `speech-synthesis/1` service contract (`org.zalava.api.extensions.speech.SpeechSynthesis`) against OpenAI-compatible `POST /audio/speech` endpoints with bounded streaming and cancellation.

## Supported backends

- **OpenAI Cloud API** (`https://api.openai.com/v1`, default model `gpt-4o-mini-tts`, voice `coral`, streaming `wav/pcm/24000` and `mp3/mp3/24000`)
- **OpenAI-compatible cloud or local loopback servers** (for example local `Speaches` running `Piper` or `Kokoro` over `http://127.0.0.1:<port>/v1`)

## Configuration (`services`)

| Property | Type | Default | Description |
| --- | --- | --- | --- |
| `baseUrl` | URI | `https://api.openai.com/v1` | API base URL (`https://` required for remote hosts; `http://` allowed only for loopback) |
| `apiKeyRef` | secret ref | *(optional)* | Host-managed secret reference sent as `Authorization: Bearer ...` |
| `model` | string | `gpt-4o-mini-tts` | Synthesis model identifier |
| `voice` | string | `coral` | Voice identifier |
| `instructions` | string | Spanish natural/concise default | Optional prosody instructions (`gpt-4o-mini-tts`); blank omits field |
| `speed` | number | *(optional)* | Optional speed multiplier (`0.25` to `4.0`) |
| `chunkSizeBytes` | integer | `4096` | Maximum bytes per `nextChunk()` call (`512` to `65536`) |
| `maxBytes` | integer | `10485760` (10 MiB) | Maximum synthesized audio bytes per session (up to `26214400`) |

## Verification

```bash
./gradlew check
```
