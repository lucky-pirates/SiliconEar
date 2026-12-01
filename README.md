# SiliconEar

On-device speech to text for Android. SiliconEar transcribes speech on the phone – on the Google Tensor
TPU where a model is compiled for it, otherwise on the CPU – and offers it to every other app: as a
standard `RecognitionService`, as a dictation dialog, as a voice keyboard and for shared audio files.
One installed model serves all apps. Neither the recording nor the transcript ever leaves the device;
the network is used only to download models.

> **About this project.** SiliconEar is vibe-coded. It was made primarily to run speech-to-text models
> for Slovak on the TPU of the Google Pixel 10 (Tensor G5) instead of its CPU, and it has been tested
> only there – no other phone or chip. Several ready models are offered (two of them run on the CPU of
> any arm64 phone, for phones without the TPU), and you can install your own.
>
> SiliconEar started as an experiment: can the Tensor G5 TPU in the Pixel 10 run modern speech models
> fast enough to be useful? Along the way it grew into a full speech-to-text app, so it now overlaps with
> great projects like [Offline Speech to Text](https://zapstore.dev/apps/app.offlinespeechtotext). That
> wasn't the plan. If you're happy with what you use today, there's no reason to switch.

## Install

Get SiliconEar from [Zapstore](https://zapstore.dev/apps/com.luckypirates.siliconear), which keeps it
up to date, or download the signed APK from [Releases](https://github.com/lucky-pirates/SiliconEar/releases).

## Features

- **Speech recognition service** for other apps (`android.speech.RecognitionService`): audio from the
  app's own microphone or from the caller (`EXTRA_AUDIO_SOURCE`, PCM16 or float, any sample rate and
  channel count), partial results, language and translation per request.
- **Dictation dialog** (`RecognizerIntent.ACTION_RECOGNIZE_SPEECH`) for apps with a microphone button:
  a panel over the calling app with live text and a silence countdown around the microphone.
- **Voice keyboard** (input method with a `voice` subtype): open it from the keyboard switcher, or from
  the microphone key of keyboards that switch to a voice input method (e.g. AOSP-based keyboards).
  Text is inserted as you speak; spacing and capitalisation follow the text before the cursor.
- **Dictation with the screen off**: recording goes on when the screen turns off. The dictation dialog
  shows a notification with a Stop button meanwhile (a microphone foreground service); the voice
  keyboard keeps the microphone as the active keyboard. After unlocking, the keyboard continues in the
  same app's field and adds only what isn't there yet; the text never goes into another app's field or a
  password field, and if another app's field comes first, it is put on the clipboard.
- **Voice keyboard panel** shows what is going on (listening, transcribing) and the recording time; the
  text itself appears in the field as you speak.
- **Audio file transcription**: share a voice message or recording to SiliconEar (or open it with
  SiliconEar); opus/ogg, m4a, mp3, wav and audio from video via the system codecs. Copy or share the text.
- **Models as data**: each model is described by a manifest (files with size and SHA-256, target chip,
  accelerator, languages, translation, engine settings). Models are downloaded from
  [Hugging Face](https://huggingface.co/lucky-pirates/SiliconEar) (resumable, verified, foreground
  service) or imported from a folder.
- **Speech detection** that adapts to background noise (works in a car), end of speech after a
  configurable silence (0.5–30 s), leading silence is not transcribed, long speech is split at pauses.
  In the dictation dialog and the voice keyboard a stopwatch button switches the silence ending off for
  one dictation (then the stop button ends it), next to the recording time.
- **Microphone choice**: automatic, or a chosen built-in, wired, USB or Bluetooth microphone.
- **Text fixes**: user corrections ("recognized → replace with") and a dictionary of words and names
  to keep in exactly that form.
- **Troubleshooting log** (Settings → Troubleshooting): for an hour, a day or until switched off, the app
  records what it does (model, languages, microphone, timings, errors – never the recognized text) in a
  private file of at most 2 MB, which leaves the phone only when you share it.
- English and Slovak user interface (follows the phone's language).

## Models

| Model | Engine | Runs on | Languages |
|---|---|---|---|
| NVIDIA Canary 1B v2 | `canary-v2` | TPU, Google Tensor G5 | 25 European languages; translation to and from English |
| NVIDIA Canary 1B v2 (CPU, int8) | `canary-v2` | CPU, any arm64 phone; 1.1 GB, about 1.5 GB of memory | the same; considerably slower than on the TPU |
| NVIDIA Canary 1B v2 (CPU, float16) | `canary-v2` | CPU, any arm64 phone; 2.2 GB, about 5 GB of memory | the same, with the original weights |
| NVIDIA Parakeet TDT 0.6B v3 | `parakeet-tdt` | encoder on TPU (Tensor G5), decoder on CPU | 25 European languages, detected automatically |
| OpenAI Whisper large-v3-turbo | `whisper` | encoder on TPU (Tensor G5), decoder on CPU | 99 languages, detected or chosen |
| OpenAI Whisper base | `whisper` | CPU, any arm64 phone | 99 languages, detected or chosen; translation into English |

For Slovak, NVIDIA Canary 1B v2 works best – on phones without the Tensor G5 one of its CPU variants.
The int8 one is a quarter of the original size and gives practically the same text; the float16 one keeps
the original weights (the size of the TPU model) for phones with plenty of memory.

Models are not part of this repository. The converted models are published on Hugging Face under the
Apache 2.0 license; the attribution and license terms of the original models apply as well (NVIDIA
Canary and Parakeet: CC-BY-4.0, OpenAI Whisper: MIT). See [NOTICE](NOTICE).

## Requirements

- Android 14 or newer, arm64.
- TPU models: a phone with Google Tensor G5 (Pixel 10 series). CPU models run on any arm64 phone; Canary
  on the CPU wants a recent phone with enough free memory (int8 about 1.5 GB, float16 about 5 GB).

## How speech detection works

> In [`SpeechGate.kt`](app/src/main/java/app/siliconear/speech/SpeechGate.kt), per 100 ms frame:
>
> - **Low tones ignored**: loudness is measured after a 250 Hz high-pass filter, so car, engine and
>   wind rumble don't mask normal speech. The filter only drives detection; the model gets the
>   unchanged audio.
> - **Adaptive threshold**: background noise is the quietest frame of the last 3 s (there are always
>   gaps between words) and rises slowly, so continuous speech doesn't push it up. Speech must start
>   8 dB above the noise, then 5 dB is enough to keep counting as speech; never below −48 dBFS.
> - **Leading silence** is dropped except for the last second, so the first word isn't clipped.
> - **End of speech** after a silence set in SiliconEar or sent by the caller, with a countdown around
>   the microphone that stops when you speak again. Long speech is split at pauses.
>
> When the caller sends its own audio (`EXTRA_AUDIO_SOURCE`), the caller decides when speech ends;
> SiliconEar only transcribes what it receives.

## Using SiliconEar from another app

Bind to the service explicitly:

```kotlin
val recognizer = SpeechRecognizer.createSpeechRecognizer(
    context,
    ComponentName("com.luckypirates.siliconear", "app.siliconear.speech.SiliconEarRecognitionService"),
)
recognizer.startListening(
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "sk-SK")
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
)
```

The client needs the `RECORD_AUDIO` permission and, from Android 11, a `<queries>` entry for the
`android.speech.RecognitionService` action. SiliconEar itself must be allowed to use the microphone
(in its settings), unless the client sends its own audio.

Extras (see `app/src/main/java/app/siliconear/speech/Extras.kt`):

| Extra | Meaning |
|---|---|
| `RecognizerIntent.EXTRA_LANGUAGE` | Spoken language (BCP-47). Without it, the language from SiliconEar's settings is used. |
| `app.siliconear.extra.TARGET_LANGUAGE` | Output language; different from the spoken language means translation (if the model supports it). |
| `app.siliconear.extra.PUNCTUATION` | Boolean, punctuation and capitals (default from settings). |
| `app.siliconear.extra.MODEL` | Id of an installed model to use instead of the active one. |
| `RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS` | Silence that ends listening; overrides the setting. |
| `RecognizerIntent.EXTRA_AUDIO_SOURCE` (+ encoding, channel count, sample rate) | Audio from the caller instead of the microphone. |

Results carry `app.siliconear.extra.RESULT_LANGUAGE`. A language or translation the model can't do
returns `ERROR_LANGUAGE_NOT_SUPPORTED`, no installed model `ERROR_LANGUAGE_UNAVAILABLE`, and one request
runs at a time (`ERROR_RECOGNIZER_BUSY`). Android only lets the caller receive microphone data while
it is in the foreground.

Audio from the caller has no length limit: SiliconEar transcribes it at pauses while it arrives and
answers when the caller closes its end of the pipe (30 s without any data ends the request). The service
declares this with the meta-data `app.offlinespeechtotext.capability.CALLER_AUDIO_MAX_SECONDS` = 3600, the
key Offline Speech to Text uses, so keyboards that read it (e.g. Droneboard) stream a whole dictation in
one request instead of sending it in 60 s pieces.

## Building

```powershell
.\gradlew assembleDebug testDebugUnitTest
```

Use the JDK bundled with Android Studio (`JAVA_HOME` = `<Android Studio>\jbr`).

## Installing a model without downloading

Settings → Models → **Import…** and pick a folder with the model files (and optionally `model.json`).
The files are copied into the app and verified.

Over adb: start the app once (it creates its import folder), then push the files directly into
`Android/data/com.luckypirates.siliconear/files/import/` – the app can't see folders created by
`adb shell`. The model is installed at the next start and the pushed files are deleted.

```powershell
adb shell am start -n com.luckypirates.siliconear/app.siliconear.MainActivity
adb push model.json encoder.tflite cross.tflite step.tflite vocab.txt /sdcard/Android/data/com.luckypirates.siliconear/files/import/
```

## Preparing models

Export scripts in `tools/models` convert the original Hugging Face models with
LiteRT Torch (`litert-torch`), compare the result with
Transformers (features and full transcription) and write `model.json`:

- `tools/models/whisper/export_whisper.py` – Whisper for the CPU (log-mel computed inside the encoder model).
- `tools/models/parakeet/export_parakeet.py` – Parakeet TDT (encoder for the TPU, decoder and joint network for the CPU).

The CPU variants of Canary are the same float model as the TPU one before compilation, with weights
quantized to int8 (`ai-edge-quantizer`, `dynamic_wi8_afp32`) or stored as float16 (`float_casting`; the
CPU expands them to float32 when loading, hence the memory).

TPU models are compiled ahead of time for Google Tensor G5 with the Google Tensor SDK (available after
registration; the SDK may not be redistributed and its license does not allow publishing performance
measurements of the Tensor). `tools/models/publish_hf.py` verifies a model folder and uploads it to the
Hugging Face repository, updating `index.json`.

## Debugging

For users: Settings → Troubleshooting → **Troubleshooting log**, reproduce the problem, then **Share log**.

The debug build (`com.luckypirates.siliconear.debug`, "SiliconEar Debug") installs next to the
release build and contains `DebugTranscribeReceiver`: it sends raw PCM16 audio from a file to the service
through a pipe, like another app would, and logs the result (`SiliconEarDebug`). Only adb can send it
(the receiver requires `android.permission.DUMP`). The phone must be unlocked with the app in the foreground.
`--ez dump true` writes each Canary piece's input and TPU results to `files/debug/dump/` for comparison on a PC.

```powershell
adb shell am broadcast -n com.luckypirates.siliconear.debug/app.siliconear.debug.DebugTranscribeReceiver --es file none
adb push speech_16k_mono.raw /sdcard/Android/data/com.luckypirates.siliconear.debug/files/debug/
adb shell am broadcast -n com.luckypirates.siliconear.debug/app.siliconear.debug.DebugTranscribeReceiver --es file speech_16k_mono.raw --ei rate 16000 --ei channels 1 --es lang en-US
adb logcat -s SiliconEarDebug SiliconEar
```

## Security

In December 2026 the code (commit `7ef71d4`) went through a source-only security audit: the
exported recognition service, dictation dialog, file transcription, voice keyboard, model
download and import, native model loading, the debug receiver and the model tools. Code was not
executed during the audit; findings that depend on Android runtime behaviour were recorded as
leads to verify. No confirmed vulnerability was found. The leads and the main hardening notes
were fixed in 0.2.1:

- The dictation dialog is cancelled as soon as another window covers it, not only when it stops.
- A microphone session started by another app ends when that app may no longer use the
  microphone (for example in the background), when it dies, or after 10 minutes; the minimum
  length an app can request is capped at 60 s, and only the app that started a session can stop it.
- Audio sent by an app through a pipe is read without blocking, so a cancelled session releases
  its thread and pipe at once; 30 s without audio ends it.
- Besides the active model, at most one model chosen by another app stays loaded, for one minute.
- The voice keyboard starts a new dictation when the field changes and does not start the
  microphone by itself in password fields.
- File transcription accepts only shared `content://` files; the debug receiver accepts only adb.

Please report security problems privately through GitHub's *Report a vulnerability* on this repository.

## License

BSD 3-Clause, see [LICENSE](LICENSE). Third-party components and model attributions: [NOTICE](NOTICE).
