/*
 * 针对 0003 的决定性测试：以真实 .ain 为种子，做截断 / 位翻转 / 长度字段破坏，
 * 在 ASan+UBSan 下反复调用 s39ain_init()。任何越界读写都会被抓到。
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include "utfsjis.h"
#include "s39ain.h"
#include "stubs.h"

void resolve_module(S39AIN_DLLINF *dll) { (void)dll; }
void v_set_names(int count, char **names) { (void)count; (void)names; }
static int enc_locked;
void sys_setDefaultCharacterEncoding(CharacterEncoding e, bool locked) { (void)e; if (locked) enc_locked = 1; }
bool sys_isCharacterEncodingLocked(void) { return enc_locked != 0; }

#define MAXINPUT (4 * 1024 * 1024)

static unsigned long long rng_state = 0x9E3779B97F4A7C15ULL;
static unsigned rnd(void) {
    rng_state ^= rng_state << 13;
    rng_state ^= rng_state >> 7;
    rng_state ^= rng_state << 17;
    return (unsigned)(rng_state >> 32);
}

static void write_file(const char *path, const uint8_t *data, size_t len) {
    FILE *f = fopen(path, "wb");
    if (!f) { perror("fopen"); exit(2); }
    if (len) fwrite(data, 1, len, f);
    fclose(f);
}

int main(int argc, char **argv) {
    int rounds = argc > 1 ? atoi(argv[1]) : 200;
    const char *seed_path = argc > 2 ? argv[2] : "/sdcard/Test/escalayer/System39.ain";
    const char *tmp = "/data/local/tmp/mut.ain";

    FILE *f = fopen(seed_path, "rb");
    if (!f) { fprintf(stderr, "cannot open seed %s\n", seed_path); return 2; }
    uint8_t *seed = malloc(MAXINPUT);
    size_t seedlen = fread(seed, 1, MAXINPUT, f);
    fclose(f);
    printf("seed=%s bytes=%zu\n", seed_path, seedlen);

    uint8_t *work = malloc(MAXINPUT);
    int accepted = 0, rejected = 0;

    /* 1) 截断：从头部到全长，均匀取点 */
    size_t step = seedlen / 400 ? seedlen / 400 : 1;
    for (size_t cut = 16; cut <= seedlen; cut += step) {
        write_file(tmp, seed, cut);
        S39AIN ain;
        memset(&ain, 0, sizeof ain);
        if (s39ain_init(tmp, &ain)) { accepted++; s39ain_reset(&ain); } else rejected++;
    }
    printf("truncation: accepted=%d rejected=%d\n", accepted, rejected);

    /* 2) 位翻转：真实文件里随机改若干字节（长度字段自然被覆盖） */
    accepted = rejected = 0;
    for (int r = 0; r < rounds; r++) {
        memcpy(work, seed, seedlen);
        int flips = 1 + (int)(rnd() % 24);
        for (int k = 0; k < flips; k++) {
            size_t pos = rnd() % seedlen;
            work[pos] ^= (uint8_t)(1u << (rnd() % 8));
        }
        write_file(tmp, work, seedlen);
        S39AIN ain;
        memset(&ain, 0, sizeof ain);
        if (s39ain_init(tmp, &ain)) { accepted++; s39ain_reset(&ain); } else rejected++;
    }
    printf("bitflip: rounds=%d accepted=%d rejected=%d\n", rounds, accepted, rejected);

    /* 3) 头部附近的长度字段暴力替换（前 64 字节里的每个位置写成极端值） */
    accepted = rejected = 0;
    const uint32_t extremes[] = { 0, 1, 0x7f, 0x80, 0xff, 0x100, 0xffff, 0x7fffffff, 0xffffffffu };
    for (size_t pos = 16; pos < 64 && pos + 4 <= seedlen; pos++) {
        for (size_t ei = 0; ei < sizeof(extremes) / sizeof(extremes[0]); ei++) {
            memcpy(work, seed, seedlen);
            memcpy(work + pos, &extremes[ei], 4);
            write_file(tmp, work, seedlen);
            S39AIN ain;
            memset(&ain, 0, sizeof ain);
            if (s39ain_init(tmp, &ain)) { accepted++; s39ain_reset(&ain); } else rejected++;
        }
    }
    printf("length-table: accepted=%d rejected=%d\n", accepted, rejected);

    free(seed);
    free(work);
    printf("RESULT: no crash under sanitizers\n");
    return 0;
}


