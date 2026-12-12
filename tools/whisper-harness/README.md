# whisper.cpp crash harness (v4.3 investigation)

harness.cpp does what app/src/main/cpp/whisper_jni.cpp does: it loads the model once and calls whisper_full with translate on, language auto and 4 threads.
It was cross-built for aarch64 with the app's flags (GGML_NATIVE=OFF, GGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16) and run
under `qemu-aarch64 -cpu cortex-a76`, an ARMv8.2 core like the Snapdragon 865 with no i8mm or SVE. It used ggml-tiny-q5_1 and 25 s of public-domain Spanish speech:

    harness model.bin chunk.wav [stackKB] [concurrent]
    default stack, 1 run      -> exit 0, "lang=es", one translated segment
    1016 KB stack, 1 run      -> exit 0 (an Android-sized thread stack is enough)
    default stack, 2 at once  -> exit 139 (SIGSEGV): two whisper_full calls on one context crash

## Model speed and memory (v4.4, 2026-12-13)

Box: x86-64, whisper-cli at c331e9c, 4 threads, 25 s Spanish clip (`next25.wav`), `-l auto`. Wall time includes model load.

| Model | File size | Transcribe | Translate (-tr) | Box s/s audio | Peak buffers (model + kv + compute) | Phone estimate (SD865, ×3) |
|---|---|---|---|---|---|---|
| tiny-q5_1 | 32 MB | 1.5 s | 4.5 s | 0.06 | ~165 MB | 0.18 s/s → ~2 min per 10 min |
| base-q5_1 | 60 MB | 2.9 s | 2.9 s | 0.12 | ~200 MB | 0.35 s/s → ~4 min per 10 min |
| small-q5_1 | 190 MB | 9.8 s | 9.7 s | 0.39 | ~350 MB | 1.2 s/s → ~12 min per 10 min |
| medium-q5_0 | 539 MB | 41.1 s | 29.8 s | 1.2–1.6 | ~720 MB | 4.2 s/s → ~42 min per 10 min |
| large-v3-turbo-q5_0 | 574 MB | 42.8 s | 40.5 s | 1.7 | ~815 MB | 5.0 s/s → ~50 min per 10 min |
| large-v3-q5_0 | 1.08 GB | 61.4 s | 69.2 s | 2.5–2.8 | ~1.62 GB | 8.0 s/s → ~80 min per 10 min |

Turbo with `-tr` still printed Spanish (it was trained without translation), so the app treats it as transcript-only.
Medium and Large-v3 translated correctly ("…the ancient priest Ha-Kin… also means sun or day…"); Tiny/Base/Small garbled names.
The ×3 phone factor is an estimate (Snapdragon 865 big cores vs this box at 4 threads), not a phone measurement; sustained
runs on a phone also slow down when it gets hot.
