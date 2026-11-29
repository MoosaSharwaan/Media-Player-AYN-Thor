// PC test of the same code the Thor runs:
//   speech_cli <video> <model> <vad> [languages] [threads]  →  SRT on stdout, progress on stderr.
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>

#include "speech_core.h"

static int count = 0;

static void progress(void *u, int stage, int percent) { (void) u; if (percent % 10 == 0) fprintf(stderr, "%s %d%%\n", stage == SP_STAGE_AUDIO ? "audio" : "listen", percent); }
static void language(void *u, const char *code) { (void) u; fprintf(stderr, "spoken: %s\n", code); }
static int cancelled(void *u) { (void) u; return 0; }

static void stamp(int64_t ms) { printf("%02d:%02d:%02d,%03d", (int) (ms / 3600000), (int) (ms / 60000 % 60), (int) (ms / 1000 % 60), (int) (ms % 1000)); }

static void segment(void *u, int64_t a, int64_t b, const char *text) {
    (void) u;
    printf("%d\n", ++count); stamp(a); printf(" --> "); stamp(b); printf("\n%s\n\n", text);
    fflush(stdout);
}

int main(int argc, char **argv) {
    if (argc < 4) { fprintf(stderr, "usage: %s video model vad [languages] [threads]\n", argv[0]); return 2; }
    int fd = open(argv[1], O_RDONLY);
    if (fd < 0) { perror("open"); return 1; }
    const char *langs = argc > 4 ? argv[4] : NULL;
    int threads = argc > 5 ? atoi(argv[5]) : 4;
    sp_callbacks cb = { NULL, progress, segment, language, cancelled };
    float *pcm = NULL;
    int n = 0;
    struct timespec t0, t1, t2;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    int r = sp_decode_audio(fd, langs, &pcm, &n, &cb);
    clock_gettime(CLOCK_MONOTONIC, &t1);
    fprintf(stderr, "decode: %d, %.1f s of sound in %.2f s\n", r, n / 16000.0, (t1.tv_sec - t0.tv_sec) + (t1.tv_nsec - t0.tv_nsec) / 1e9);
    if (r != SP_OK) return 1;
    // Whisper takes "ja", not "jpn": the first two-letter code in the list, if any.
    char spoken[8] = "";
    if (langs) for (const char *p = langs; *p;) { const char *e = p; while (*e && *e != ',') e++; if (e - p == 2) { spoken[0] = p[0]; spoken[1] = p[1]; break; } p = *e ? e + 1 : e; }
    r = sp_transcribe(pcm, n, argv[2], argv[3], spoken[0] ? spoken : NULL, getenv("SP_TRANSLATE") != NULL, threads, &cb);
    clock_gettime(CLOCK_MONOTONIC, &t2);
    fprintf(stderr, "listen: %d in %.1f s\n", r, (t2.tv_sec - t1.tv_sec) + (t2.tv_nsec - t1.tv_nsec) / 1e9);
    free(pcm);
    close(fd);
    return r;
}
