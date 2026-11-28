# SiliconEar

Prepis reči priamo na TPU telefónu (NVIDIA Canary 1B v2 na Google Tensor G5) ako samostatná
služba Androidu, ktorú môžu používať ostatné appky – náhrada za Offline Speech to Text.
Jeden model v pamäti a jedna inštalácia modelov (2,3 GB) pre všetky appky.

Vzniklo z pokusov v projekte Hermesoid (`D:\Projects\Hermesoid\tools\canary-tpu\README.md`:
merania, postup exportu a kompilácie modelov, čo funguje a čo nie). Jadro prepisu je odtiaľ.

> Merania výkonu Tensoru nezverejňovať a kompilátor Google Tensor SDK nešíriť (podmienky SDK).
> Licencia modelu Canary: CC-BY-4.0 (pri zverejnení uviesť NVIDIA).

## Stav

- [x] Kostra appky (Kotlin, AGP 9.5, LiteRT 2.3.0 + NPU runtime Google Tensor, len arm64)
- [x] Jadro prepisu prevzaté z Hermesoidu: `canary/LogMel.kt` (log-mel ako ParakeetFeatureExtractor,
      test proti Transformers), `canary/CanaryModel.kt` (enkóder + dekodér na TPU, úseky do 10 s,
      modely v pamäti 15 min), `model/ModelStore.kt` (umiestnenie, inštalácia, Tensor G5)
- [x] Úvodná obrazovka so stavom (TPU, modely)
- [x] Modely ako dáta: manifest (súbory, sha256, čip, jazyky, výzva), rozhranie `SpeechModel`,
      správca modelov (import z priečinka alebo cez adb, overenie, zmazanie, aktívny model)
- [x] Nastavenia: jazyk reči, výstup (prepis alebo preklad cez angličtinu), interpunkcia, ako dlho držať model v pamäti
- [x] `RecognitionService` (`speech/SiliconEarRecognitionService.kt`): zvuk od volajúcej appky rúrou
      (`EXTRA_AUDIO_SOURCE`, PCM16/float, prevzorkovanie na 16 kHz mono) alebo vlastný mikrofón v mene appky
- [x] Rozpoznanie reči a konca reči (`SpeechGate` z Hermesoidu); dĺžka ticha v nastaveniach (1–10 s,
      predvolene 2 s), prednosť má `EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS` od appky
- [x] Ticho pred prvou rečou sa do prepisu neposiela (`Preroll`, ponechá sa 1 s pred začiatkom reči):
      menej halucinácií na tichu, prvý úsek je plný reči
- [x] Odpočet ticha okolo mikrofónu v okne na diktovanie (od 0,4 s ticha, preruší sa rečou)
- [x] Výber mikrofónu: Automaticky alebo zvolený (vstavaný, drôtový, USB, Bluetooth SCO podľa `MicRouter` z Hermesoidu)
- [x] Dlhá reč: úseky 6–9,99 s strihané v pauzách (`PieceSplitter`), čiastočné výsledky po úsekoch
- [x] Jazyk podľa `EXTRA_LANGUAGE` a `Extras.TARGET_LANGUAGE` (`RequestResolver`), `onCheckRecognitionSupport`
- [x] „Vyskúšať“ v appke cez `SpeechRecognizer` s `ComponentName` (celá cesta ako z cudzej appky)
- [x] Overené v Pixel 10: import cez adb s kontrolou sha256, rúra 16 kHz mono aj 48 kHz stereo,
      preklad SK→EN, dlhá reč po úsekoch, mikrofón, okno na diktovanie, klávesnica, prepis súborov
- [ ] Overiť Bluetooth mikrofón a indikátor mikrofónu pri volaní z cudzej appky
- [x] Okno na diktovanie (`RecognizeActivity`, `ACTION_RECOGNIZE_SPEECH`): panel nad appkou, výzva, jazyk,
      priebežný text; výsledok cez setResult alebo `EXTRA_RESULTS_PENDINGINTENT`; mimo obrazovky sa zruší
- [x] Ikona appky (adaptívna, s jednofarebnou verziou pre tematické ikony)
- [ ] Hermesoid: prepis cez SiliconEar namiesto vstavaného (stačí iný balík v `OsttClient`)
- [ ] Vyskúšať s Droneboardom
- [x] Prepis audio súborov (`TranscribeActivity`, `FileAudio`): Zdieľať / Otvoriť v / výber v appke;
      systémové kodeky (overené opus/ogg a m4a), jazyk a preklad pre súbor, kopírovať, zdieľať; pri dlhom
      súbore čítanie čaká na prepis (najviac 3 čakajúce úseky); kým beží, obrazovka nezhasne
- [x] Texty v angličtine a slovenčine (`values`, `values-sk`) podľa jazyka telefónu, aj popis modelu v manifeste
- [x] Hlasová klávesnica: ⌫ maže aj držaním (po 0,4 s opakovane, potom rýchlejšie)
- [x] Ďalšie modely: Whisper base na CPU (engine `whisper`, akýkoľvek telefón) a Parakeet TDT 0.6B v3
      (engine `parakeet-tdt`, enkóder na TPU G5, dekodér na CPU); jazyk rozpoznajú samy
- [x] Kompaktné nastavenia (model telefónu, ⓘ s vysvetleniami), výber modelu pri prepise súboru
- [x] Sťahovanie modelov z Hugging Face (`lucky-pirates/SiliconEar`): index, služba v popredí,
      pokračovanie po prerušení, sha256, kontrola miesta, upozornenie na mobilné dáta
- [x] Úpravy textu: opravy („rozpoznané → nahradiť“) a slovník (blízke slová → tvar zo slovníka)
- [ ] Nahrať modely na Hugging Face (Canary a Parakeet až po overení podmienok Tensor SDK)
- [ ] Prvé spustenie (sprievodca), spoľahlivosť (prepis súboru ako služba, onTrimMemory), release build
- [x] Hlasová klávesnica (`ime/VoiceImeService`, subtyp „voice“): panel s mikrofónom, priebežný text
      ako rozpísaný, medzery a veľké písmená podľa textu pred kurzorom (`DictationText`), výber jazyka
      a prekladu, späť na predošlú klávesnicu. Mikrofón v klávesniciach odvodených od AOSP (HeliBoard,
      Droneboard) prepína na hlasovú klávesnicu – ak je zapnutých viac, len na jednu z nich
- [ ] Sťahovanie modelov z repozitára (`url` pri súboroch v manifeste)

## Modely

Skompilované modely nie sú v gite. Hotové Canary sú v `D:\Projects\Hermesoid\release\2.0.0\models\`
(`encoder.tflite`, `cross.tflite`, `step.tflite`, `prefill.tflite`), ako vznikli: Hermesoid
`tools/canary-tpu/README.md`.

Každý model popisuje manifest (`app/src/main/assets/models/<id>.json`): súbory s veľkosťou a sha256,
čip, jazyky (ID tokenov), preklad, výzva. Nainštalovaný model je v `files/models/<id>/` aj s vlastným
`model.json`. Malé súbory (`vocab.txt`, `mel_filters.bin`) appka doplní zo svojej kópie
(`assets/models/<id>/`), stačia veľké `.tflite`.

Do telefónu dvoma spôsobmi (súbory sa skopírujú, overí sa veľkosť aj sha256):

- v appke **Importovať model z priečinka…** – vybrať priečinok so súbormi `.tflite`,
- cez adb priamo do `Android/data/<balík>/files/import/` (appku treba raz spustiť, priečinok si
  vytvorí sama – do priečinkov, ktoré vytvorí `adb shell`, appka nevidí); appka ich nainštaluje pri
  ďalšom štarte a nahrané súbory zmaže:

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$dst = "/sdcard/Android/data/com.luckypirates.siliconear/files/import"
& $adb shell am start -n com.luckypirates.siliconear/app.siliconear.MainActivity
foreach ($m in "encoder", "cross", "step", "prefill") { & $adb push "D:\Projects\Hermesoid\release\2.0.0\models\$m.tflite" "$dst/$m.tflite" }
```

Modely zo starého umiestnenia `files/canary` (verzia 0.1) appka pri štarte presunie.

## Rozhranie pre ostatné appky

Klienti sa pripájajú explicitne: `SpeechRecognizer.createSpeechRecognizer(ctx, ComponentName("com.luckypirates.siliconear", …))`.
Jazyk reči je `RecognizerIntent.EXTRA_LANGUAGE` (BCP-47), vlastné extras sú v `speech/Extras.kt`:
`app.siliconear.extra.TARGET_LANGUAGE` (preklad), `PUNCTUATION`, `MODEL`. Bez nich platia nastavenia appky.

- Appka pošle `EXTRA_LANGUAGE` bez `TARGET_LANGUAGE` → len prepis v tom jazyku (preklad z nastavení sa nepoužije).
- Jazyk alebo preklad, ktorý model nevie → `ERROR_LANGUAGE_NOT_SUPPORTED`; žiadny model → `ERROR_LANGUAGE_UNAVAILABLE`.
- Naraz jedna požiadavka, ďalšia → `ERROR_RECOGNIZER_BUSY`. Výsledok má aj `app.siliconear.extra.RESULT_LANGUAGE`.
- SiliconEar musí mať povolený mikrofón (v appke), volajúca appka tiež (`RECORD_AUDIO`).
- Klient od Androidu 11 potrebuje v manifeste `<queries>` s akciou `android.speech.RecognitionService`.

## Modely na Hugging Face

Exportné skripty (WSL, venv z Hermesoid `tools/canary-tpu`): `tools/models/whisper/export_whisper.py`,
`tools/models/parakeet/export_parakeet.py`; každý porovná výsledok s Transformers a vyrobí `model.json`.
Modely pre TPU sa kompilujú cez `compile_g5.py` z Hermesoidu.

Nahratie (priečinok s `model.json` a súbormi; skript overí veľkosti a sha256, doplní `index.json` a README):

```powershell
wsl -e bash -lc "~/canary-tpu/.venv/bin/hf auth login"
wsl -e bash -lc "cd ~/siliconear-models && ~/canary-tpu/.venv/bin/python publish_hf.py upload/whisper-base-cpu"
```

> Výsledky meraní výkonu na Tensore sa podľa licencie Google Tensor SDK nesmú zverejňovať –
> do README, commitov ani appky nepatria. Či sa smú šíriť skompilované modely pre G5, treba overiť
> v podmienkach SDK pred nahratím Canary a Parakeet.

## Ladenie

Debug build má `DebugTranscribeReceiver`: pošle surový zvuk (PCM16) zo súboru službe cez rúru ako
cudzia appka a výsledok zapíše do logcatu (`SiliconEarDebug`). Telefón musí byť odomknutý a appka
v popredí – Android inak prepis odmietne (chyba 9, mikrofón na pozadí), aj pri zvuku z rúry.

```powershell
& $adb shell am broadcast -n com.luckypirates.siliconear/app.siliconear.debug.DebugTranscribeReceiver --es file none
& $adb push rec_16k_mono.raw /sdcard/Android/data/com.luckypirates.siliconear/files/debug/
& $adb shell am broadcast -n com.luckypirates.siliconear/app.siliconear.debug.DebugTranscribeReceiver --es file rec_16k_mono.raw --ei rate 16000 --ei channels 1 --es lang sk-SK
& $adb logcat -s SiliconEarDebug SiliconEar
```

## Zostavenie

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew assembleDebug testDebugUnitTest
```
