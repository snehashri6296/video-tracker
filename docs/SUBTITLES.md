# Live subtitles (v4.2)

Settings > Subtitles turns them on. The CC button in the player toggles them and sets the size.

* **Online (Groq).** Paste a free key from console.groq.com > API Keys. About 25 s of the playing stream's audio is
  pulled ahead of the playhead, decoded to 16 kHz mono WAV and sent to `POST https://api.groq.com/openai/v1/audio/translations`
  with `model=whisper-large-v3` and `response_format=verbose_json`. Groq's docs (checked 2026-12-12) list translation support
  for whisper-large-v3 only; whisper-large-v3-turbo can't translate. The "original language" mode uses `/audio/transcriptions`
  with whisper-large-v3-turbo. One short turbo transcription per video finds the spoken language, because the translation
  endpoint answers in English. A 429 waits for `retry-after` or the "try again in Ns" hint, then retries. A 401 stops and asks
  for a new key. Finished cues are cached per video in files/subtitles (newest 300 kept).
* **Offline (whisper.cpp, arm64-v8a).** The app/src/main/cpp/whisper.cpp submodule is built with CMake/NDK 27 for
  armv8.2-a+dotprod+fp16. It loads only if /proc/cpuinfo shows asimddp. Tiny, Base and Small multilingual q5_1 models
  download from huggingface.co/ggerganov/whisper.cpp. Downloads resume, are SHA-256 checked and use Wi-Fi only unless
  allowed. Nothing is bundled.
* **Audio.** MP4 and progressive streams use MediaExtractor over HTTP range reads through the player's OkHttp client and
  headers. HLS uses an audio rendition or the lowest-bandwidth variant: the segments covering the chunk are fetched
  (with EXT-X-MAP) and decoded. AES-encrypted HLS isn't supported.

Clone with `git clone --recursive`, or run `git submodule update --init`.
