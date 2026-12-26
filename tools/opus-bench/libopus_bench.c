// Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
#include <opus.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

typedef struct {
    uint8_t* data;
    int len;
} Packet;

typedef struct {
    Packet* packets;
    int count;
    long long samples;
} Vector;

static uint64_t now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static uint32_t read_be32(const uint8_t* p) {
    return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 8) | p[3];
}

static int load_vector(const char* path, Vector* out) {
    FILE* file = fopen(path, "rb");
    if (!file) return 0;
    fseek(file, 0, SEEK_END);
    long size = ftell(file);
    fseek(file, 0, SEEK_SET);
    uint8_t* raw = (uint8_t*)malloc((size_t)size);
    if (!raw || fread(raw, 1, (size_t)size, file) != (size_t)size) {
        fclose(file);
        free(raw);
        return 0;
    }
    fclose(file);
    int capacity = 256;
    Packet* packets = (Packet*)malloc(sizeof(Packet) * capacity);
    int count = 0;
    size_t offset = 0;
    while (offset + 8 <= (size_t)size) {
        int len = (int)read_be32(raw + offset);
        offset += 8;
        if (len <= 0 || offset + (size_t)len > (size_t)size) break;
        if (count == capacity) {
            capacity *= 2;
            packets = (Packet*)realloc(packets, sizeof(Packet) * capacity);
        }
        packets[count].data = (uint8_t*)malloc((size_t)len);
        memcpy(packets[count].data, raw + offset, (size_t)len);
        packets[count].len = len;
        offset += (size_t)len;
        count++;
    }
    free(raw);
    out->packets = packets;
    out->count = count;
    out->samples = 0;
    return count > 0;
}

static void free_vector(Vector* vector) {
    for (int i = 0; i < vector->count; ++i) free(vector->packets[i].data);
    free(vector->packets);
}

static const char* base_name(const char* path) {
    const char* slash = strrchr(path, '/');
    if (!slash) slash = strrchr(path, '\\');
    return slash ? slash + 1 : path;
}

static long long run_round(OpusDecoder* decoder, const Vector* vector, float* pcm) {
    long long samples = 0;
    for (int i = 0; i < vector->count; ++i) {
        int produced = opus_decode_float(decoder, vector->packets[i].data,
                                         vector->packets[i].len, pcm, 5760, 0);
        if (produced < 0) return -1;
        samples += produced;
    }
    return samples;
}

int main(int argc, char** argv) {
    if (argc < 3) {
        fprintf(stderr, "usage: %s <channels> <bitfile>...\n", argv[0]);
        return 2;
    }
    int channels = atoi(argv[1]);
    const int kWarmup = 3;
    const int kRoundsPerGroup = 8;
    const int kGroups = 3;
    float* pcm = (float*)malloc(sizeof(float) * 5760 * 2);
    for (int arg = 2; arg < argc; ++arg) {
        Vector vector;
        if (!load_vector(argv[arg], &vector)) {
            fprintf(stderr, "load failed: %s\n", argv[arg]);
            free(pcm);
            return 1;
        }
        int err = 0;
        OpusDecoder* decoder = opus_decoder_create(48000, channels, &err);
        if (!decoder || err != OPUS_OK) {
            fprintf(stderr, "decoder create failed\n");
            free_vector(&vector);
            free(pcm);
            return 1;
        }
        for (int round = 0; round < kWarmup; ++round) {
            long long produced = run_round(decoder, &vector, pcm);
            if (produced < 0) {
                fprintf(stderr, "decode failed: %s\n", argv[arg]);
                opus_decoder_destroy(decoder);
                free_vector(&vector);
                free(pcm);
                return 1;
            }
            vector.samples = produced;
        }
        double best_us_per_packet = 1e30;
        for (int group = 0; group < kGroups; ++group) {
            uint64_t start = now_ns();
            for (int round = 0; round < kRoundsPerGroup; ++round) {
                if (run_round(decoder, &vector, pcm) < 0) {
                    fprintf(stderr, "decode failed: %s\n", argv[arg]);
                    opus_decoder_destroy(decoder);
                    free_vector(&vector);
                    free(pcm);
                    return 1;
                }
            }
            uint64_t elapsed = now_ns() - start;
            double us = (double)elapsed / 1000.0 /
                        ((double)kRoundsPerGroup * (double)vector.count);
            if (us < best_us_per_packet) best_us_per_packet = us;
        }
        double audio_seconds = (double)vector.samples / 48000.0;
        printf("LIBOPUS-BENCH %s ch=%d %d 包 %.2f 秒音频  %.2f µs/包  %.1f× 实时\n",
               base_name(argv[arg]), channels, vector.count, audio_seconds,
               best_us_per_packet,
               audio_seconds / (best_us_per_packet * vector.count * 1e-6));
        opus_decoder_destroy(decoder);
        free_vector(&vector);
    }
    free(pcm);
    return 0;
}
