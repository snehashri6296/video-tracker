# whisper.cpp crash harness (v4.3 investigation)

harness.cpp does what app/src/main/cpp/whisper_jni.cpp does: it loads the model once and calls whisper_full with translate on, language auto and 4 threads.
It was cross-built for aarch64 with the app's flags (GGML_NATIVE=OFF, GGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16) and run
under `qemu-aarch64 -cpu cortex-a76`, an ARMv8.2 core like the Snapdragon 865 with no i8mm or SVE. It used ggml-tiny-q5_1 and 25 s of public-domain Spanish speech:

    harness model.bin chunk.wav [stackKB] [concurrent]
    default stack, 1 run      -> exit 0, "lang=es", one translated segment
    1016 KB stack, 1 run      -> exit 0 (an Android-sized thread stack is enough)
    default stack, 2 at once  -> exit 139 (SIGSEGV): two whisper_full calls on one context crash
