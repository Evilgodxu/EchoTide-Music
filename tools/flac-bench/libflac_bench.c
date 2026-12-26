// Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
#include <FLAC/stream_decoder.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

typedef struct {
    const uint8_t* data;
    size_t size;
    size_t pos;
    size_t frames;
    size_t samples;
    unsigned sample_rate;
    unsigned channels;
    unsigned bits_per_sample;
    FLAC__uint64 total_samples;
} BenchCtx;

static FLAC__StreamDecoderReadStatus read_cb(const FLAC__StreamDecoder* decoder, FLAC__byte buffer[],
                                             size_t* bytes, void* client_data) {
    (void)decoder;
    BenchCtx* ctx = (BenchCtx*)client_data;
    if (*bytes == 0) return FLAC__STREAM_DECODER_READ_STATUS_ABORT;
    if (ctx->pos >= ctx->size) {
        *bytes = 0;
        return FLAC__STREAM_DECODER_READ_STATUS_END_OF_STREAM;
    }
    size_t remaining = ctx->size - ctx->pos;
    size_t take = *bytes < remaining ? *bytes : remaining;
    memcpy(buffer, ctx->data + ctx->pos, take);
    ctx->pos += take;
    *bytes = take;
    return FLAC__STREAM_DECODER_READ_STATUS_CONTINUE;
}

static FLAC__StreamDecoderSeekStatus seek_cb(const FLAC__StreamDecoder* decoder,
                                             FLAC__uint64 absolute_byte_offset, void* client_data) {
    (void)decoder;
    BenchCtx* ctx = (BenchCtx*)client_data;
    if (absolute_byte_offset > ctx->size) return FLAC__STREAM_DECODER_SEEK_STATUS_ERROR;
    ctx->pos = (size_t)absolute_byte_offset;
    return FLAC__STREAM_DECODER_SEEK_STATUS_OK;
}

static FLAC__StreamDecoderTellStatus tell_cb(const FLAC__StreamDecoder* decoder,
                                             FLAC__uint64* absolute_byte_offset, void* client_data) {
    (void)decoder;
    BenchCtx* ctx = (BenchCtx*)client_data;
    *absolute_byte_offset = (FLAC__uint64)ctx->pos;
    return FLAC__STREAM_DECODER_TELL_STATUS_OK;
}

static FLAC__StreamDecoderLengthStatus length_cb(const FLAC__StreamDecoder* decoder,
                                                 FLAC__uint64* stream_length, void* client_data) {
    (void)decoder;
    BenchCtx* ctx = (BenchCtx*)client_data;
    *stream_length = (FLAC__uint64)ctx->size;
    return FLAC__STREAM_DECODER_LENGTH_STATUS_OK;
}

static FLAC__bool eof_cb(const FLAC__StreamDecoder* decoder, void* client_data) {
    (void)decoder;
    BenchCtx* ctx = (BenchCtx*)client_data;
    return ctx->pos >= ctx->size;
}

static FLAC__StreamDecoderWriteStatus write_cb(const FLAC__StreamDecoder* decoder,
                                               const FLAC__Frame* frame,
                                               const FLAC__int32* const buffer[],
                                               void* client_data) {
    (void)decoder;
    (void)buffer;
    BenchCtx* ctx = (BenchCtx*)client_data;
    ctx->frames++;
    ctx->samples += frame->header.blocksize;
    return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
}

static void metadata_cb(const FLAC__StreamDecoder* decoder, const FLAC__StreamMetadata* metadata,
                        void* client_data) {
    (void)decoder;
    BenchCtx* ctx = (BenchCtx*)client_data;
    if (metadata->type == FLAC__METADATA_TYPE_STREAMINFO) {
        ctx->sample_rate = metadata->data.stream_info.sample_rate;
        ctx->channels = metadata->data.stream_info.channels;
        ctx->bits_per_sample = metadata->data.stream_info.bits_per_sample;
        ctx->total_samples = metadata->data.stream_info.total_samples;
    }
}

static void error_cb(const FLAC__StreamDecoder* decoder, FLAC__StreamDecoderErrorStatus status,
                     void* client_data) {
    (void)decoder;
    (void)client_data;
    fprintf(stderr, "libFLAC decode error: %s\n", FLAC__StreamDecoderErrorStatusString[status]);
}

static uint64_t now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static uint8_t* read_file(const char* path, size_t* size_out) {
    FILE* file = fopen(path, "rb");
    if (!file) return NULL;
    if (fseek(file, 0, SEEK_END) != 0) { fclose(file); return NULL; }
    long size = ftell(file);
    if (size < 0) { fclose(file); return NULL; }
    if (fseek(file, 0, SEEK_SET) != 0) { fclose(file); return NULL; }
    uint8_t* data = (uint8_t*)malloc((size_t)size);
    if (!data) { fclose(file); return NULL; }
    if (fread(data, 1, (size_t)size, file) != (size_t)size) {
        free(data);
        fclose(file);
        return NULL;
    }
    fclose(file);
    *size_out = (size_t)size;
    return data;
}

static const char* base_name(const char* path) {
    const char* slash = strrchr(path, '/');
    if (!slash) slash = strrchr(path, '\\');
    return slash ? slash + 1 : path;
}

int main(int argc, char** argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: %s <flac>...\n", argv[0]);
        return 2;
    }
    const int kWarmup = 3;
    const int kRoundsPerGroup = 8;
    const int kGroups = 3;
    for (int arg = 1; arg < argc; arg++) {
        size_t size = 0;
        uint8_t* file = read_file(argv[arg], &size);
        if (!file) {
            fprintf(stderr, "read failed: %s\n", argv[arg]);
            return 1;
        }
        BenchCtx ctx;
        memset(&ctx, 0, sizeof(ctx));
        ctx.data = file;
        ctx.size = size;
        FLAC__StreamDecoder* decoder = FLAC__stream_decoder_new();
        if (!decoder) return 1;
        FLAC__stream_decoder_set_md5_checking(decoder, false);
        FLAC__StreamDecoderInitStatus init = FLAC__stream_decoder_init_stream(
            decoder, read_cb, seek_cb, tell_cb, length_cb, eof_cb, write_cb, metadata_cb, error_cb,
            &ctx);
        if (init != FLAC__STREAM_DECODER_INIT_STATUS_OK) {
            fprintf(stderr, "init failed: %s\n", FLAC__StreamDecoderInitStatusString[init]);
            return 1;
        }
        for (int i = 0; i < kWarmup; i++) {
            ctx.pos = 0;
            ctx.frames = 0;
            ctx.samples = 0;
            FLAC__stream_decoder_reset(decoder);
            if (!FLAC__stream_decoder_process_until_end_of_stream(decoder)) {
                fprintf(stderr, "decode failed: %s\n", argv[arg]);
                return 1;
            }
        }
        if (ctx.frames == 0 || ctx.sample_rate == 0) {
            fprintf(stderr, "no samples decoded: %s\n", argv[arg]);
            return 1;
        }
        const size_t frames = ctx.frames;
        const size_t samples = ctx.samples;
        double best_us_per_frame = 1e30;
        for (int group = 0; group < kGroups; group++) {
            uint64_t start = now_ns();
            for (int round = 0; round < kRoundsPerGroup; round++) {
                ctx.pos = 0;
                ctx.frames = 0;
                ctx.samples = 0;
                FLAC__stream_decoder_reset(decoder);
                if (!FLAC__stream_decoder_process_until_end_of_stream(decoder)) {
                    fprintf(stderr, "decode failed: %s\n", argv[arg]);
                    return 1;
                }
            }
            uint64_t elapsed = now_ns() - start;
            double us_per_frame = (double)elapsed / 1000.0 / (kRoundsPerGroup * (double)frames);
            if (us_per_frame < best_us_per_frame) best_us_per_frame = us_per_frame;
        }
        double audio_seconds = (double)samples / (double)ctx.sample_rate;
        double realtime = audio_seconds / (best_us_per_frame * (double)frames / 1e6);
        printf("LIBFLAC-BENCH %s  %u bit / %u Hz / %u ch  %zu 帧  %.1f 秒音频\n",
               base_name(argv[arg]), ctx.bits_per_sample, ctx.sample_rate, ctx.channels, frames,
               audio_seconds);
        printf("LIBFLAC-BENCH   stream解码   %.2f µs/帧  %.1f× 实时\n", best_us_per_frame, realtime);
        FLAC__stream_decoder_delete(decoder);
        free(file);
    }
    return 0;
}
