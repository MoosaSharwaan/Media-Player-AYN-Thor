// Subtitles from a video's sound (D58): the audio out of the file at 16 kHz mono, then Whisper
// writing English as it listens. Shared by the app's JNI library and a PC command for testing.
#pragma once
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

enum { SP_OK = 0, SP_CANCELLED = 1, SP_NO_AUDIO = 2, SP_NO_MODEL = 3, SP_FAILED = 4 };
enum { SP_STAGE_AUDIO = 0, SP_STAGE_LISTEN = 1 };

typedef struct {
    void *user;
    void (*progress)(void *user, int stage, int percent);
    void (*segment)(void *user, int64_t start_ms, int64_t end_ms, const char *text);
    void (*language)(void *user, const char *code);
    int (*cancelled)(void *user);
} sp_callbacks;

/**
 * Decodes the audio track of the open file [fd] (read from its start, seeking as needed) to
 * 16 kHz mono floats in *out (malloc'd, caller frees). [languages] is a comma list ("ja,jpn") of
 * language tags to prefer; NULL or "" takes the file's main audio track.
 */
int sp_decode_audio(int fd, const char *languages, float **out, int *n, const sp_callbacks *cb);

/**
 * Finds the speech in [pcm] with the voice detector [vad], then has Whisper write each stretch of
 * it, so lines are timed against the speech itself and music or quiet is never guessed at.
 * [language] is the spoken language ("ja") when known, NULL to let Whisper tell from the first
 * stretch. [translate] has Whisper write English directly; otherwise it writes what is said, in
 * the language it's said in. The language heard is reported through cb->language.
 */
int sp_transcribe(const float *pcm, int n, const char *model, const char *vad, const char *language, int translate, int threads, const sp_callbacks *cb);

#ifdef __cplusplus
}
#endif
