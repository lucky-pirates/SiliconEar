# Changelog

## [0.2.12] - 2026-12-12

### Changed
- The dictation dialog other apps open (their microphone button, `ACTION_RECOGNIZE_SPEECH`) looks like the voice
  keyboard: close on the left, the microphone in the middle, the auto-stop switch on the right, the recording time
  under the microphone and one short status line. The live text is shown above the microphone; the Cancel and
  Done buttons are gone (tap the microphone to finish, tap it again after an error to try again).

## [0.2.11] - 2026-12-08

### Fixed
- Voice keyboard opened from another keyboard's mic key (e.g. Droneboard) in apps such as Claude or Discord: the
  other keyboard hid but SiliconEar didn't appear until the field was tapped again. SiliconEar now shows itself
  right after the switch.
- When the app drops its field during the switch, SiliconEar no longer records into nothing: it asks you to tap
  the field and starts once you do. If the app drops the field after the text was sent, the text is put on the
  clipboard instead of being lost.

## [0.2.10] - 2026-12-01

### Removed
- Google Play services: the speech runtime (LiteRT) brought in Play for On-device AI, a way to deliver
  models as Google Play asset packs, together with Google Play services entries in the manifest. SiliconEar
  never used it (models come from Hugging Face); it is left out, so app stores no longer list the app as
  requiring Google services.

## Models – 2026-12-01

- NVIDIA Canary 1B v2 (CPU, float16): the CPU variant with the original weights (2.2 GB, about 5 GB of
  memory). The int8 variant is now called NVIDIA Canary 1B v2 (CPU, int8).

## [0.2.9] - 2026-12-01

### Fixed
- Voice keyboard with the screen off: what was said after the screen went off didn't reach the field
  when the app gave the field a new id after unlocking (it waited, then went to the clipboard). Now a
  field of the same app that isn't a password field counts as the dictation's field, and only the part
  that isn't in the field yet is added (the app commits the earlier text itself when the screen goes off).

### Changed
- The voice keyboard panel no longer repeats the transcript (it is in the field); it shows the state.
- The voice keyboard no longer tries to show the microphone notification: Android refuses it to a
  keyboard, and keeps the active keyboard's microphone without it. The dictation dialog keeps it.

## [0.2.8] - 2026-12-01

### Added
- NVIDIA Canary 1B v2 for the CPU (int8 weights, 1.1 GB) for phones without the Tensor G5 TPU.
- Troubleshooting log in Settings: on for an hour, a day or until switched off; private, at most 2 MB,
  never the recognized text; shared only with the Share log button.

### Changed
- Voice keyboard and dictation dialog: dictation goes on when the screen turns off, under a notification
  with a Stop button, instead of keeping the screen on. The keyboard inserts the text when its field is
  back, never into another field; if another field comes first, the text goes to the clipboard.

## [0.2.7] - 2026-12-01

### Added
- Dictation dialog and voice keyboard: recording time under the microphone, and a stopwatch button that
  switches off ending on silence for the current dictation. Switched off, the microphone becomes a stop
  button and only it ends recording; switched back on, silence is counted from that moment.
- "Stop after silence" in settings is a slider from 0.5 to 30 s.

### Changed
- The voice keyboard's backspace key gave its place to the stopwatch button.

## [0.2.6] - 2026-12-01

### Fixed
- The voice keyboard and the dictation dialog keep the screen on while dictating. When the screen went
  off by its timeout, Android took the microphone away and a long dictation ended.
- NVIDIA Canary no longer floods logcat with "ThrBufferHandle does not match the attached buffer"
  warnings (twice per word): the decoder cache is one buffer updated in place. Transcripts are unchanged.

## [0.2.5] - 2026-12-01

### Added
- The recognition service declares that one request with caller audio may stream for an hour
  (`app.offlinespeechtotext.capability.CALLER_AUDIO_MAX_SECONDS`), so keyboards such as Droneboard send
  a whole dictation live instead of 60 s pieces.

## [0.2.4] - 2026-12-01

### Fixed
- Audio that isn't 16 kHz (most files, e.g. 22.05, 44.1 or 48 kHz, and audio from other apps) is resampled
  with a proper low-pass filter. Linear interpolation folded high frequencies into the speech band, which
  could make Canary return an empty piece when translating.

### Changed
- The debug build installs next to the release build (`com.luckypirates.siliconear.debug`).

## [0.2.3] - 2026-12-01

### Added
- OpenAI Whisper large-v3-turbo can be downloaded (encoder on the Tensor G5 TPU).

### Fixed
- Add a model: the list is fetched from the repository whenever the screen opens, and once it is
  known, only models that are really there are offered.

## [0.2.2] - 2026-12-01

### Changed
- Model cards: tags on one line, aligned.
- Model languages dialog: scrollbar, and the whole width of the list scrolls.
- First release signed with the release key. If a debug build is installed, uninstall it first.

## [0.2.1] - 2026-11-30

### Added
- Whisper large-v3-turbo support on the Tensor G5 TPU.
- Language list per model; app version next to its name.

### Fixed
- Apps that send their own audio (`EXTRA_AUDIO_SOURCE`) no longer get `ERROR_INSUFFICIENT_PERMISSIONS`.

### Security
- The dictation dialog is cancelled as soon as another window covers it.
- A microphone session started by another app ends when that app may no longer use the microphone,
  when it dies, or after 10 minutes; only the app that started a session can stop it.
- Audio sent by an app through a pipe is read without blocking; 30 s without audio ends the session.
- At most one extra model chosen by another app stays loaded, for one minute.
- The voice keyboard starts a new dictation when the field changes and doesn't start the microphone
  by itself in password fields.
- File transcription accepts only shared `content://` files.

## [0.2.0] - 2026-11-29

### Added
- Model management with cards, an active badge and an Add model screen.

## [0.1.0] - 2026-11-28

- First version: recognition service, dictation dialog, voice keyboard and audio file transcription
  with NVIDIA Canary, NVIDIA Parakeet and OpenAI Whisper models.
