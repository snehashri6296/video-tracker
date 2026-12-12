// Mirrors app/src/main/cpp/whisper_jni.cpp: init once, whisper_full(translate, auto lang, N threads) per 25 s chunk.
#include "whisper.h"
#include <pthread.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>
#include <string>

static std::vector<float> read_wav16k(const char *path) {
    FILE *f = fopen(path, "rb"); std::vector<float> out; if (!f) return out;
    fseek(f, 44, SEEK_SET); short s; while (fread(&s, 2, 1, f) == 1) out.push_back(s / 32768.0f); fclose(f); return out;
}
struct Job { whisper_context *ctx; std::vector<float> *pcm; int threads; int id; };
static void *run(void *a) {
    Job *j = (Job *)a;
    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.translate = true; p.language = "auto"; p.n_threads = j->threads; p.no_context = true;
    p.print_progress = p.print_realtime = p.print_special = p.print_timestamps = false; p.suppress_blank = true;
    int rc = whisper_full(j->ctx, p, j->pcm->data(), (int)j->pcm->size());
    int n = whisper_full_n_segments(j->ctx);
    printf("[job %d] rc=%d lang=%s segs=%d\n", j->id, rc, whisper_lang_str(whisper_full_lang_id(j->ctx)), n);
    for (int i = 0; i < n; i++) printf("[job %d] %lld-%lld %s\n", j->id, (long long)whisper_full_get_segment_t0(j->ctx, i) * 10, (long long)whisper_full_get_segment_t1(j->ctx, i) * 10, whisper_full_get_segment_text(j->ctx, i));
    fflush(stdout); return nullptr;
}
int main(int argc, char **argv) {
    // harness model wav stackKB concurrent
    const char *model = argv[1]; auto pcm = read_wav16k(argv[2]);
    size_t stackKB = argc > 3 ? atoi(argv[3]) : 0; int conc = argc > 4 ? atoi(argv[4]) : 1;
    whisper_context_params cp = whisper_context_default_params(); cp.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(model, cp);
    if (!ctx) { printf("init failed\n"); return 2; }
    std::vector<pthread_t> ts(conc); std::vector<Job> jobs(conc);
    for (int i = 0; i < conc; i++) {
        jobs[i] = {ctx, &pcm, 4, i};
        pthread_attr_t at; pthread_attr_init(&at); if (stackKB) pthread_attr_setstacksize(&at, stackKB * 1024);
        pthread_create(&ts[i], &at, run, &jobs[i]);
    }
    for (auto &t : ts) pthread_join(t, nullptr);
    whisper_free(ctx); printf("OK\n"); return 0;
}
