#include "speech_core.h"

#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libswresample/swresample.h>

#include "whisper.h"

#define RATE 16000

// ---- reading the file through its descriptor (Android hands out content:// files as one) ----

static int fd_read(void *opaque, uint8_t *buf, int size) {
    int fd = *(int *) opaque;
    ssize_t r;
    do { r = read(fd, buf, (size_t) size); } while (r < 0 && errno == EINTR);
    if (r == 0) return AVERROR_EOF;
    return r < 0 ? AVERROR(errno) : (int) r;
}

static int64_t fd_seek(void *opaque, int64_t offset, int whence) {
    int fd = *(int *) opaque;
    if (whence == AVSEEK_SIZE) {
        struct stat st;
        return fstat(fd, &st) == 0 ? (int64_t) st.st_size : -1;
    }
    return lseek(fd, (off_t) offset, whence & ~AVSEEK_FORCE);
}

static int matches(const char *list, const char *tag) {
    if (!list || !*list || !tag) return 0;
    size_t len = strlen(tag);
    for (const char *p = list; *p;) {
        const char *end = strchr(p, ',');
        size_t n = end ? (size_t) (end - p) : strlen(p);
        if (n == len && strncasecmp(p, tag, n) == 0) return 1;
        if (!end) break;
        p = end + 1;
    }
    return 0;
}

static int append(float **buf, int *n, int *cap, const float *src, int count) {
    if (*n + count > *cap) {
        int next = *cap ? *cap + *cap / 4 : RATE * 60;
        while (next < *n + count) next += next / 4;
        float *grown = realloc(*buf, (size_t) next * sizeof(float));
        if (!grown) return -1;
        *buf = grown;
        *cap = next;
    }
    memcpy(*buf + *n, src, (size_t) count * sizeof(float));
    *n += count;
    return 0;
}

int sp_decode_audio(int fd, const char *languages, float **out, int *n, const sp_callbacks *cb) {
    *out = NULL;
    *n = 0;
    int result = SP_FAILED, cap = 0, last_percent = -1;
    AVFormatContext *fmt = NULL;
    AVIOContext *io = NULL;
    AVCodecContext *dec = NULL;
    SwrContext *swr = NULL;
    AVPacket *pkt = av_packet_alloc();
    AVFrame *frame = av_frame_alloc();
    float *chunk = NULL;
    int chunk_cap = 0;
    int fd_copy = fd;
    lseek(fd, 0, SEEK_SET);

    const int io_size = 1 << 16;
    uint8_t *io_buf = av_malloc(io_size);
    io = avio_alloc_context(io_buf, io_size, 0, &fd_copy, fd_read, NULL, fd_seek);
    fmt = avformat_alloc_context();
    if (!pkt || !frame || !io || !fmt) goto done;
    fmt->pb = io;
    if (avformat_open_input(&fmt, NULL, NULL, NULL) < 0) { fmt = NULL; goto done; }
    if (avformat_find_stream_info(fmt, NULL) < 0) goto done;

    // The audio track in the wanted language, else the file's main one.
    int index = -1;
    for (unsigned i = 0; i < fmt->nb_streams && index < 0; i++) {
        AVStream *s = fmt->streams[i];
        AVDictionaryEntry *lang = av_dict_get(s->metadata, "language", NULL, 0);
        if (s->codecpar->codec_type == AVMEDIA_TYPE_AUDIO && lang && matches(languages, lang->value)) index = (int) i;
    }
    if (index < 0) index = av_find_best_stream(fmt, AVMEDIA_TYPE_AUDIO, -1, -1, NULL, 0);
    if (index < 0) { result = SP_NO_AUDIO; goto done; }
    AVStream *stream = fmt->streams[index];
    for (unsigned i = 0; i < fmt->nb_streams; i++) fmt->streams[i]->discard = (int) i == index ? AVDISCARD_DEFAULT : AVDISCARD_ALL;

    const AVCodec *codec = avcodec_find_decoder(stream->codecpar->codec_id);
    if (!codec) { result = SP_NO_AUDIO; goto done; }
    dec = avcodec_alloc_context3(codec);
    if (!dec || avcodec_parameters_to_context(dec, stream->codecpar) < 0) goto done;
    if (avcodec_open2(dec, codec, NULL) < 0) { result = SP_NO_AUDIO; goto done; }

    int64_t duration = fmt->duration > 0 ? fmt->duration : 0;
    // Room for the whole sound up front (from the length the file gives), so a long film never
    // needs a copy twice its size while growing.
    if (duration > 0 && duration < (int64_t) 6 * 3600 * AV_TIME_BASE) {
        cap = (int) (duration * RATE / AV_TIME_BASE) + 2 * RATE;
        *out = malloc((size_t) cap * sizeof(float));
        if (!*out) { cap = 0; goto done; }
    }
    int eof = 0;
    while (!eof) {
        if (cb && cb->cancelled && cb->cancelled(cb->user)) { result = SP_CANCELLED; goto done; }
        int r = av_read_frame(fmt, pkt);
        if (r < 0) { eof = 1; avcodec_send_packet(dec, NULL); }
        else if (pkt->stream_index != index) { av_packet_unref(pkt); continue; }
        else {
            if (duration > 0 && pkt->pts != AV_NOPTS_VALUE && cb && cb->progress) {
                int64_t us = av_rescale_q(pkt->pts - (stream->start_time == AV_NOPTS_VALUE ? 0 : stream->start_time), stream->time_base, AV_TIME_BASE_Q);
                int percent = (int) (us * 100 / duration);
                if (percent > 100) percent = 100;
                if (percent != last_percent && percent >= 0) { last_percent = percent; cb->progress(cb->user, SP_STAGE_AUDIO, percent); }
            }
            r = avcodec_send_packet(dec, pkt);
            av_packet_unref(pkt);
            if (r < 0 && r != AVERROR(EAGAIN)) continue; // a damaged packet: skip it
        }
        while (avcodec_receive_frame(dec, frame) == 0) {
            if (!swr) {
                AVChannelLayout mono = AV_CHANNEL_LAYOUT_MONO;
                AVChannelLayout in = frame->ch_layout;
                if (in.nb_channels == 0) av_channel_layout_default(&in, dec->ch_layout.nb_channels ? dec->ch_layout.nb_channels : 2);
                if (swr_alloc_set_opts2(&swr, &mono, AV_SAMPLE_FMT_FLT, RATE, &in, frame->format, frame->sample_rate, 0, NULL) < 0 || swr_init(swr) < 0) goto done;
            }
            int room = swr_get_out_samples(swr, frame->nb_samples);
            if (room > chunk_cap) {
                float *grown = realloc(chunk, (size_t) room * sizeof(float));
                if (!grown) goto done;
                chunk = grown;
                chunk_cap = room;
            }
            uint8_t *dst = (uint8_t *) chunk;
            int got = swr_convert(swr, &dst, room, (const uint8_t **) frame->extended_data, frame->nb_samples);
            if (got > 0 && append(out, n, &cap, chunk, got) < 0) goto done;
            av_frame_unref(frame);
        }
    }
    if (swr) {
        int room = swr_get_out_samples(swr, 0);
        if (room > 0) {
            float *tail = malloc((size_t) room * sizeof(float));
            uint8_t *dst = (uint8_t *) tail;
            int got = tail ? swr_convert(swr, &dst, room, NULL, 0) : 0;
            if (got > 0) append(out, n, &cap, tail, got);
            free(tail);
        }
    }
    result = *n > 0 ? SP_OK : SP_NO_AUDIO;

done:
    if (result != SP_OK) { free(*out); *out = NULL; *n = 0; }
    free(chunk);
    swr_free(&swr);
    avcodec_free_context(&dec);
    if (fmt) avformat_close_input(&fmt);
    if (io) { av_freep(&io->buffer); avio_context_free(&io); }
    av_frame_free(&frame);
    av_packet_free(&pkt);
    return result;
}

// ---- listening ----

struct listen_state { const sp_callbacks *cb; int64_t offset_ms; int done, total, last; };

static void on_segment(struct whisper_context *ctx, struct whisper_state *state, int n_new, void *user) {
    struct listen_state *s = user;
    (void) state;
    int total = whisper_full_n_segments(ctx);
    for (int i = total - n_new; i < total; i++) {
        if (s->cb && s->cb->segment) {
            s->cb->segment(s->cb->user, s->offset_ms + whisper_full_get_segment_t0(ctx, i) * 10,
                s->offset_ms + whisper_full_get_segment_t1(ctx, i) * 10, whisper_full_get_segment_text(ctx, i));
        }
    }
}

static bool on_abort(void *user) {
    const sp_callbacks *cb = ((struct listen_state *) user)->cb;
    return cb && cb->cancelled && cb->cancelled(cb->user);
}

static void quiet_log(enum ggml_log_level level, const char *text, void *user) { (void) level; (void) text; (void) user; }

/** Stretches of speech, joined while the pause between is short and the whole stays under 25 s. */
typedef struct { int start, end; } span;

static int speech_spans(const float *pcm, int n, const char *vad, int threads, span **out) {
    *out = NULL;
    struct whisper_vad_context_params vp = whisper_vad_default_context_params();
    vp.n_threads = threads;
    vp.use_gpu = false;
    struct whisper_vad_context *vctx = whisper_vad_init_from_file_with_params(vad, vp);
    if (!vctx) return -1;
    struct whisper_vad_params params = whisper_vad_default_params();
    params.speech_pad_ms = 200;
    struct whisper_vad_segments *segs = whisper_vad_segments_from_samples(vctx, params, pcm, n);
    int count = segs ? whisper_vad_segments_n_segments(segs) : 0;
    span *spans = calloc((size_t) (count > 0 ? count : 1), sizeof(span));
    int m = 0;
    for (int i = 0; i < count; i++) {
        int a = (int) (whisper_vad_segments_get_segment_t0(segs, i) * RATE / 100);
        int b = (int) (whisper_vad_segments_get_segment_t1(segs, i) * RATE / 100);
        if (a < 0) a = 0;
        if (b > n) b = n;
        if (b <= a) continue;
        if (m > 0 && a - spans[m - 1].end < RATE && b - spans[m - 1].start <= 25 * RATE) spans[m - 1].end = b;
        else spans[m++] = (span) { a, b };
    }
    if (segs) whisper_vad_free_segments(segs);
    whisper_vad_free(vctx);
    *out = spans;
    return m;
}

int sp_transcribe(const float *pcm, int n, const char *model, const char *vad, const char *language, int translate, int threads, const sp_callbacks *cb) {
    whisper_log_set(quiet_log, NULL);
    span *spans = NULL;
    int count = speech_spans(pcm, n, vad, threads, &spans);
    if (count < 0) return SP_NO_MODEL;
    struct whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    struct whisper_context *ctx = whisper_init_from_file_with_params(model, cparams);
    if (!ctx) { free(spans); return SP_NO_MODEL; }

    struct listen_state state = { cb, 0, 0, 0, -1 };
    for (int i = 0; i < count; i++) state.total += spans[i].end - spans[i].start;
    char spoken[8] = "";
    if (language && *language) snprintf(spoken, sizeof spoken, "%s", language);

    int result = SP_OK;
    for (int i = 0; i < count && result == SP_OK; i++) {
        struct whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_BEAM_SEARCH);
        p.beam_search.beam_size = 2;
        p.n_threads = threads;
        p.translate = translate != 0;
        // Told, or found in the first stretch and kept, so it never flips halfway through.
        p.language = spoken[0] ? spoken : "auto";
        p.print_progress = false;
        p.print_realtime = false;
        p.print_timestamps = false;
        p.print_special = false;
        p.suppress_blank = true;
        p.suppress_nst = true;
        p.no_context = false; // names and wording carry on from the stretch before
        p.new_segment_callback = on_segment;
        p.new_segment_callback_user_data = &state;
        p.abort_callback = on_abort;
        p.abort_callback_user_data = &state;
        state.offset_ms = (int64_t) spans[i].start * 1000 / RATE;
        int len = spans[i].end - spans[i].start;
        if (whisper_full(ctx, p, pcm + spans[i].start, len) != 0) result = on_abort(&state) ? SP_CANCELLED : SP_FAILED;
        if (!spoken[0]) snprintf(spoken, sizeof spoken, "%s", whisper_lang_str(whisper_full_lang_id(ctx)));
        state.done += len;
        int percent = (int) ((int64_t) state.done * 100 / (state.total ? state.total : 1));
        if (cb && cb->progress && percent != state.last) { state.last = percent; cb->progress(cb->user, SP_STAGE_LISTEN, percent); }
        if (on_abort(&state)) result = SP_CANCELLED;
    }
    if (result == SP_OK && cb && cb->language) cb->language(cb->user, spoken[0] ? spoken : "en");
    whisper_free(ctx);
    free(spans);
    return result;
}
