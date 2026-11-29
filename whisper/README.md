# :whisper — on-device transcription

Self-contained module wrapping [whisper.cpp](https://github.com/ggml-org/whisper.cpp) v1.8.2
(fetched and compiled by CMake on the first build). The app depends on it with
`implementation(project(":whisper"))` and uses one object:

```kotlin
// Blocking: call from a background thread (e.g. a Worker).
val text = Whisper.transcribe(context, audioUri, language = "es" /* or null = auto */, WhisperModel.BASE, ::isStopped)
```

It throws `WhisperException` (`retryable` tells whether trying later may help). Also:
`Whisper.isDeviceSupported()`, `Whisper.isModelDownloaded(context, model)`, and `WhisperModel`
(TINY 32 MB, bundled in the APK; BASE 60 MB and SMALL 190 MB, downloaded on demand).

## Inside

| File | Role |
|---|---|
| `Whisper.kt` | Public client: binds the service, waits for the result, cancels on request |
| `WhisperService.kt` | The "server", in its own `:whisper` process; one job at a time |
| `WhisperModel.kt`, `ModelStore.kt` | The models; installs one on first use (Tiny from the APK, others downloaded: resumable, SHA-256 checked) |
| `AudioDecoder.kt` | Any Android-decodable audio (M4A…) → 16 kHz mono floats |
| `WhisperNative.kt`, `cpp/` | JNI bridge to whisper.cpp |
| `aidl/` | Client ↔ service interface (internal) |

The separate process means a native crash or out-of-memory error ends only the transcription,
never the app or a recording in progress. Limits: 64-bit devices (arm64-v8a, x86_64), audio up to
30 minutes, CPU only.

The Tiny model is bundled: the `downloadBundledModel` Gradle task fetches it once into
`build/generated/bundledModel` (SHA-256 checked) and adds it to the module's assets, so it isn't in git.
