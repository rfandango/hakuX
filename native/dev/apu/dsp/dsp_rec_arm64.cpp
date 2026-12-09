/*
 * hakuX native core — ARM64 (AArch64) JIT recompiler for the MCPX GP DSP56300.
 *
 * Architecture, block compilation, CCR liveness, and randomized bit-exact
 * self-test adapted from crazyriddler/xbased v1.3.0 (GPLv3).
 *
 * Each compiled DSP56300 word matches the interpreter (dsp_cpu.c,
 * dsp_emu.c.inc) bit-for-bit: accumulators A and B stay pinned in x22/x23
 * (56 bits at the top of 64 so native ADDS/SUBS give DSP carry, overflow,
 * sign, and zero directly), dead CCR writes are elided, DO loop bodies loop
 * in place with lazy CCR materialization, and rare/uncompiled words cleanly
 * fall back to the interpreter.
 */
#if defined(__aarch64__)

#include <algorithm>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <vector>

#include <sys/mman.h>
#if defined(__APPLE__)
#include <libkern/OSCacheControl.h>
#include <pthread.h>
#endif

extern "C" {
#include "dsp_cpu.h"
#include "dsp_dma.h"
#include "dsp_state.h"
#include "dsp_rec.h"
#include "dsp.h"
void nc_log(const char *tag, const char *fmt, ...);
}

#include "arm64asm.h"

namespace {

using namespace a64;

/* Fixed AAPCS64 register assignment (x18 is never touched):
 *   x19: dsp_core_t *core
 *   x20: Ctx *ctx
 *   x21: int64_t budget
 *   x22: Accumulator A (bits 63..8 = 56-bit A, bits 7..0 = 0)
 *   x23: Accumulator B (bits 63..8 = 56-bit B, bits 7..0 = 0)
 *   x24: lazy CCR value (56-bit result in top 56 bits)
 *   x25: lazy CCR C|V flags (bit 31 = pending)
 *   x26: rT0 (move temp 0, callee-saved -> never needs spilling)
 *   x27: rT1 (move temp 1, callee-saved -> never needs spilling)
 *   x28: rT2 (move temp 2 / EA1, callee-saved -> never needs spilling)
 *   x6:  rCCR (caller-saved CCR accumulator during ALU op)
 *   x7:  rCMP (caller-saved temp for CMP result)
 *   x15: rT3 (move temp 3 / EA2 in pm_8, spilled to [sp, #0] across C calls)
 *   [sp, #8]: REP loop counter (64-bit)
 */
constexpr Reg rCORE = X19;
constexpr Reg rCTX  = X20;
constexpr Reg rBUD  = X21;
constexpr Reg rA    = X22;
constexpr Reg rB    = X23;
constexpr Reg rLAZV = X24;
constexpr Reg rLAZF = X25;
constexpr Reg rT0   = X26;
constexpr Reg rT1   = X27;
constexpr Reg rT2   = X28;
constexpr Reg rCCR  = X6;
constexpr Reg rCMP  = X7;
constexpr Reg rT3   = X15;

constexpr uint32_t SLOT_T3  = 16;
constexpr uint32_t SLOT_REP = 24;

/* DSP condition code bits */
enum { F_C = 1, F_V = 2, F_Z = 4, F_N = 8, F_U = 0x10, F_E = 0x20, F_L = 0x40, F_ALL = 0x3f };

const int SR_LF = 1 << DSP_SR_LF;
const int SR_GUARD = 1 << DSP_SR_T;

int scale_of(uint32_t sr) { return (sr >> DSP_SR_S0) & 3; }
/* Block key: S1:S0 | (SM ? 4 : 0) */
int mode_of(const dsp_core_t *c) { return scale_of(c->registers[DSP_REG_SR]) | ((c->sr_ext >> 18) & 4); }

uint32_t ROFF(int i) { return (uint32_t)(offsetof(dsp_core_t, registers) + 4u * (unsigned)i); }
constexpr uint32_t OFF_PC   = (uint32_t)offsetof(dsp_core_t, pc);

struct Rec;

/* Shared context pinned in x20 */
struct Ctx {
    Rec *rec;
    uint32_t *xram;
    uint32_t *yram;
    uint32_t *mix;
    int native_irq;
    /* emu_ccr_update_e_u_n_z's E, U, N for each scaling mode by bits 55..45 (v >> 53) */
    uint8_t eun[4][2048];
};

constexpr uint32_t OFF_CTX_XRAM = (uint32_t)offsetof(Ctx, xram);
constexpr uint32_t OFF_CTX_YRAM = (uint32_t)offsetof(Ctx, yram);
constexpr uint32_t OFF_CTX_MIX  = (uint32_t)offsetof(Ctx, mix);
constexpr uint32_t OFF_CTX_EUN  = (uint32_t)offsetof(Ctx, eun);

/* Platform W^X & I-cache helpers */
inline void jit_write_begin()
{
#if defined(__APPLE__)
    pthread_jit_write_protect_np(0);
#endif
}

inline void jit_write_end(void *start, size_t len)
{
#if defined(__APPLE__)
    pthread_jit_write_protect_np(1);
    if (len) sys_icache_invalidate(start, len);
#else
    if (len) __builtin___clear_cache((char *)start, (char *)start + len);
#endif
}

struct JitWriteGuard {
    void *start = nullptr;
    size_t len = 0;
    JitWriteGuard() { jit_write_begin(); }
    void commit(void *s, size_t l) { start = s; len = l; }
    ~JitWriteGuard() { jit_write_end(start, len); }
};

void eun_tables(Ctx *x)
{
    for (int sc = 0; sc < 4; sc++) {
        for (uint32_t i = 0; i < 2048; i++) {
            const uint32_t b55_47 = i >> 2, b55_48 = i >> 3, b55_46 = i >> 1;
            const uint32_t b47 = (i >> 2) & 1, b46 = (i >> 1) & 1, b45 = i & 1, b48 = (i >> 3) & 1;
            uint8_t f = 0;
            if (sc == 3) {
                x->eun[sc][i] = 0;
                continue;
            }
            if (sc == 0) {
                if (b55_47 != 0 && b55_47 != 0x1ff) f |= F_E;
                if (b47 == b46) f |= F_U;
            } else if (sc == 1) {
                if (b55_48 != 0 && b55_48 != 0xff) f |= F_E;
                if (b48 == b47) f |= F_U;
            } else {
                if (b55_46 != 0 && b55_46 != 0x3ff) f |= F_E;
                if (b46 == b45) f |= F_U;
            }
            if (i & 0x400) f |= F_N;
            x->eun[sc][i] = f;
        }
    }
}

enum Kind {
    K_FALLBACK, K_PM, K_NOP, K_MOVE_XY_IMM, K_MOVE_X_LONG, K_JMP, K_JCC, K_JSR, K_RTS,
    K_BITBR, K_REP, K_ALUIMM, K_FB2, K_LOGIC_SR, K_DO_IMM, K_LUA_REL, K_LUA, K_SHIFT_IMM, K_MOVEP,
};

struct Ins {
    uint32_t pc = 0, w = 0, w2 = 0;
    int len = 1;
    Kind kind = K_FALLBACK;
    uint8_t fr = F_ALL, fw = 0, live = F_ALL;
    int touch = 3;
    uint32_t target = 0;
    int cc = -1;
    bool term = false;
    bool push = false;
    bool bset = false, bpp = false;
    int bspace = 0, breg = 0, bbit = 0;
    uint32_t baddr = 0;
    int space = 0;
    uint32_t count = 0, iw = 0, iw2 = 0;
    int ilen = 1;
    int preg = -1;
    int iop = 0, id = 0;
    uint32_t ix = 0;
    bool isext = false;
};

/* ---------------------------------------------------------------------- */
/* C helpers called by compiled ARM64 code                                */

extern "C" {
static uint32_t h_read_x(dsp_core_t *c, uint32_t a) { return dsp56k_read_memory(c, DSP_SPACE_X, a & 0xffffff); }
static uint32_t h_read_y(dsp_core_t *c, uint32_t a) { return dsp56k_read_memory(c, DSP_SPACE_Y, a & 0xffffff); }
static void h_write_y(dsp_core_t *c, uint32_t a, uint32_t v) { dsp56k_write_memory(c, DSP_SPACE_Y, a & 0xffffff, v); }
static uint32_t h_ea_rnn(dsp_core_t *c, uint32_t n)
{
    uint32_t cur = c->registers[DSP_REG_R0 + n];
    dsp56k_rec_update_rn(c, n, c->registers[DSP_REG_N0 + n]);
    uint32_t a = c->registers[DSP_REG_R0 + n];
    c->registers[DSP_REG_R0 + n] = cur;
    return a;
}
}

struct Rec {
    DSPState *dsp = nullptr;
    uint8_t *buf = nullptr, *p = nullptr, *end = nullptr;
    size_t size = 0;
    void *entry[8][DSP_PRAM_SIZE];
    void *warm[8][DSP_PRAM_SIZE];
    uint8_t la_cand[0x10000];
    uint32_t gen = 0xffffffffu;
    Ctx ctx;
    int64_t (*enter)(dsp_core_t *, void *, int64_t, Ctx *) = nullptr;
    uint8_t *exit_code = nullptr;
    uint8_t *code_base = nullptr;
    bool broken = false;
    size_t max_block = 64;
    uint64_t n_blocks = 0, n_resets = 0;
    uint64_t st_enter = 0, st_jit = 0, st_interp = 0, st_fallback = 0, st_unclean[8] = {};
    uint32_t st_fb_pc[DSP_PRAM_SIZE];
    uint32_t st_frames = 0;
    uint64_t st_compile_ns = 0, st_frame_compile_ns = 0, st_max_frame_compile_ns = 0, st_deferred = 0;
    uint64_t run_compile_ns = 0;

    bool init();
    void reset();
    void scan();
    void *compile(uint32_t pc, int mode);
    bool clean() const;
};

extern "C" {
static bool h_write_x(Ctx *x, uint32_t a, uint32_t v)
{
    dsp_core_t *c = &x->rec->dsp->core;
    dsp56k_write_memory(c, DSP_SPACE_X, a & 0xffffff, v);
    return !x->rec->clean() || c->is_idle;
}

static void h_fallback(Ctx *x, uint32_t pc)
{
    dsp_core_t *c = &x->rec->dsp->core;
    x->rec->st_fallback++;
    x->rec->st_fb_pc[pc & 0xfff]++;
    c->pc = pc;
    dsp56k_execute_instruction(c);
}

static bool h_fallback2(Ctx *x, uint32_t pc, uint32_t next)
{
    dsp_core_t *c = &x->rec->dsp->core;
    x->rec->st_fallback++;
    x->rec->st_fb_pc[pc & 0xfff]++;
    c->pc = pc;
    dsp56k_execute_instruction(c);
    return c->pc == next && !c->is_idle && x->rec->clean();
}

static bool h_push(Ctx *x, uint32_t ret)
{
    dsp_core_t *c = &x->rec->dsp->core;
    dsp56k_rec_stack_push(c, ret, c->registers[DSP_REG_SR]);
    if (c->interrupt_counter) {
        x->native_irq = 1;
        return false;
    }
    return true;
}

static void h_rts(Ctx *x)
{
    dsp_core_t *c = &x->rec->dsp->core;
    c->pc = dsp56k_rec_stack_pop_pc(c);
    dsp56k_rec_loop_check(c);
    if (c->interrupt_counter) {
        x->native_irq = 1;
    }
}

static void h_loop_check(Ctx *x)
{
    dsp_core_t *c = &x->rec->dsp->core;
    dsp56k_rec_loop_check(c);
    if (c->interrupt_counter) {
        x->native_irq = 1;
    }
}

static bool h_loop_end(Ctx *x, int mode)
{
    dsp_core_t *c = &x->rec->dsp->core;
    dsp56k_rec_loop_end(c);
    if (c->interrupt_counter) {
        x->native_irq = 1;
        return false;
    }
    return x->rec->clean() && mode_of(c) == mode;
}
}

static void *lookup_code(Rec *r)
{
    dsp_core_t *c = &r->dsp->core;
    if (c->is_idle || c->pc >= DSP_PRAM_SIZE || !r->clean()) return nullptr;
    const int sc = mode_of(c);
    void *e = r->entry[sc][c->pc];
    if (!e && r->end - r->p >= 256 * 1024) e = r->compile(c->pc, sc);
    return e;
}

extern "C" {
static void *h_lookup(Ctx *x)
{
    return lookup_code(x->rec);
}

static void *h_link(Ctx *x, uint8_t *site)
{
    void *e = lookup_code(x->rec);
    if (e && site) {
        dsp_core_t *c = &x->rec->dsp->core;
        void *w = x->rec->warm[mode_of(c)][c->pc];
        if (w) {
            JitWriteGuard guard;
            if (patch_branch(site, w)) {
                guard.commit(site, 4);
            }
        }
    }
    return e;
}

static bool h_do(Ctx *x, uint32_t la, uint32_t lc, uint32_t ret)
{
    dsp_core_t *c = &x->rec->dsp->core;
    dsp56k_rec_stack_push(c, c->registers[DSP_REG_LA], c->registers[DSP_REG_LC]);
    c->registers[DSP_REG_LA] = la;
    dsp56k_rec_stack_push(c, ret, c->registers[DSP_REG_SR]);
    c->registers[DSP_REG_SR] |= 1 << DSP_SR_LF;
    c->registers[DSP_REG_LC] = lc;
    if (c->interrupt_counter) {
        x->native_irq = 1;
        return false;
    }
    return true;
}

static void *h_next(Ctx *x, uint32_t next)
{
    dsp_core_t *c = &x->rec->dsp->core;
    c->pc = next;
    dsp56k_rec_loop_check(c);
    if (c->interrupt_counter) {
        x->native_irq = 1;
    }
    return lookup_code(x->rec);
}
}

bool Rec::clean() const
{
    const dsp_core_t *c = &dsp->core;
    const uint32_t sr = c->registers[DSP_REG_SR];
    if ((sr & SR_GUARD) || c->loop_rep || c->pc_on_rep || c->interrupt_state != DSP_INTERRUPT_NONE ||
        c->interrupt_counter || (dsp->dma.control & DMA_CONTROL_RUNNING) || c->pram_gen != gen) {
        return false;
    }
    if ((sr & SR_LF) && !la_cand[c->registers[DSP_REG_LA] & 0xffff]) {
        return false;
    }
    for (int i = 0; i < 8; i++) {
        if (c->registers[DSP_REG_R0 + i] > 0xffff) return false;
    }
    return true;
}

/* ---------------------------------------------------------------------- */
/* Decoding                                                               */

enum TKind { T_NONE, T_JMP_IMM, T_JCC_IMM, T_BRA_IMM, T_BRA_LONG, T_BCC_IMM, T_BCC_LONG, T_JSR_IMM,
             T_BSR_IMM, T_BSR_LONG, T_RTS, T_JCLR_REG, T_JSET_REG, T_JCLR_PP, T_JSET_PP, T_BRCLR_REG,
             T_BRSET_REG, T_BRCLR_PP, T_BRSET_PP, T_MOVE_X_IMM, T_MOVE_Y_IMM, T_MOVE_X_LONG, T_REP_IMM,
             T_NOP, T_DO, T_DOR, T_ADD_I, T_ADD_L, T_SUB_I, T_SUB_L, T_CMP_I, T_CMP_L, T_AND_I,
             T_AND_L, T_OR_L, T_ANDI, T_ORI, T_DO_IMM, T_DOR_IMM, T_LUA_REL, T_LUA, T_ASL_I, T_ASR_I,
             T_MOVEP_EA, T_MOVEP_QQ, T_MOVEP_REG, T_JSR_EA, T_JMP_EA };

const struct { const char *tmpl; TKind t; } k_templates[] = {
    {"000011000000aaaaaaaaaaaa", T_JMP_IMM},
    {"00001110CCCCaaaaaaaaaaaa", T_JCC_IMM},
    {"00000101000011aaaa0aaaaa", T_BRA_IMM},
    {"000011010001000011000000", T_BRA_LONG},
    {"00000101CCCC01aaaa0aaaaa", T_BCC_IMM},
    {"00001101000100000100CCCC", T_BCC_LONG},
    {"000011010000aaaaaaaaaaaa", T_JSR_IMM},
    {"00000101000010aaaa0aaaaa", T_BSR_IMM},
    {"000011010001000010000000", T_BSR_LONG},
    {"000000000000000000001100", T_RTS},
    {"0000101011DDDDDD000bbbbb", T_JCLR_REG},
    {"0000101011DDDDDD001bbbbb", T_JSET_REG},
    {"0000101010pppppp1S0bbbbb", T_JCLR_PP},
    {"0000101010pppppp1S1bbbbb", T_JSET_PP},
    {"0000110011DDDDDD100bbbbb", T_BRCLR_REG},
    {"0000110011DDDDDD101bbbbb", T_BRSET_REG},
    {"0000110011pppppp0S0bbbbb", T_BRCLR_PP},
    {"0000110011pppppp0S1bbbbb", T_BRSET_PP},
    {"0000001aaaaaaRRR1a0WDDDD", T_MOVE_X_IMM},
    {"0000001aaaaaaRRR1a1WDDDD", T_MOVE_Y_IMM},
    {"0000101001110RRR1WDDDDDD", T_MOVE_X_LONG},
    {"00000110iiiiiiii1010hhhh", T_REP_IMM},
    {"000000000000000000000000", T_NOP},
    {"0000011001MMMRRR0S000000", T_DO},
    {"0000011000aaaaaa0S000000", T_DO},
    {"00000110iiiiiiii1000hhhh", T_DO_IMM},
    {"0000011011DDDDDD00000000", T_DO},
    {"00000110iiiiiiii1001hhhh", T_DOR_IMM},
    {"0000011011DDDDDD00010000", T_DOR},
    {"0000000101iiiiii1000d000", T_ADD_I},
    {"00000001010000001100d000", T_ADD_L},
    {"0000000101iiiiii1000d100", T_SUB_I},
    {"00000001010000001100d100", T_SUB_L},
    {"0000000101iiiiii1000d101", T_CMP_I},
    {"00000001010000001100d101", T_CMP_L},
    {"0000000101iiiiii1000d110", T_AND_I},
    {"00000001010000001100d110", T_AND_L},
    {"00000001010000001100d010", T_OR_L},
    {"00000000iiiiiiii101110EE", T_ANDI},
    {"0000010000aaaRRRaaaadddd", T_LUA_REL},
    {"0000110000011101SiiiiiiD", T_ASL_I},
    {"0000100sW1MMMRRR1Spppppp", T_MOVEP_EA},
    {"0000101111MMMRRR10000000", T_JSR_EA},
    {"0000101011MMMRRR10000000", T_JMP_EA},
    {"00000111W1MMMRRR0Sqqqqqq", T_MOVEP_QQ},
    {"0000100sW1dddddd00pppppp", T_MOVEP_REG},
    {"0000110000011100SiiiiiiD", T_ASR_I},
    {"00000100010MMRRR000ddddd", T_LUA},
    {"00000000iiiiiiii111110EE", T_ORI},
};

std::vector<TKind> g_tkind;
bool g_step_mode;
bool g_exact_budget;

void init_tkinds()
{
    if (!g_tkind.empty()) return;
    const int n = dsp56k_rec_opcode_count();
    g_tkind.assign(n, T_NONE);
    for (int i = 0; i < n; i++) {
        const char *t = dsp56k_rec_opcode_template(i);
        for (const auto &k : k_templates) {
            if (t && !strcmp(t, k.tmpl)) {
                g_tkind[i] = k.t;
            }
        }
    }
}

TKind tkind_of(uint32_t w)
{
    const int i = dsp56k_rec_opcode_index(w);
    return i < 0 ? T_NONE : g_tkind[i];
}

uint32_t pword(const dsp_core_t *c, uint32_t a)
{
    return a < DSP_PRAM_SIZE ? c->pram[a] : 0;
}

int32_t sext(int bits, uint32_t v)
{
    const int s = 32 - bits;
    return (int32_t)(v << s) >> s;
}

uint8_t alu_writes(int op)
{
    if (op >= 0x80) return F_E | F_U | F_N | F_Z | F_V;
    if (op >= 0x40) {
        switch (op & 7) {
        case 0: case 4: case 5: return F_E | F_U | F_N | F_Z | F_V | F_C;
        case 1: return 0;
        case 2: case 3: case 6: return F_N | F_Z | F_V;
        default: return 0xff;
        }
    }
    switch (op) {
    case 0x00: case 0x01: case 0x09: return 0;
    case 0x03: case 0x0b: return F_E | F_U | F_N | F_Z | F_V;
    case 0x05: case 0x0d: case 0x10: case 0x18: case 0x14: case 0x1c:
    case 0x20: case 0x28: case 0x30: case 0x38: case 0x24: case 0x2c: case 0x34: case 0x3c:
        return F_E | F_U | F_N | F_Z | F_V | F_C;
    case 0x11: case 0x19: return F_E | F_U | F_N | F_Z | F_V;
    case 0x13: case 0x1b: return F_E | F_U | F_N | F_Z | F_V;
    case 0x22: case 0x2a: case 0x32: case 0x3a: return F_E | F_U | F_N | F_Z | F_V | F_C;
    case 0x26: case 0x2e: case 0x36: case 0x3e: return F_E | F_U | F_N | F_Z | F_V;
    default: return 0xff;
    }
}

bool is_periph_x(uint32_t a) { return a >= DSP_PERIPH_BASE; }

bool pm_pure(uint32_t w, uint32_t w2)
{
    if ((w & 0xff000000) != 0) return false;
    if ((w & 0xffe000) == 0x202000) return false;
    const int t = (w >> 20) & 0xf;
    int mode = -1;
    bool xspace = false;
    if (t == 0) {
        mode = (w >> 11) & 7; xspace = !((w >> 15) & 1);
    } else if (t == 1) {
        mode = (w >> 11) & 7; xspace = !((w >> 14) & 1);
    } else if (t == 4 && (w & 0xf40000) == 0x400000) {
        if (w & (1 << 14)) { mode = (w >> 11) & 7; xspace = true; }
    } else if (t >= 4 && t <= 7) {
        if (w & (1 << 14)) { mode = (w >> 11) & 7; xspace = !((w >> 19) & 1); }
    }
    const bool writes = t == 0 || !((w >> 15) & 1);
    if (mode == 6 && xspace && is_periph_x(w2 & 0xffffff) && writes) return false;
    return true;
}

int pm_len(uint32_t w)
{
    const int t = (w >> 20) & 0xf;
    int mode = -1;
    if (t == 0 || t == 1) {
        mode = (w >> 11) & 7;
    } else if (t >= 4 && t <= 7) {
        if (w & (1 << 14)) mode = (w >> 11) & 7;
    }
    return mode == 6 ? 2 : 1;
}

Ins decode(const dsp_core_t *c, uint32_t pc, const uint8_t *la_cand)
{
    Ins in;
    in.pc = pc;
    in.w = pword(c, pc);
    in.w2 = pword(c, pc + 1);
    const uint32_t w = in.w;
    if (pc >= DSP_PRAM_SIZE || (w & 0xff000000)) {
        in.kind = K_FALLBACK;
        in.term = true;
        return in;
    }
    if (w >= 0x100000) {
        in.len = pm_len(w);
        if (pc + in.len > DSP_PRAM_SIZE || !pm_pure(w, in.w2)) {
            in.len = 1;
            in.term = true;
            return in;
        }
        const uint8_t aw = alu_writes(w & 0xff);
        in.kind = K_PM;
        if (aw == 0xff) {
            in.fr = F_ALL;
            in.fw = 0;
        } else {
            in.fr = 0;
            in.fw = aw;
        }
        in.touch = 3;
        return in;
    }
    const TKind t = tkind_of(w);
    switch (t) {
    case T_NOP:
        in.kind = K_NOP; in.fr = 0; in.touch = 0;
        return in;
    case T_JMP_IMM:
        in.kind = K_JMP; in.target = w & 0xfff; in.term = true; in.touch = 0;
        return in;
    case T_JCC_IMM:
        in.kind = K_JCC; in.target = w & 0xfff; in.cc = (w >> 12) & 0xf; in.term = true; in.touch = 0;
        return in;
    case T_BRA_IMM: case T_BCC_IMM: case T_BSR_IMM: {
        const uint32_t xxx = (w & 0x1f) + ((w & (0xf << 6)) >> 1);
        in.target = (pc + (uint32_t)sext(9, xxx)) & 0xffffff;
        in.kind = t == T_BSR_IMM ? K_JSR : (t == T_BCC_IMM ? K_JCC : K_JMP);
        if (t == T_BCC_IMM) in.cc = (w >> 12) & 0xf;
        in.push = t == T_BSR_IMM;
        in.term = true; in.touch = 0;
        return in;
    }
    case T_BRA_LONG: case T_BCC_LONG: case T_BSR_LONG:
        if (pc + 1 >= DSP_PRAM_SIZE) break;
        in.len = 2;
        in.target = (pc + in.w2) & 0xffffff;
        in.kind = t == T_BSR_LONG ? K_JSR : (t == T_BCC_LONG ? K_JCC : K_JMP);
        if (t == T_BCC_LONG) in.cc = w & 0xf;
        in.push = t == T_BSR_LONG;
        in.term = true; in.touch = 0;
        return in;
    case T_JSR_IMM:
        in.kind = K_JSR; in.push = true; in.target = w & 0xfff; in.term = true; in.touch = 0;
        return in;
    case T_RTS:
        in.kind = K_RTS; in.term = true; in.touch = 0;
        return in;
    case T_JCLR_REG: case T_JSET_REG: case T_BRCLR_REG: case T_BRSET_REG:
    case T_JCLR_PP: case T_JSET_PP: case T_BRCLR_PP: case T_BRSET_PP: {
        if (pc + 1 >= DSP_PRAM_SIZE) break;
        in.kind = K_BITBR;
        in.len = 2;
        in.bset = t == T_JSET_REG || t == T_BRSET_REG || t == T_JSET_PP || t == T_BRSET_PP;
        in.bpp = t == T_JCLR_PP || t == T_JSET_PP || t == T_BRCLR_PP || t == T_BRSET_PP;
        const bool rel = t == T_BRCLR_REG || t == T_BRSET_REG || t == T_BRCLR_PP || t == T_BRSET_PP;
        in.bbit = w & 0x1f;
        in.target = rel ? ((pc + in.w2) & 0xffffff) : in.w2;
        if (in.bpp) {
            in.bspace = (w >> 6) & 1;
            in.baddr = 0xffffc0 + ((w >> 8) & 0x3f);
            in.touch = 0;
        } else {
            in.breg = (w >> 8) & 0x3f;
            if (in.breg == DSP_REG_A0 || in.breg == DSP_REG_A1 || in.breg == DSP_REG_A2 ||
                in.breg == DSP_REG_B0 || in.breg == DSP_REG_B1 || in.breg == DSP_REG_B2) {
                break;
            }
            in.touch = in.breg == DSP_REG_A ? 1 : (in.breg == DSP_REG_B ? 2 : 0);
        }
        in.fr = 0;
        in.term = true;
        return in;
    }
    case T_MOVE_X_IMM: case T_MOVE_Y_IMM: {
        in.kind = K_MOVE_XY_IMM;
        in.space = t == T_MOVE_Y_IMM ? DSP_SPACE_Y : DSP_SPACE_X;
        const bool W = (w >> 4) & 1;
        in.fr = (!W && in.space == DSP_SPACE_X) ? F_ALL : 0;
        in.touch = 3;
        return in;
    }
    case T_MOVE_X_LONG: {
        if (pc + 1 >= DSP_PRAM_SIZE) break;
        const int numreg = w & 0x3f;
        const bool W = (w >> 6) & 1;
        if (numreg >= 0x28) break;
        in.kind = K_MOVE_X_LONG;
        in.len = 2;
        in.fr = !W ? F_ALL : 0;
        in.touch = 3;
        return in;
    }
    case T_ADD_I: case T_ADD_L: case T_SUB_I: case T_SUB_L: case T_CMP_I: case T_CMP_L:
    case T_AND_I: case T_AND_L: case T_OR_L: {
        const bool lng = t == T_ADD_L || t == T_SUB_L || t == T_CMP_L || t == T_AND_L || t == T_OR_L;
        if (lng && pc + 1 >= DSP_PRAM_SIZE) break;
        in.kind = K_ALUIMM;
        in.len = lng ? 2 : 1;
        in.ix = lng ? (in.w2 & 0xffffff) : ((w >> 8) & 0x3f);
        in.id = (w >> 3) & 1;
        in.iop = (t == T_ADD_I || t == T_ADD_L) ? 0 : (t == T_SUB_I || t == T_SUB_L) ? 1 :
                 (t == T_CMP_I || t == T_CMP_L) ? 2 : (t == T_AND_I || t == T_AND_L) ? 3 : 4;
        in.isext = in.iop <= 2;
        in.fr = 0;
        in.fw = in.iop <= 2 ? (F_E | F_U | F_N | F_Z | F_V | F_C) : (F_N | F_Z | F_V);
        in.touch = 1 << in.id;
        return in;
    }
    case T_ANDI: case T_ORI: {
        const int ee = w & 3;
        if (ee == 3 || (t == T_ORI && ee == 0 && (((w >> 8) & 0xff) & 0xa0))) break;
        in.kind = K_LOGIC_SR;
        in.iop = t == T_ORI;
        in.id = ee;
        in.ix = (w >> 8) & 0xff;
        in.fr = F_ALL;
        in.fw = 0;
        in.touch = 0;
        if (ee == 0) in.term = true;
        return in;
    }
    case T_JSR_EA: case T_JMP_EA:
        if (((w >> 8) & 0x3f) != 0x30 || pc + 1 >= DSP_PRAM_SIZE) break;
        in.kind = t == T_JSR_EA ? K_JSR : K_JMP;
        in.push = t == T_JSR_EA;
        in.len = 2;
        in.target = in.w2 & 0xffffff;
        in.term = true;
        in.touch = 0;
        return in;
    case T_MOVEP_EA: case T_MOVEP_QQ: case T_MOVEP_REG: {
        in.kind = K_MOVEP;
        in.fr = F_ALL;
        in.touch = 3;
        if (t == T_MOVEP_QQ) {
            in.bspace = DSP_SPACE_X;
            in.baddr = 0xffff80 + (w & 0x3f);
        } else {
            in.bspace = (w >> 16) & 1;
            in.baddr = 0xffffc0 + (w & 0x3f);
        }
        if (t == T_MOVEP_REG) {
            in.preg = (w >> 8) & 0x3f;
            if (in.preg >= 0x28) break;
            return in;
        }
        in.space = (w >> 6) & 1;
        const int mode = (w >> 11) & 7, n = (w >> 8) & 7;
        if (mode == 6) {
            if (pc + 1 >= DSP_PRAM_SIZE) break;
            in.len = 2;
            if (n == 0 && in.space == DSP_SPACE_X && is_periph_x(in.w2 & 0xffffff)) break;
        }
        return in;
    }
    case T_LUA_REL:
        in.kind = K_LUA_REL; in.fr = F_ALL; in.touch = 0;
        return in;
    case T_ASL_I: case T_ASR_I: {
        const uint32_t n = (w >> 1) & 0x3f;
        if (n == 0 || n > 55) break;
        in.kind = K_SHIFT_IMM;
        in.iop = t == T_ASL_I;
        in.ix = n;
        in.id = w & 1;
        in.isext = (w >> 7) & 1;
        in.fr = 0;
        in.fw = F_E | F_U | F_N | F_Z | F_V | F_C;
        return in;
    }
    case T_LUA:
        if ((w & 0x1f) < DSP_REG_R0) break;
        in.kind = K_LUA; in.fr = 0; in.touch = 0;
        return in;
    case T_DO_IMM: case T_DOR_IMM: {
        if (pc + 2 > DSP_PRAM_SIZE) break;
        in.kind = K_DO_IMM;
        in.len = 2;
        in.count = ((w >> 8) & 0xff) + ((w & 0xf) << 8);
        in.target = t == T_DO_IMM ? (in.w2 & 0xffff) : ((pc + in.w2) & 0xffff);
        if (in.count == 0) {
            in.kind = K_FB2;
            in.fr = F_ALL;
            return in;
        }
        in.fr = F_ALL;
        in.fw = 0;
        in.touch = 0;
        return in;
    }
    case T_DO: case T_DOR:
        if (pc + 2 > DSP_PRAM_SIZE) break;
        in.kind = K_FB2;
        in.len = 2;
        in.fr = F_ALL;
        in.fw = 0;
        return in;
    case T_REP_IMM: {
        if (pc + 1 >= DSP_PRAM_SIZE || la_cand[pc] || g_step_mode) break;
        const uint32_t iw = pword(c, pc + 1);
        if (iw < 0x100000 || (iw & 0xff000000)) break;
        const int ilen = pm_len(iw);
        if (pc + 1 + ilen > DSP_PRAM_SIZE) break;
        const uint32_t iw2 = pword(c, pc + 2);
        if (!pm_pure(iw, iw2)) break;
        const uint8_t aw = alu_writes(iw & 0xff);
        in.kind = K_REP;
        in.iw = iw; in.iw2 = iw2; in.ilen = ilen;
        in.len = 1 + ilen;
        uint32_t n = ((w >> 8) & 0xff) + ((w & 0xf) << 8);
        in.count = n ? n : 0x10000;
        in.fr = aw == 0xff ? F_ALL : 0;
        in.fw = aw == 0xff ? 0 : aw;
        in.touch = 3;
        return in;
    }
    default:
        break;
    }
    in.kind = K_FALLBACK;
    in.len = 1;
    in.term = true;
    in.fr = F_ALL;
    in.fw = 0;
    in.touch = 3;
    return in;
}

bool lazy_alu(int op)
{
    if (alu_writes(op) == 0xff || alu_writes(op) == 0) return false;
    if (op >= 0x80) return true;
    if (op >= 0x40) return (op & 7) == 0 || (op & 7) == 4 || (op & 7) == 5;
    return op != 0x13 && op != 0x1b;
}

bool lazy_capable(const Ins &in)
{
    switch (in.kind) {
    case K_PM: return lazy_alu(in.w & 0xff);
    case K_REP: return lazy_alu(in.iw & 0xff);
    case K_ALUIMM: return in.iop <= 2;
    case K_SHIFT_IMM: return true;
    default: return false;
    }
}

/* ---------------------------------------------------------------------- */
/* ARM64 Code Generation                                                  */

struct Label {
    uint8_t *pos = nullptr;
    std::vector<uint8_t *> fix;
};

enum { C_NONE, C_CLEAN, C_DIRTY };

struct Gen {
    Rec &r;
    Asm a;
    const dsp_core_t *core;
    uint32_t pc0 = 0;
    int scale = 0;
    int mode = 0;
    bool sm = false;
    int acc[2] = {C_NONE, C_NONE};
    int loop_state[2] = {C_NONE, C_NONE};
    std::vector<std::function<void()>> deferred;
    Label loop_head;
    int n_ins = 0;
    int lazy_k = -1;
    bool lazy_pending = false;
    uint8_t lazy_mask = 0;
    int k = 0;
    bool failed = false;
    std::vector<Label *> labels;

    Gen(Rec &rr, uint8_t *at, uint8_t *lim) : r(rr), a(at, lim), core(&rr.dsp->core) {}
    ~Gen() { for (Label *l : labels) delete l; }

    Label &newlabel()
    {
        labels.push_back(new Label());
        return *labels.back();
    }

    void bind(Label &l)
    {
        l.pos = a.p;
        for (uint8_t *f : l.fix) {
            if (!patch_branch(f, l.pos)) failed = true;
        }
        l.fix.clear();
    }
    void b(Label &l)
    {
        uint8_t *at = a.b(l.pos);
        if (!l.pos) l.fix.push_back(at);
    }
    void b_cond(Cond cc, Label &l)
    {
        uint8_t *at = a.b_cond(cc, l.pos);
        if (!l.pos) l.fix.push_back(at);
    }
    void cbz(bool sf, Reg rt, Label &l)
    {
        uint8_t *at = a.cbz(sf, rt, l.pos);
        if (!l.pos) l.fix.push_back(at);
    }
    void cbnz(bool sf, Reg rt, Label &l)
    {
        uint8_t *at = a.cbnz(sf, rt, l.pos);
        if (!l.pos) l.fix.push_back(at);
    }
    void tbz(Reg rt, uint32_t bit, Label &l)
    {
        uint8_t *at = a.tbz(rt, bit, l.pos);
        if (!l.pos) l.fix.push_back(at);
    }
    void tbnz(Reg rt, uint32_t bit, Label &l)
    {
        uint8_t *at = a.tbnz(rt, bit, l.pos);
        if (!l.pos) l.fix.push_back(at);
    }

    void callfn(const void *fn)
    {
        a.mov_imm64(X16, (uint64_t)(uintptr_t)fn);
        a.blr(X16);
    }

    /* Register file loads/stores on dsp_core_t (x19) */
    void ld_reg(Reg rt, int idx) { a.ldr32(rt, rCORE, ROFF(idx)); }
    void st_reg(int idx, Reg rt) { a.str32(rt, rCORE, ROFF(idx)); }
    void st_reg_imm(int idx, uint32_t v)
    {
        if (v == 0) {
            a.str32(ZR, rCORE, ROFF(idx));
        } else {
            a.mov_imm32(X16, v);
            a.str32(X16, rCORE, ROFF(idx));
        }
    }
    void st_pc_imm(uint32_t pc)
    {
        if (pc == 0) {
            a.str32(ZR, rCORE, OFF_PC);
        } else {
            a.mov_imm32(X16, pc);
            a.str32(X16, rCORE, OFF_PC);
        }
    }

    /* Only rT3 (x15) is caller-saved; rT0..rT2 (x26..x28) are callee-saved */
    void spill() { a.str32(rT3, SP, SLOT_T3); }
    void unspill() { a.ldr32(rT3, SP, SLOT_T3); }
    void unspill_but(Reg keep)
    {
        if (keep != rT3) a.ldr32(rT3, SP, SLOT_T3);
    }

    /* --- Accumulators: 56 bits at top of x22 (A) and x23 (B) --- */
    Reg accr(int i) { return i ? rB : rA; }
    void acc_load(int i)
    {
        const Reg T = accr(i);
        ld_reg(X0, DSP_REG_A2 + i);
        a.lsl_imm(true, T, X0, 56);
        ld_reg(X0, DSP_REG_A1 + i);
        a.bfi(true, T, X0, 32, 24);
        ld_reg(X0, DSP_REG_A0 + i);
        a.bfi(true, T, X0, 8, 24);
    }
    void acc_store(int i)
    {
        const Reg T = accr(i);
        a.ubfx(true, X0, T, 8, 24);
        st_reg(DSP_REG_A0 + i, X0);
        a.ubfx(true, X0, T, 32, 24);
        st_reg(DSP_REG_A1 + i, X0);
        a.ubfx(true, X0, T, 56, 8);
        st_reg(DSP_REG_A2 + i, X0);
    }
    Reg use(int i)
    {
        if (acc[i] == C_NONE) {
            acc_load(i);
            acc[i] = C_CLEAN;
        }
        return accr(i);
    }
    void def(int i) { acc[i] = C_DIRTY; }
    void flush_state(const int st[2])
    {
        for (int i = 0; i < 2; i++) {
            if (st[i] == C_DIRTY) acc_store(i);
        }
    }
    void flush()
    {
        flush_state(acc);
        for (int i = 0; i < 2; i++) {
            if (acc[i] == C_DIRTY) acc[i] = C_CLEAN;
        }
    }
    void drop()
    {
        flush();
        acc[0] = acc[1] = C_NONE;
    }

    /* --- Exits --- */
    void exit_stub(Label &l, int k_done, std::function<void()> setpc, bool dyn = false)
    {
        int st[2] = {acc[0], acc[1]};
        Label *lp = &l;
        deferred.push_back([this, st, k_done, setpc, lp, dyn]() {
            bind(*lp);
            int s2[2] = {st[0], st[1]};
            flush_state(s2);
            if (n_ins - k_done) a.add_any(true, rBUD, rBUD, n_ins - k_done);
            setpc();
            if (dyn) exit_dyn();
            else a.b(r.exit_code);
        });
    }
    void exit_dyn()
    {
        a.mov(true, X0, rCTX);
        callfn((const void *)h_lookup);
        a.cbz(true, X0, r.exit_code);
        a.br(X0);
    }

    /* --- Sticky L bit --- */
    void set_L_on(Cond cc)
    {
        Label &stub = newlabel();
        Label &back = newlabel();
        b_cond(cc, stub);
        bind(back);
        Label *s = &stub, *b_lbl = &back;
        deferred.push_back([this, s, b_lbl]() {
            bind(*s);
            ld_reg(X8, DSP_REG_SR);
            a.orr_imm(false, X8, X8, F_L);
            st_reg(DSP_REG_SR, X8);
            b(*b_lbl);
        });
    }

    /* --- Addressing --- */
    /* Rn += modifier (emu_update_rn): linear inline, modulo/bit-rev via helper.
     * kind: 0 -Nn, 1 +Nn, 2 -1, 3 +1 */
    void update_rn(int n, int kind, Reg cur = REG_NONE)
    {
        Label &slow = newlabel();
        Label &done = newlabel();
        a.ldrh(X0, rCORE, ROFF(DSP_REG_M0 + n));
        a.mov_imm32(X1, 0xffffu);
        a.cmp_reg(false, X0, X1);
        b_cond(NE, slow);

        if (cur != REG_NONE) {
            if (kind == 2) a.sub_imm(false, X0, cur, 1);
            else if (kind == 3) a.add_imm(false, X0, cur, 1);
            else a.mov(false, X0, cur);
        } else {
            ld_reg(X0, DSP_REG_R0 + n);
            if (kind == 2) a.sub_imm(false, X0, X0, 1);
            if (kind == 3) a.add_imm(false, X0, X0, 1);
        }
        if (kind == 0) { ld_reg(X1, DSP_REG_N0 + n); a.sub_reg(false, X0, X0, X1); }
        if (kind == 1) { ld_reg(X1, DSP_REG_N0 + n); a.add_reg(false, X0, X0, X1); }
        a.uxth(X0, X0);
        st_reg(DSP_REG_R0 + n, X0);
        bind(done);

        Label *s = &slow, *d = &done;
        deferred.push_back([this, s, d, n, kind]() {
            bind(*s);
            spill();
            a.mov(true, X0, rCORE);
            a.mov_imm32(X1, (uint32_t)n);
            if (kind <= 1) {
                ld_reg(X2, DSP_REG_N0 + n);
                if (kind == 0) a.neg(false, X2, X2);
            } else {
                a.mov_imm32(X2, (uint32_t)(kind == 2 ? -1 : 1));
            }
            callfn((const void *)dsp56k_rec_update_rn);
            unspill();
            b(*d);
        });
    }

    bool ea(int mode, int n, Reg dst, uint32_t w2, bool *is_static, uint32_t *sa)
    {
        *is_static = false;
        switch (mode) {
        case 0: case 1: case 2: case 3:
            ld_reg(dst, DSP_REG_R0 + n);
            update_rn(n, mode, dst);
            return false;
        case 4:
            ld_reg(dst, DSP_REG_R0 + n);
            return false;
        case 5: {
            Label &slow = newlabel();
            Label &done = newlabel();
            a.ldrh(X0, rCORE, ROFF(DSP_REG_M0 + n));
            a.mov_imm32(X1, 0xffffu);
            a.cmp_reg(false, X0, X1);
            b_cond(NE, slow);
            ld_reg(dst, DSP_REG_R0 + n);
            ld_reg(X1, DSP_REG_N0 + n);
            a.add_reg(false, dst, dst, X1);
            a.uxth(dst, dst);
            bind(done);

            Label *s = &slow, *d = &done;
            deferred.push_back([this, s, d, n, dst]() {
                bind(*s);
                spill();
                a.mov(true, X0, rCORE);
                a.mov_imm32(X1, (uint32_t)n);
                callfn((const void *)h_ea_rnn);
                unspill_but(dst);
                a.mov(false, dst, X0);
                b(*d);
            });
            return false;
        }
        case 6:
            *is_static = true;
            *sa = w2 & 0xffffffu;
            a.mov_imm32(dst, *sa);
            return n != 0;
        default: /* 7: -(Rn) */
            update_rn(n, 2);
            ld_reg(dst, DSP_REG_R0 + n);
            return false;
        }
    }

    /* --- Memory --- */
    void rd(int space, Reg addr, Reg dst)
    {
        Label &slow = newlabel();
        Label &done = newlabel();
        if (space == DSP_SPACE_X) {
            a.cmp_imm(false, addr, 0xc00);
            b_cond(HS, slow);
            a.ldr64(X1, rCTX, OFF_CTX_XRAM);
            a.ldr32_uxtw2(dst, X1, addr);
        } else {
            a.cmp_imm(false, addr, DSP_YRAM_SIZE);
            b_cond(HS, slow);
            a.ldr64(X1, rCTX, OFF_CTX_YRAM);
            a.ldr32_uxtw2(dst, X1, addr);
        }
        bind(done);

        Label *s = &slow, *d = &done;
        deferred.push_back([this, s, d, space, addr, dst]() {
            bind(*s);
            if (space == DSP_SPACE_X) {
                Label &call = newlabel();
                Label &hi = newlabel();
                a.add_any(false, X0, addr, -DSP_MIXBUFFER_BASE);
                a.cmp_imm(false, X0, DSP_MIXBUFFER_SIZE);
                b_cond(HS, hi);
                a.ldr64(X1, rCTX, OFF_CTX_MIX);
                a.ldr32_uxtw2(dst, X1, X0);
                b(*d);
                bind(hi);
                a.sub_imm(false, X0, addr, 0xc00);
                a.cmp_imm(false, X0, DSP_MIXBUFFER_SIZE);
                b_cond(HS, call);
                a.ldr64(X1, rCTX, OFF_CTX_MIX);
                a.ldr32_uxtw2(dst, X1, X0);
                b(*d);
                bind(call);
            }
            spill();
            a.mov(true, X0, rCORE);
            a.mov(false, X1, addr);
            callfn((const void *)(space == DSP_SPACE_X ? h_read_x : h_read_y));
            unspill_but(dst);
            a.mov(false, dst, X0);
            b(*d);
        });
    }

    void wr(int space, Reg addr, Reg val, Label *exit_after)
    {
        Label &slow = newlabel();
        Label &done = newlabel();
        if (space == DSP_SPACE_X) {
            a.cmp_imm(false, addr, 0xc00);
            b_cond(HS, slow);
            a.ldr64(X1, rCTX, OFF_CTX_XRAM);
            a.str32_uxtw2(val, X1, addr);
        } else {
            a.cmp_imm(false, addr, DSP_YRAM_SIZE);
            b_cond(HS, slow);
            a.ldr64(X1, rCTX, OFF_CTX_YRAM);
            a.str32_uxtw2(val, X1, addr);
        }
        bind(done);

        Label *s = &slow, *d = &done;
        deferred.push_back([this, s, d, space, addr, val, exit_after]() {
            bind(*s);
            if (space == DSP_SPACE_X) {
                Label &call = newlabel();
                Label &hi = newlabel();
                a.add_any(false, X0, addr, -DSP_MIXBUFFER_BASE);
                a.cmp_imm(false, X0, DSP_MIXBUFFER_SIZE);
                b_cond(HS, hi);
                a.ldr64(X1, rCTX, OFF_CTX_MIX);
                a.str32_uxtw2(val, X1, X0);
                b(*d);
                bind(hi);
                a.sub_imm(false, X0, addr, 0xc00);
                a.cmp_imm(false, X0, DSP_MIXBUFFER_SIZE);
                b_cond(HS, call);
                a.ldr64(X1, rCTX, OFF_CTX_MIX);
                a.str32_uxtw2(val, X1, X0);
                b(*d);
                bind(call);
                spill();
                a.mov(true, X0, rCTX);
                a.mov(false, X1, addr);
                a.mov(false, X2, val);
                callfn((const void *)h_write_x);
                unspill();
                if (exit_after) {
                    a.and_imm(false, X0, X0, 0xff);
                    cbnz(false, X0, *exit_after);
                }
                b(*d);
            } else {
                spill();
                a.mov(true, X0, rCORE);
                a.mov(false, X1, addr);
                a.mov(false, X2, val);
                callfn((const void *)h_write_y);
                unspill();
                b(*d);
            }
        });
    }

    void rd_static(int space, uint32_t addr, Reg dst)
    {
        if (space == DSP_SPACE_X && addr < 0xc00) {
            a.ldr64(X1, rCTX, OFF_CTX_XRAM);
            a.ldr32(dst, X1, 4u * addr);
        } else if (space == DSP_SPACE_X && addr >= DSP_MIXBUFFER_BASE && addr < DSP_MIXBUFFER_BASE + DSP_MIXBUFFER_SIZE) {
            a.ldr64(X1, rCTX, OFF_CTX_MIX);
            a.ldr32(dst, X1, 4u * (addr - DSP_MIXBUFFER_BASE));
        } else if (space == DSP_SPACE_X && addr >= 0xc00 && addr < 0xc00 + DSP_MIXBUFFER_SIZE) {
            a.ldr64(X1, rCTX, OFF_CTX_MIX);
            a.ldr32(dst, X1, 4u * (addr - 0xc00));
        } else if (space == DSP_SPACE_Y && addr < DSP_YRAM_SIZE) {
            a.ldr64(X1, rCTX, OFF_CTX_YRAM);
            a.ldr32(dst, X1, 4u * addr);
        } else {
            spill();
            a.mov(true, X0, rCORE);
            a.mov_imm32(X1, addr);
            callfn((const void *)(space == DSP_SPACE_X ? h_read_x : h_read_y));
            unspill_but(dst);
            a.mov(false, dst, X0);
        }
    }

    void wr_static(int space, uint32_t addr, Reg val)
    {
        if (space == DSP_SPACE_X && addr < 0xc00) {
            a.ldr64(X1, rCTX, OFF_CTX_XRAM);
            a.str32(val, X1, 4u * addr);
        } else if (space == DSP_SPACE_X && addr >= DSP_MIXBUFFER_BASE && addr < DSP_MIXBUFFER_BASE + DSP_MIXBUFFER_SIZE) {
            a.ldr64(X1, rCTX, OFF_CTX_MIX);
            a.str32(val, X1, 4u * (addr - DSP_MIXBUFFER_BASE));
        } else if (space == DSP_SPACE_X && addr >= 0xc00 && addr < 0xc00 + DSP_MIXBUFFER_SIZE) {
            a.ldr64(X1, rCTX, OFF_CTX_MIX);
            a.str32(val, X1, 4u * (addr - 0xc00));
        } else if (space == DSP_SPACE_Y && addr < DSP_YRAM_SIZE) {
            a.ldr64(X1, rCTX, OFF_CTX_YRAM);
            a.str32(val, X1, 4u * addr);
        } else {
            spill();
            a.mov_imm32(X1, addr);
            a.mov(false, X2, val);
            if (space == DSP_SPACE_X) {
                a.mov(true, X0, rCTX);
                callfn((const void *)h_write_x);
            } else {
                a.mov(true, X0, rCORE);
                callfn((const void *)h_write_y);
            }
            unspill();
        }
    }

    /* --- Registers & Accumulator limiting --- */
    void s_bit(Reg T)
    {
        if (scale == 3) return;
        const uint32_t b_bit = scale == 1 ? 55u : (scale == 2 ? 53u : 54u);
        Label &skip = newlabel();
        a.eor_reg(true, X0, T, T, SH_LSL, 1);
        tbz(X0, b_bit, skip);
        ld_reg(X1, DSP_REG_SR);
        a.orr_imm(false, X1, X1, 0x80);
        st_reg(DSP_REG_SR, X1);
        bind(skip);
    }

    void accu24(int i, Reg dst, Reg ly = REG_NONE)
    {
        const Reg T = use(i);
        Label &sat = newlabel();
        Label &done = newlabel();
        s_bit(T);
        const uint32_t sh = scale == 1 ? 33u : (scale == 2 ? 31u : 32u);
        if (scale == 2) {
            a.mov(true, X0, T);
            a.ubfx(true, X1, T, 54, 1);
            a.bfi(true, X0, X1, 55, 1);
            a.asr_imm(true, X0, X0, 54);
        } else {
            a.asr_imm(true, X0, T, scale == 1 ? 56u : 55u);
        }
        a.add_imm(true, X0, X0, 1);
        a.cmp_imm(true, X0, 1);
        b_cond(HI, sat);

        a.ubfx(true, dst, T, sh, 24);
        if (ly != REG_NONE) {
            a.ubfx(true, ly, T, scale == 1 ? 9u : (scale == 2 ? 7u : 8u), 24);
        }
        bind(done);

        Label *s = &sat, *d = &done;
        deferred.push_back([this, s, d, T, dst, ly]() {
            bind(*s);
            Label &neg = newlabel();
            ld_reg(X0, DSP_REG_SR);
            a.orr_imm(false, X0, X0, F_L);
            st_reg(DSP_REG_SR, X0);
            tbnz(T, 63, neg);
            a.mov_imm32(dst, 0x7fffffu);
            if (ly != REG_NONE) a.mov_imm32(ly, 0xffffffu);
            b(*d);
            bind(neg);
            a.mov_imm32(dst, 0x800000u);
            if (ly != REG_NONE) a.movz(false, ly, 0);
            b(*d);
        });
    }

    void acc_from24(int i, Reg v)
    {
        const Reg T = accr(i);
        a.sbfiz(true, T, v, 32, 24);
        def(i);
    }

    bool is_accpart(int reg)
    {
        return reg == DSP_REG_A0 || reg == DSP_REG_A1 || reg == DSP_REG_A2 || reg == DSP_REG_B0 ||
               reg == DSP_REG_B1 || reg == DSP_REG_B2;
    }
    int accpart_of(int reg) { return (reg == DSP_REG_B0 || reg == DSP_REG_B1 || reg == DSP_REG_B2) ? 1 : 0; }

    void src_reg(int reg, Reg dst)
    {
        if (reg == DSP_REG_A || reg == DSP_REG_B) {
            accu24(reg & 1, dst);
            return;
        }
        if (is_accpart(reg)) {
            const int i = accpart_of(reg);
            if (acc[i] == C_DIRTY) {
                acc_store(i);
                acc[i] = C_CLEAN;
            }
        }
        ld_reg(dst, reg);
    }

    void dst_reg(int reg, Reg v, bool masked)
    {
        if (reg == DSP_REG_A || reg == DSP_REG_B) {
            acc_from24(reg & 1, v);
            return;
        }
        if (is_accpart(reg)) {
            const int i = accpart_of(reg);
            flush();
            acc[i] = C_NONE;
        }
        if (masked) {
            const int m = dsp56k_rec_register_mask(reg);
            if (m == 0) {
                st_reg(reg, ZR);
                return;
            }
            if (m < 32) {
                a.and_imm(false, v, v, (1u << m) - 1u);
                st_reg(reg, v);
                return;
            }
        }
        st_reg(reg, v);
    }

    /* --- ALU --- */
    /* d64 = sext24(registers[reg]) << 8 */
    void s24(Reg d64, int reg)
    {
        ld_reg(d64, reg);
        a.sbfiz(true, d64, d64, 8, 24);
    }

    /* CCR bits in `want` from 56-bit value in T (bits 63..8), ORed into rCCR (w6) */
    void eunz(Reg T, uint8_t want)
    {
        if (scale == 3) return;
        if ((want & (F_E | F_U | F_N)) == (F_E | F_U | F_N) || (want & (F_E | F_U))) {
            if (want & F_Z) {
                a.cmp_imm(true, T, 0);
                a.cset(false, X1, EQ);
                a.orr_reg(false, rCCR, rCCR, X1, SH_LSL, 2);
            }
            a.lsr_imm(true, X0, T, 53);
            a.add_any(true, X1, rCTX, (int32_t)(OFF_CTX_EUN + 2048u * (unsigned)scale));
            a.ldrb_reg(X0, X1, X0);
            if ((want & (F_E | F_U | F_N)) != (F_E | F_U | F_N)) {
                a.and_imm(false, X0, X0, want & (F_E | F_U | F_N));
            }
            a.orr_reg(false, rCCR, rCCR, X0);
            return;
        }
        const uint32_t e_lo = scale == 1 ? 56u : (scale == 2 ? 54u : 55u);
        if (want & (F_Z | F_N)) {
            a.cmp_imm(true, T, 0);
            if (want & F_Z) {
                a.cset(false, X0, EQ);
                a.orr_reg(false, rCCR, rCCR, X0, SH_LSL, 2);
            }
            if (want & F_N) {
                a.cset(false, X0, MI);
                a.orr_reg(false, rCCR, rCCR, X0, SH_LSL, 3);
            }
        }
        if (want & F_E) {
            a.asr_imm(true, X0, T, e_lo);
            a.add_imm(true, X0, X0, 1);
            a.cmp_imm(true, X0, 1);
            a.cset(false, X0, HI);
            a.orr_reg(false, rCCR, rCCR, X0, SH_LSL, 5);
        }
        if (want & F_U) {
            a.lsl_imm(true, X0, T, 63u - e_lo);
            a.eor_reg(true, X0, X0, X0, SH_LSL, 1);
            a.cmp_imm(true, X0, 0);
            a.cset(false, X0, PL);
            a.orr_reg(false, rCCR, rCCR, X0, SH_LSL, 4);
        }
    }

    void sr_merge(uint8_t mask)
    {
        if (!mask) return;
        ld_reg(X1, DSP_REG_SR);
        a.and_imm(false, X1, X1, ~(uint32_t)mask);
        a.orr_reg(false, X1, X1, rCCR);
        st_reg(DSP_REG_SR, X1);
    }

    void flags_out(Reg res, uint8_t w)
    {
        if (k == lazy_k) {
            a.mov(true, rLAZV, res);
            a.orr_imm(false, rLAZF, rCCR, 0x80000000u);
            lazy_pending = true;
            lazy_mask = w;
            return;
        }
        eunz(res, w);
        sr_merge(w);
    }

    void materialize()
    {
        a.and_imm(false, rCCR, rLAZF, 0x7fffffffu);
        eunz(rLAZV, lazy_mask & (F_E | F_U | F_N | F_Z));
        sr_merge(lazy_mask);
        a.movz(false, rLAZF, 0);
    }

    /* dsp_rnd56: if of != REG_NONE, sets w(of) = 1 iff rounding add overflowed */
    void rnd(Reg T, Reg of = REG_NONE)
    {
        if (scale & 1) {
            Label &skip = newlabel();
            a.movz(true, X0, 1, 32);
            a.adds_reg(true, T, T, X0);
            if (of != REG_NONE) a.cset(false, of, VS);
            cbnz(false, T, skip);
            tbnz(T, 32, skip);
            a.and_imm(true, T, T, ~(1ULL << 33));
            bind(skip);
            a.bfc(true, T, 0, 33);
            return;
        }
        if (scale == 2) {
            Label &keep2 = newlabel();
            Label &done = newlabel();
            a.movz(false, X0, 0x4000, 16);
            a.adds_reg(true, T, T, X0);
            if (of != REG_NONE) a.cset(false, of, VS);
            a.tst_imm(false, T, 0x7fffff00u);
            b_cond(NE, keep2);
            a.bfc(true, T, 0, 32);
            b(done);
            bind(keep2);
            a.bfc(true, T, 0, 31);
            bind(done);
            return;
        }
        Label &keep = newlabel();
        a.movz(false, X0, 0x8000, 16);
        a.adds_reg(true, T, T, X0);
        if (of != REG_NONE) a.cset(false, of, VS);
        cbnz(false, T, keep);
        a.and_imm(true, T, T, ~(1ULL << 32));
        bind(keep);
        a.bfc(true, T, 0, 32);
    }

    /* SM saturation (emu_sm_sat3): saturate T to 48 bits if bits 55, 48, 47 differ */
    void sm_sat(Reg T, bool rounded, uint8_t w)
    {
        if (!sm) return;
        Label &slow = newlabel();
        Label &back = newlabel();
        a.asr_imm(true, X0, T, 55);
        a.add_imm(true, X0, X0, 1);
        a.cmp_imm(true, X0, 1);
        b_cond(HI, slow);
        bind(back);

        Label *s = &slow, *b_lbl = &back;
        deferred.push_back([this, s, b_lbl, T, rounded, w]() {
            bind(*s);
            Label &neg = newlabel();
            Label &set = newlabel();
            a.ubfx(true, X0, T, 55, 2); /* bits 56, 55 -> host 56,55 = DSP 48,47 */
            a.ubfx(true, X1, T, 63, 1); /* bit 63 = DSP 55 */
            a.orr_reg(false, X0, X0, X1, SH_LSL, 2);
            cbz(false, X0, *b_lbl);
            a.cmp_imm(false, X0, 7);
            b_cond(EQ, *b_lbl);
            tbnz(T, 63, neg);
            a.mov_imm64(T, rounded ? 0x007fffff00000000ULL : 0x007fffffffffff00ULL);
            b(set);
            bind(neg);
            a.mov_imm64(T, 0xff80000000000000ULL);
            bind(set);
            if (w & F_V) a.orr_imm(false, rCCR, rCCR, F_V);
            ld_reg(X0, DSP_REG_SR);
            a.orr_imm(false, X0, X0, F_L);
            st_reg(DSP_REG_SR, X0);
            b(*b_lbl);
        });
    }

    /* X1 = 56-bit source for add/sub/cmp */
    void alu_src(int op, int d)
    {
        if (op < 0x20) {
            a.mov(true, X1, use(d ^ 1));
        } else if (op < 0x40) {
            const int hi = (op >= 0x30) ? DSP_REG_Y1 : DSP_REG_X1;
            const int lo = (op >= 0x30) ? DSP_REG_Y0 : DSP_REG_X0;
            ld_reg(X1, hi);
            a.sbfiz(true, X1, X1, 32, 24);
            ld_reg(X2, lo);
            a.bfi(true, X1, X2, 8, 24);
        } else {
            static const int src[4] = {DSP_REG_X0, DSP_REG_Y0, DSP_REG_X1, DSP_REG_Y1};
            ld_reg(X1, src[(op >> 4) & 3]);
            a.sbfiz(true, X1, X1, 32, 24);
        }
    }

    /* 0 add, 1 sub, 2 cmp */
    void alu_addsub(int op, int d, int what, uint8_t live)
    {
        const uint8_t w = (F_E | F_U | F_N | F_Z | F_V | F_C) & live;
        alu_src(op, d);
        const Reg T = use(d);
        Reg res = T;
        if (what == 2) {
            a.mov(true, rCMP, T);
            res = rCMP;
        }
        if (what == 0) a.adds_reg(true, res, res, X1);
        else a.subs_reg(true, res, res, X1);

        if (w) {
            if (w & F_C) a.cset(false, rCCR, what == 0 ? CS : CC);
            else a.movz(false, rCCR, 0);
            if (w & F_V) {
                a.cset(false, X0, VS);
                a.orr_reg(false, rCCR, rCCR, X0, SH_LSL, 1);
            }
        }
        set_L_on(VS);
        sm_sat(res, false, w);
        flags_out(res, w);
        if (what != 2) def(d);
    }

    void alu_native(int op, uint8_t live)
    {
        const int d = (op >> 3) & 1;
        if (op >= 0x80) {
            static const int pairs[8][2] = {{DSP_REG_X0, DSP_REG_X0}, {DSP_REG_Y0, DSP_REG_Y0},
                                            {DSP_REG_X1, DSP_REG_X0}, {DSP_REG_Y1, DSP_REG_Y0},
                                            {DSP_REG_X0, DSP_REG_Y1}, {DSP_REG_Y0, DSP_REG_X0},
                                            {DSP_REG_X1, DSP_REG_Y0}, {DSP_REG_Y1, DSP_REG_X1}};
            const int pr = (op >> 4) & 7, kk = op & 7;
            const bool minus = kk & 4, round = kk & 1, mac = kk & 2;
            const uint8_t w = (F_E | F_U | F_N | F_Z | F_V) & live;
            if (mac) use(d);
            s24(X0, pairs[pr][0]);
            if (pairs[pr][1] == pairs[pr][0]) {
                a.mov(true, X1, X0);
            } else {
                s24(X1, pairs[pr][1]);
            }
            a.mul(true, X0, X0, X1);
            a.asr_imm(true, X0, X0, 7);
            if (minus) a.neg(true, X0, X0);
            if (w) a.movz(false, rCCR, 0);
            const Reg T = accr(d);
            if (mac && round) {
                a.adds_reg(true, T, T, X0);
                a.cset(false, X2, VS);
                rnd(T, X3);
                a.eor_reg(false, X2, X2, X3);
                if (w & F_V) a.orr_reg(false, rCCR, rCCR, X2, SH_LSL, 1);
                a.cmp_imm(false, X2, 0);
                set_L_on(NE);
            } else if (mac) {
                a.adds_reg(true, T, T, X0);
                if (w & F_V) {
                    a.cset(false, X2, VS);
                    a.orr_reg(false, rCCR, rCCR, X2, SH_LSL, 1);
                }
                set_L_on(VS);
            } else {
                a.mov(true, T, X0);
                if (round) rnd(T);
            }
            sm_sat(T, round, w);
            def(d);
            flags_out(T, w);
            return;
        }
        if (op >= 0x40) {
            switch (op & 7) {
            case 0: alu_addsub(op, d, 0, live); return;
            case 4: alu_addsub(op, d, 1, live); return;
            case 5: alu_addsub(op, d, 2, live); return;
            case 1: { /* tfr reg24 */
                static const int src[4] = {DSP_REG_X0, DSP_REG_Y0, DSP_REG_X1, DSP_REG_Y1};
                const Reg T = accr(d);
                ld_reg(X0, src[(op >> 4) & 3]);
                a.sbfiz(true, T, X0, 32, 24);
                def(d);
                return;
            }
            default: { /* or, eor, and: A1 with 24-bit reg */
                static const int src[4] = {DSP_REG_X0, DSP_REG_Y0, DSP_REG_X1, DSP_REG_Y1};
                const uint8_t w = (F_N | F_Z | F_V) & live;
                const Reg T = use(d);
                ld_reg(X1, src[(op >> 4) & 3]);
                a.lsl_imm(true, X1, X1, 32);
                if ((op & 7) == 2) {
                    a.orr_reg(true, T, T, X1);
                } else if ((op & 7) == 3) {
                    a.eor_reg(true, T, T, X1);
                } else {
                    a.orr_imm(true, X1, X1, 0xff000000ffffffffULL);
                    a.and_reg(true, T, T, X1);
                }
                def(d);
                if (w) {
                    a.movz(false, rCCR, 0);
                    a.ubfx(true, X0, T, 32, 24);
                    if (w & F_Z) {
                        a.cmp_imm(false, X0, 0);
                        a.cset(false, X1, EQ);
                        a.orr_reg(false, rCCR, rCCR, X1, SH_LSL, 2);
                    }
                    if (w & F_N) {
                        a.lsr_imm(false, X0, X0, 23);
                        a.orr_reg(false, rCCR, rCCR, X0, SH_LSL, 3);
                    }
                    sr_merge(w);
                }
                return;
            }
            }
        }
        switch (op) {
        case 0x00:
            return;
        case 0x01: case 0x09: /* tfr acc */
            a.mov(true, accr(d), use(d ^ 1));
            def(d);
            return;
        case 0x03: case 0x0b: { /* tst */
            const uint8_t w = (F_E | F_U | F_N | F_Z | F_V) & live;
            if (!w) return;
            const Reg T = use(d);
            a.movz(false, rCCR, 0);
            flags_out(T, w);
            return;
        }
        case 0x05: case 0x0d: alu_addsub(op, d, 2, live); return;
        case 0x10: case 0x18: case 0x20: case 0x28: case 0x30: case 0x38: alu_addsub(op, d, 0, live); return;
        case 0x14: case 0x1c: case 0x24: case 0x2c: case 0x34: case 0x3c: alu_addsub(op, d, 1, live); return;
        case 0x11: case 0x19: { /* rnd */
            const uint8_t w = (F_E | F_U | F_N | F_Z | F_V) & live;
            const Reg T = use(d);
            if (w) a.movz(false, rCCR, 0);
            rnd(T, X2);
            def(d);
            if (w & F_V) a.orr_reg(false, rCCR, rCCR, X2, SH_LSL, 1);
            a.cmp_imm(false, X2, 0);
            set_L_on(NE);
            sm_sat(T, true, w);
            flags_out(T, w);
            return;
        }
        case 0x13: case 0x1b: { /* clr */
            const uint8_t w = (F_E | F_U | F_N | F_Z | F_V) & live;
            a.movz(true, accr(d), 0);
            def(d);
            if (w) {
                a.mov_imm32(rCCR, w & (F_U | F_Z));
                sr_merge(w);
            }
            return;
        }
        case 0x32: case 0x3a: { /* asl #1: ADDS T, T, T sets C=bit63, V=bit63^bit62 */
            const uint8_t w = (F_E | F_U | F_N | F_Z | F_V | F_C) & live;
            const Reg T = use(d);
            a.adds_reg(true, T, T, T);
            if (w) {
                if (w & F_C) a.cset(false, rCCR, CS);
                else a.movz(false, rCCR, 0);
                if (w & F_V) {
                    a.cset(false, X0, VS);
                    a.orr_reg(false, rCCR, rCCR, X0, SH_LSL, 1);
                }
            }
            set_L_on(VS);
            sm_sat(T, false, w);
            def(d);
            flags_out(T, w);
            return;
        }
        case 0x22: case 0x2a: { /* asr #1 */
            const uint8_t w = (F_E | F_U | F_N | F_Z | F_V | F_C) & live;
            const Reg T = use(d);
            if (w) {
                if (w & F_C) a.ubfx(true, rCCR, T, 8, 1);
                else a.movz(false, rCCR, 0);
            }
            a.asr_imm(true, T, T, 9);
            a.lsl_imm(true, T, T, 8);
            sm_sat(T, false, w);
            def(d);
            flags_out(T, w);
            return;
        }
        case 0x26: case 0x2e: case 0x36: case 0x3e: { /* abs, neg */
            const uint8_t w = (F_E | F_U | F_N | F_Z | F_V) & live;
            const Reg T = use(d);
            if (w) a.movz(false, rCCR, 0);
            a.movz(true, X0, 0x8000, 48);
            a.cmp_reg(true, T, X0);
            a.cset(false, X2, EQ);
            a.neg(true, X0, T);
            if (op == 0x36 || op == 0x3e) {
                a.mov(true, T, X0);
            } else {
                a.cmp_imm(true, T, 0);
                a.csel(true, T, X0, T, LT);
            }
            def(d);
            if (w & F_V) a.orr_reg(false, rCCR, rCCR, X2, SH_LSL, 1);
            a.cmp_imm(false, X2, 0);
            set_L_on(NE);
            sm_sat(T, false, w);
            flags_out(T, w);
            return;
        }
        }
    }

    void alu(int op, uint8_t live)
    {
        if (alu_writes(op) != 0xff) {
            alu_native(op, live);
            return;
        }
        spill();
        drop();
        a.mov(true, X0, rCORE);
        callfn(dsp56k_rec_alu_fn(op));
        if (sm) {
            a.mov(true, X0, rCORE);
            a.mov_imm32(X1, (uint32_t)op);
            callfn((const void *)dsp56k_rec_alu_sm);
        }
        unspill();
    }

    /* --- Parallel moves (emu_pm_*) --- */
    void pm(uint32_t w, uint32_t w2, uint8_t live)
    {
        const int t = (w >> 20) & 0xf;
        const int op = w & 0xff;
        bool st;
        uint32_t sa;
        if (t == 0) {
            const int memspace = (w >> 15) & 1, numreg = (w >> 16) & 1;
            ea((w >> 11) & 7, (w >> 8) & 7, rT2, w2, &st, &sa);
            accu24(numreg, rT0);
            ld_reg(rT1, DSP_REG_X0 + (memspace << 1));
            alu(op, live);
            if (st) wr_static(memspace, sa, rT0);
            else wr(memspace, rT2, rT0, nullptr);
            acc_from24(numreg, rT1);
            return;
        }
        if (t == 1) {
            const bool imm = ea((w >> 11) & 7, (w >> 8) & 7, rT2, w2, &st, &sa);
            const int memspace = (w >> 14) & 1;
            static const int xr[4] = {DSP_REG_X0, DSP_REG_X1, DSP_REG_A, DSP_REG_B};
            static const int yr[4] = {DSP_REG_Y0, DSP_REG_Y1, DSP_REG_A, DSP_REG_B};
            const int numreg1 = memspace ? yr[(w >> 16) & 3] : xr[(w >> 18) & 3];
            const bool write1 = (w >> 15) & 1;
            if (write1) {
                if (imm) a.mov(false, rT0, rT2);
                else if (st) rd_static(memspace, sa, rT0);
                else rd(memspace, rT2, rT0);
            } else {
                src_reg(numreg1, rT0);
            }
            const int s2 = memspace ? ((w >> 19) & 1) : ((w >> 17) & 1);
            accu24(s2, rT1);
            alu(op, live);
            if (write1) {
                if (numreg1 == DSP_REG_A || numreg1 == DSP_REG_B) {
                    acc_from24(numreg1 & 1, rT0);
                }
                st_reg(numreg1, rT0);
            } else {
                if (st) wr_static(memspace, sa, rT0);
                else wr(memspace, rT2, rT0, nullptr);
            }
            const int d2 = memspace ? (DSP_REG_X0 + ((w >> 18) & 1)) : (DSP_REG_Y0 + ((w >> 16) & 1));
            st_reg(d2, rT1);
            return;
        }
        if (t == 2 || t == 3) {
            if (t == 2 && (w & 0xffff00) == 0x200000) {
                alu(op, live);
                return;
            }
            if (t == 2 && (w & 0xffe000) == 0x204000) {
                const int e = (w >> 8) & 0x1f;
                ea((e >> 3) & 7, e & 7, rT2, w2, &st, &sa);
                alu(op, live);
                return;
            }
            if (t == 2 && (w & 0xfc0000) == 0x200000) {
                const int srcreg = (w >> 13) & 0x1f, dstreg = (w >> 8) & 0x1f;
                src_reg(srcreg, rT0);
                alu(op, live);
                dst_reg(dstreg, rT0, true);
                return;
            }
            /* pm_3: #xx,D */
            alu(op, live);
            const int dstreg = (w >> 16) & 0x1f;
            uint32_t v = (w >> 8) & 0xff;
            if (dstreg >= DSP_REG_X0 && dstreg <= DSP_REG_B && !(dstreg >= DSP_REG_A0 && dstreg <= DSP_REG_B1)) {
                v <<= 16;
            }
            a.mov_imm32(rT0, v);
            if (dstreg == DSP_REG_A || dstreg == DSP_REG_B) {
                acc_from24(dstreg & 1, rT0);
            } else {
                dst_reg(dstreg, rT0, true);
            }
            return;
        }
        if (t == 4 && (w & 0xf40000) == 0x400000) {
            /* pm_4x: l:ea or l:aa */
            const int value = (w >> 8) & 0x3f;
            if (w & (1 << 14)) {
                ea((w >> 11) & 7, (w >> 8) & 7, rT2, w2, &st, &sa);
            } else {
                st = true;
                sa = value;
                a.mov_imm32(rT2, (uint32_t)value);
            }
            const int numreg = ((w >> 16) & 3) | ((w >> 17) & 4);
            const bool wrd = (w >> 15) & 1;
            if (wrd) {
                if (st) { rd_static(DSP_SPACE_X, sa, rT0); rd_static(DSP_SPACE_Y, sa, rT1); }
                else { rd(DSP_SPACE_X, rT2, rT0); rd(DSP_SPACE_Y, rT2, rT1); }
            } else {
                switch (numreg) {
                case 0: case 1: {
                    const Reg T = use(numreg);
                    s_bit(T);
                    a.ubfx(true, rT0, T, 32, 24);
                    a.ubfx(true, rT1, T, 8, 24);
                    break;
                }
                case 2: ld_reg(rT0, DSP_REG_X1); ld_reg(rT1, DSP_REG_X0); break;
                case 3: ld_reg(rT0, DSP_REG_Y1); ld_reg(rT1, DSP_REG_Y0); break;
                case 4: case 5: accu24(numreg & 1, rT0, rT1); break;
                case 6: accu24(0, rT0); accu24(1, rT1); break;
                default: accu24(1, rT0); accu24(0, rT1); break;
                }
            }
            alu(op, live);
            if (wrd) {
                switch (numreg) {
                case 0: case 1: {
                    const Reg T = use(numreg);
                    a.bfc(true, T, 0, 56);
                    a.bfi(true, T, rT0, 32, 24);
                    a.bfi(true, T, rT1, 8, 24);
                    def(numreg);
                    break;
                }
                case 2: st_reg(DSP_REG_X1, rT0); st_reg(DSP_REG_X0, rT1); break;
                case 3: st_reg(DSP_REG_Y1, rT0); st_reg(DSP_REG_Y0, rT1); break;
                case 4: case 5: {
                    const Reg T = accr(numreg & 1);
                    a.sbfiz(true, T, rT0, 32, 24);
                    a.bfi(true, T, rT1, 8, 24);
                    def(numreg & 1);
                    break;
                }
                case 6: acc_from24(0, rT0); acc_from24(1, rT1); break;
                default: acc_from24(1, rT0); acc_from24(0, rT1); break;
                }
            } else {
                if (st) { wr_static(DSP_SPACE_X, sa, rT0); wr_static(DSP_SPACE_Y, sa, rT1); }
                else { wr(DSP_SPACE_X, rT2, rT0, nullptr); wr(DSP_SPACE_Y, rT2, rT1, nullptr); }
            }
            return;
        }
        if (t >= 4 && t <= 7) {
            /* pm_5: x:ea/aa or y:ea/aa with one register */
            bool imm = false;
            const int value = (w >> 8) & 0x3f;
            if (w & (1 << 14)) {
                imm = ea((w >> 11) & 7, (w >> 8) & 7, rT2, w2, &st, &sa);
            } else {
                st = true;
                sa = value;
            }
            const int memspace = (w >> 19) & 1;
            const int numreg = ((w >> 16) & 7) | ((w >> 17) & (3 << 3));
            const bool wrd = (w >> 15) & 1;
            if (wrd) {
                if (imm) a.mov_imm32(rT0, sa);
                else if (st) rd_static(memspace, sa, rT0);
                else rd(memspace, rT2, rT0);
            } else {
                src_reg(numreg, rT0);
            }
            alu(op, live);
            if (wrd) {
                dst_reg(numreg, rT0, true);
            } else {
                if (st) wr_static(memspace, sa, rT0);
                else wr(memspace, rT2, rT0, nullptr);
            }
            return;
        }
        /* pm_8: x:ea and y:ea */
        int ea1 = (w >> 8) & 0x1f;
        if ((ea1 >> 3) == 0) ea1 |= 1 << 5;
        int ea2 = ((w >> 13) & 3) | ((w >> 17) & (3 << 3));
        if ((ea1 & (1 << 2)) == 0) ea2 |= 1 << 2;
        if ((ea2 >> 3) == 0) ea2 |= 1 << 5;
        ea((ea1 >> 3) & 7, ea1 & 7, rT2, w2, &st, &sa);
        ea((ea2 >> 3) & 7, ea2 & 7, rT3, w2, &st, &sa);
        static const int xr[4] = {DSP_REG_X0, DSP_REG_X1, DSP_REG_A, DSP_REG_B};
        static const int yr[4] = {DSP_REG_Y0, DSP_REG_Y1, DSP_REG_A, DSP_REG_B};
        const int numreg1 = xr[(w >> 18) & 3], numreg2 = yr[(w >> 16) & 3];
        const bool w1 = (w >> 15) & 1, w2b = (w >> 22) & 1;
        if (w1) rd(DSP_SPACE_X, rT2, rT0);
        else src_reg(numreg1, rT0);
        if (w2b) rd(DSP_SPACE_Y, rT3, rT1);
        else src_reg(numreg2, rT1);
        alu(op, live);
        if (w1) {
            if (numreg1 == DSP_REG_A || numreg1 == DSP_REG_B) acc_from24(numreg1 & 1, rT0);
            else st_reg(numreg1, rT0);
        } else {
            wr(DSP_SPACE_X, rT2, rT0, nullptr);
        }
        if (w2b) {
            if (numreg2 == DSP_REG_A || numreg2 == DSP_REG_B) acc_from24(numreg2 & 1, rT1);
            else st_reg(numreg2, rT1);
        } else {
            wr(DSP_SPACE_Y, rT3, rT1, nullptr);
        }
    }

    void write_reg(int numreg, Reg v)
    {
        if (numreg == DSP_REG_A || numreg == DSP_REG_B) {
            const int i = numreg & 1;
            flush();
            acc[i] = C_NONE;
            st_reg(DSP_REG_A0 + i, ZR);
            st_reg(DSP_REG_A1 + i, v);
            a.sbfx(false, X0, v, 23, 1);
            a.and_imm(false, X0, X0, 0xff);
            st_reg(DSP_REG_A2 + i, X0);
            return;
        }
        dst_reg(numreg, v, true);
    }

    /* --- Block exits and transfers --- */
    void transfer(uint32_t to)
    {
        const uint32_t la = (to - 1) & 0xffffff;
        if (to >= 1 && la <= 0xffff && r.la_cand[la]) {
            Label &plain = newlabel();
            Label &end = newlabel();
            ld_reg(X0, DSP_REG_SR);
            tbz(X0, DSP_SR_LF, plain);
            ld_reg(X0, DSP_REG_LA);
            a.mov_imm32(X1, la);
            a.cmp_reg(false, X0, X1);
            b_cond(NE, plain);

            ld_reg(X0, DSP_REG_LC);
            a.sub_imm(false, X0, X0, 1);
            a.uxth(X0, X0);
            st_reg(DSP_REG_LC, X0);
            cbz(false, X0, end);

            Label &other = newlabel();
            ld_reg(X0, DSP_REG_SSH);
            a.mov_imm32(X1, pc0);
            a.cmp_reg(false, X0, X1);
            b_cond(NE, other);
            back_edge();

            bind(other);
            {
                a.str32(X0, rCORE, OFF_PC);
                if (lazy_pending) materialize();
                int st[2] = {acc[0], acc[1]};
                flush_state(st);
                exit_dyn();
            }

            bind(end);
            {
                Label &bad = newlabel();
                if (lazy_pending) materialize();
                const bool was = lazy_pending;
                lazy_pending = false;
                a.mov(true, X0, rCTX);
                a.mov_imm32(X1, (uint32_t)mode);
                callfn((const void *)h_loop_end);
                a.and_imm(false, X0, X0, 0xff);
                cbz(false, X0, bad);
                transfer_plain(to);
                bind(bad);
                int st[2] = {acc[0], acc[1]};
                flush_state(st);
                st_pc_imm(to);
                a.b(r.exit_code);
                lazy_pending = was;
            }
            bind(plain);
        }
        transfer_plain(to);
    }

    void warm_up()
    {
        for (int i = 0; i < 2; i++) {
            if (acc[i] == C_NONE) acc_load(i);
        }
    }

    void back_edge()
    {
        warm_up();
        b(loop_head);
    }

    void transfer_plain(uint32_t to)
    {
        if (to == pc0) {
            back_edge();
            return;
        }
        if (lazy_pending) materialize();
        if (to < DSP_PRAM_SIZE) {
            warm_up();
            if (r.warm[mode][to]) {
                a.b(r.warm[mode][to]);
                return;
            }
        } else {
            int st[2] = {acc[0], acc[1]};
            flush_state(st);
        }
        uint8_t *site = a.b();
        uint8_t *stub = a.p;
        if (!patch_branch(site, stub)) failed = true;
        if (to < DSP_PRAM_SIZE) {
            acc_store(0);
            acc_store(1);
        }
        st_pc_imm(to);
        if (to < DSP_PRAM_SIZE) {
            a.mov(true, X0, rCTX);
            a.mov_imm64(X1, (uint64_t)(uintptr_t)site);
            callfn((const void *)h_link);
            a.cbz(true, X0, r.exit_code);
            a.br(X0);
        } else {
            a.b(r.exit_code);
        }
    }

    void jcc_dsp(int cc, Label &l)
    {
        ld_reg(X0, DSP_REG_SR);
        const bool neg = cc >= 8;
        switch (cc & 7) {
        case 0: if (neg) tbnz(X0, 0, l); else tbz(X0, 0, l); return; /* C */
        case 2: if (neg) tbnz(X0, 2, l); else tbz(X0, 2, l); return; /* Z */
        case 3: if (neg) tbnz(X0, 3, l); else tbz(X0, 3, l); return; /* N */
        case 5: if (neg) tbnz(X0, 5, l); else tbz(X0, 5, l); return; /* E */
        case 6: if (neg) tbnz(X0, 6, l); else tbz(X0, 6, l); return; /* L */
        case 1: /* GE: (N ^ V) == 0 (bit 1) */
            a.eor_reg(false, X1, X0, X0, SH_LSR, 2);
            if (neg) tbnz(X1, 1, l); else tbz(X1, 1, l);
            return;
        case 7: /* GT: (Z | (N ^ V)) == 0 (bit 1) */
            a.eor_reg(false, X1, X0, X0, SH_LSR, 2);
            a.orr_reg(false, X1, X1, X0, SH_LSR, 1);
            if (neg) tbnz(X1, 1, l); else tbz(X1, 1, l);
            return;
        default: /* 4 NN: (Z | (~U & ~E)) == 0 (bit 2) */
            a.mvn(false, X1, X0);
            a.and_reg(false, X1, X1, X1, SH_LSR, 1);
            a.orr_reg(false, X1, X0, X1, SH_LSR, 2);
            if (neg) tbnz(X1, 2, l); else tbz(X1, 2, l);
            return;
        }
    }

    /* --- Emit one instruction --- */
    void ins(Ins &in)
    {
        const uint32_t next = in.pc + in.len;
        switch (in.kind) {
        case K_NOP:
            return;
        case K_PM:
            pm(in.w, in.w2, in.live);
            return;
        case K_REP: {
            Label &loop = newlabel();
            ld_reg(X0, DSP_REG_LC);
            st_reg(DSP_REG_LCSAVE, X0);
            if (in.count > 1) a.add_any(true, rBUD, rBUD, -(int32_t)(in.count - 1));
            a.mov_imm32(X0, in.count);
            a.str64(X0, SP, SLOT_REP);
            for (int i = 0; i < 2; i++) {
                use(i);
                acc[i] = C_DIRTY;
            }
            bind(loop);
            pm(in.iw, in.iw2, in.live);
            for (int i = 0; i < 2; i++) {
                if (acc[i] == C_NONE) acc_load(i);
                acc[i] = C_DIRTY;
            }
            a.ldr64(X0, SP, SLOT_REP);
            a.subs_imm(true, X0, X0, 1);
            a.str64(X0, SP, SLOT_REP);
            b_cond(NE, loop);
            ld_reg(X0, DSP_REG_LCSAVE);
            st_reg(DSP_REG_LC, X0);
            return;
        }
        case K_MOVE_XY_IMM: {
            const uint32_t w = in.w;
            const uint32_t xxx = (((w >> 11) & 0x3f) << 1) + ((w >> 6) & 1);
            const bool W = (w >> 4) & 1;
            const int n = (w >> 8) & 7, numreg = w & 0xf;
            ld_reg(rT2, DSP_REG_R0 + n);
            a.add_any(false, rT2, rT2, sext(7, xxx));
            a.and_imm(false, rT2, rT2, 0xffffffu);
            if (!W) {
                src_reg(numreg, rT0);
                Label &ex = newlabel();
                wr(in.space, rT2, rT0, in.space == DSP_SPACE_X ? &ex : nullptr);
                if (in.space == DSP_SPACE_X) after_exit(ex, k + 1, next);
            } else {
                rd(in.space, rT2, rT0);
                write_reg(numreg, rT0);
            }
            return;
        }
        case K_MOVE_X_LONG: {
            const uint32_t w = in.w;
            const bool W = (w >> 6) & 1;
            const int n = (w >> 8) & 7, numreg = w & 0x3f;
            ld_reg(rT2, DSP_REG_R0 + n);
            a.add_any(false, rT2, rT2, (int32_t)(in.w2 & 0xffffffu));
            a.and_imm(false, rT2, rT2, 0xffffffu);
            if (!W) {
                src_reg(numreg, rT0);
                Label &ex = newlabel();
                wr(DSP_SPACE_X, rT2, rT0, &ex);
                after_exit(ex, k + 1, next);
            } else {
                rd(DSP_SPACE_X, rT2, rT0);
                write_reg(numreg, rT0);
            }
            return;
        }
        case K_ALUIMM: {
            const int d = in.id;
            if (in.iop <= 2) {
                const uint8_t w = (F_E | F_U | F_N | F_Z | F_V | F_C) & in.live;
                const Reg T = use(d);
                if (in.isext) {
                    const uint64_t val = ((uint64_t)(int64_t)sext(24, in.ix)) << 32;
                    a.mov_imm64(X1, val);
                } else {
                    a.mov_imm64(X1, ((uint64_t)in.ix) << 32);
                }
                Reg res = T;
                if (in.iop == 2) {
                    a.mov(true, rCMP, T);
                    res = rCMP;
                }
                if (in.iop == 0) a.adds_reg(true, res, res, X1);
                else a.subs_reg(true, res, res, X1);
                if (w) {
                    if (w & F_C) a.cset(false, rCCR, in.iop == 0 ? CS : CC);
                    else a.movz(false, rCCR, 0);
                    if (w & F_V) {
                        a.cset(false, X0, VS);
                        a.orr_reg(false, rCCR, rCCR, X0, SH_LSL, 1);
                    }
                }
                set_L_on(VS);
                sm_sat(res, false, w);
                flags_out(res, w);
                if (in.iop != 2) def(d);
            } else {
                const uint8_t w = (F_N | F_Z | F_V) & in.live;
                const Reg T = use(d);
                if (in.iop == 4) {
                    a.mov_imm64(X1, ((uint64_t)in.ix) << 32);
                    a.orr_reg(true, T, T, X1);
                } else {
                    const uint64_t mask = 0xff000000ffffffffULL | (((uint64_t)in.ix) << 32);
                    a.and_imm(true, T, T, mask);
                }
                def(d);
                if (w) {
                    a.movz(false, rCCR, 0);
                    a.ubfx(true, X0, T, 32, 24);
                    if (w & F_Z) {
                        a.cmp_imm(false, X0, 0);
                        a.cset(false, X1, EQ);
                        a.orr_reg(false, rCCR, rCCR, X1, SH_LSL, 2);
                    }
                    if (w & F_N) {
                        a.lsr_imm(false, X0, X0, 23);
                        a.orr_reg(false, rCCR, rCCR, X0, SH_LSL, 3);
                    }
                    sr_merge(w);
                }
            }
            return;
        }
        case K_FB2: {
            drop();
            Label &out = newlabel();
            a.mov(true, X0, rCTX);
            a.mov_imm32(X1, in.pc);
            a.mov_imm32(X2, next);
            callfn((const void *)h_fallback2);
            a.and_imm(false, X0, X0, 0xff);
            cbz(false, X0, out);
            exit_stub(out, k + 1, []() {}, true);
            return;
        }
        case K_MOVEP: {
            const uint32_t w = in.w;
            const bool W = (w >> 15) & 1;
            const int mode = (w >> 11) & 7, n = (w >> 8) & 7;
            bool st = false, imm = false;
            uint32_t sa = 0;
            if (in.preg < 0) imm = ea(mode, n, rT2, in.w2, &st, &sa);
            if (W) {
                if (in.preg >= 0) src_reg(in.preg, rT0);
                else if (imm) a.mov(false, rT0, rT2);
                else if (st) rd_static(in.space, sa, rT0);
                else rd(in.space, rT2, rT0);
                spill();
                a.mov_imm32(X1, in.baddr);
                a.mov(false, X2, rT0);
                if (in.bspace == DSP_SPACE_X) {
                    a.mov(true, X0, rCTX);
                    callfn((const void *)h_write_x);
                    unspill();
                    Label &ex = newlabel();
                    a.and_imm(false, X0, X0, 0xff);
                    cbnz(false, X0, ex);
                    after_exit(ex, k + 1, next);
                } else {
                    a.mov(true, X0, rCORE);
                    callfn((const void *)h_write_y);
                    unspill();
                }
            } else {
                spill();
                a.mov(true, X0, rCORE);
                a.mov_imm32(X1, in.baddr);
                callfn((const void *)(in.bspace == DSP_SPACE_X ? h_read_x : h_read_y));
                unspill_but(rT0);
                a.mov(false, rT0, X0);
                if (in.preg >= 0) {
                    write_reg(in.preg, rT0);
                } else if (st) {
                    wr_static(in.space, sa, rT0);
                } else {
                    wr(in.space, rT2, rT0, nullptr);
                }
            }
            return;
        }
        case K_SHIFT_IMM: {
            const uint32_t n = in.ix;
            const int d = in.id, src = in.isext ? 1 : 0;
            const uint8_t w = (F_E | F_U | F_N | F_Z | F_V | F_C) & in.live;
            const Reg S = use(src);
            const Reg T = accr(d);
            if (w) a.movz(false, rCCR, 0);
            if (in.iop) {
                /* dsp_asl56 */
                a.mov(true, X0, S);
                if (w & F_C) a.ubfx(true, rCCR, X0, 64u - n, 1);
                a.asr_imm(true, X1, X0, 63u - n);
                a.add_imm(true, X1, X1, 1);
                a.cmp_imm(true, X1, 1);
                a.cset(false, X2, HI);
                if (w & F_V) a.orr_reg(false, rCCR, rCCR, X2, SH_LSL, 1);
                a.cmp_imm(false, X2, 0);
                set_L_on(NE);
                a.lsl_imm(true, T, X0, n);
            } else {
                /* dsp_asr56 */
                a.mov(true, X0, S);
                if (w & F_C) a.ubfx(true, rCCR, X0, n + 7u, 1);
                a.asr_imm(true, X0, X0, 8u + n);
                a.lsl_imm(true, T, X0, 8);
            }
            sm_sat(T, false, w);
            def(d);
            flags_out(T, w);
            return;
        }
        case K_LUA_REL: {
            const uint32_t w = in.w;
            const uint32_t aa = ((w >> 4) & 0xf) + (((w >> 11) & 7) << 4);
            const int n = (w >> 8) & 7, d = w & 7;
            ld_reg(X0, DSP_REG_R0 + n);
            a.add_any(false, X0, X0, sext(7, aa));
            a.and_imm(false, X0, X0, 0xffffffu);
            st_reg(((w >> 3) & 1) ? DSP_REG_N0 + d : DSP_REG_R0 + d, X0);
            if (!((w >> 3) & 1)) {
                Label &ex = newlabel();
                a.mov_imm32(X1, 0xffffu);
                a.cmp_reg(false, X0, X1);
                b_cond(HI, ex);
                after_exit(ex, k + 1, next);
            }
            return;
        }
        case K_LUA: {
            const uint32_t w = in.w;
            const int e = (w >> 8) & 0x1f, n = (w >> 8) & 7, d = w & 7;
            ld_reg(rT0, DSP_REG_R0 + n);
            bool st;
            uint32_t sa;
            ea((e >> 3) & 7, e & 7, rT2, 0, &st, &sa);
            ld_reg(rT1, DSP_REG_R0 + n);
            st_reg(DSP_REG_R0 + n, rT0);
            st_reg(((w >> 3) & 1) ? DSP_REG_N0 + d : DSP_REG_R0 + d, rT1);
            return;
        }
        case K_DO_IMM: {
            Label &bad = newlabel();
            a.mov(true, X0, rCTX);
            a.mov_imm32(X1, in.target);
            a.mov_imm32(X2, in.count);
            a.mov_imm32(X3, next);
            callfn((const void *)h_do);
            a.and_imm(false, X0, X0, 0xff);
            cbz(false, X0, bad);
            exit_stub(bad, k + 1, [this, next]() { st_pc_imm(next); });
            return;
        }
        case K_LOGIC_SR: {
            const uint32_t v = in.ix;
            if (in.id == 2) {
                ld_reg(X0, DSP_REG_OMR);
                if (in.iop) a.orr_imm(false, X0, X0, v);
                else a.and_imm(false, X0, X0, v);
                st_reg(DSP_REG_OMR, X0);
            } else if (in.id == 1) {
                ld_reg(X0, DSP_REG_SR);
                if (in.iop) a.orr_imm(false, X0, X0, v);
                else a.and_imm(false, X0, X0, 0xff00u | v);
                st_reg(DSP_REG_SR, X0);
            } else {
                ld_reg(X0, DSP_REG_SR);
                if (in.iop) a.orr_imm(false, X0, X0, v << 8);
                else a.and_imm(false, X0, X0, (v << 8) | 0xffu);
                st_reg(DSP_REG_SR, X0);
            }
            if (in.term) {
                int st[2] = {acc[0], acc[1]};
                flush_state(st);
                a.mov(true, X0, rCTX);
                a.mov_imm32(X1, next);
                callfn((const void *)h_next);
                a.cbz(true, X0, r.exit_code);
                a.br(X0);
            }
            return;
        }
        case K_FALLBACK:
            drop();
            a.mov(true, X0, rCTX);
            a.mov_imm32(X1, in.pc);
            callfn((const void *)h_fallback);
            exit_dyn();
            return;
        case K_JMP:
            transfer(in.target);
            return;
        case K_JSR: {
            Label &bad = newlabel();
            a.mov(true, X0, rCTX);
            a.mov_imm32(X1, next);
            callfn((const void *)h_push);
            a.and_imm(false, X0, X0, 0xff);
            cbz(false, X0, bad);
            transfer(in.target);
            bind(bad);
            {
                int st[2] = {acc[0], acc[1]};
                flush_state(st);
                st_pc_imm(in.target);
                a.b(r.exit_code);
            }
            return;
        }
        case K_RTS: {
            int st[2] = {acc[0], acc[1]};
            flush_state(st);
            a.mov(true, X0, rCTX);
            callfn((const void *)h_rts);
            exit_dyn();
            return;
        }
        case K_JCC: {
            Label &taken = newlabel();
            jcc_dsp(in.cc, taken);
            transfer(next);
            bind(taken);
            transfer(in.target);
            return;
        }
        case K_BITBR: {
            if (in.bpp) {
                spill();
                a.mov(true, X0, rCORE);
                a.mov_imm32(X1, in.baddr);
                callfn((const void *)(in.bspace ? h_read_y : h_read_x));
                unspill_but(rT0);
                a.mov(false, rT0, X0);
            } else {
                src_reg(in.breg, rT0);
            }
            Label &taken = newlabel();
            if (in.bset) tbnz(rT0, (uint32_t)in.bbit, taken);
            else tbz(rT0, (uint32_t)in.bbit, taken);
            transfer(next);
            bind(taken);
            transfer(in.target);
            return;
        }
        }
    }

    void after_exit(Label &ex, int k_done, uint32_t next)
    {
        int st[2] = {acc[0], acc[1]};
        Label *e = &ex;
        deferred.push_back([this, st, k_done, next, e]() {
            bind(*e);
            int s2[2] = {st[0], st[1]};
            flush_state(s2);
            if (n_ins - k_done) a.add_any(true, rBUD, rBUD, n_ins - k_done);
            st_pc_imm(next);
            a.mov(true, X0, rCTX);
            callfn((const void *)h_loop_check);
            a.b(r.exit_code);
        });
    }
};

/* ---------------------------------------------------------------------- */

void *alloc_exec(size_t size)
{
#if defined(__APPLE__)
    const int flags = MAP_PRIVATE | MAP_ANON | MAP_JIT;
#else
    const int flags = MAP_PRIVATE | MAP_ANONYMOUS;
#endif
    void *p = mmap(nullptr, size, PROT_READ | PROT_WRITE | PROT_EXEC, flags, -1, 0);
    return p == MAP_FAILED ? nullptr : p;
}

void free_exec(void *p, size_t size)
{
    munmap(p, size);
}

bool Rec::init()
{
    init_tkinds();
    size = 8u << 20;
    buf = (uint8_t *)alloc_exec(size);
    if (!buf) return false;
    end = buf + size;

    ctx.rec = this;
    ctx.xram = dsp->core.xram;
    ctx.yram = dsp->core.yram;
    ctx.mix = dsp->core.mixbuffer;
    ctx.native_irq = 0;
    eun_tables(&ctx);

    {
        JitWriteGuard guard;
        Asm a(buf, end);
        /* enter(dsp_core_t *c [x0], void *code [x1], int64_t budget [x2], Ctx *ctx [x3]) -> budget left [x0] */
        enter = (int64_t (*)(dsp_core_t *, void *, int64_t, Ctx *))(void *)a.p;
        a.stp64_pre(X29, X30, SP, -128);
        a.add_imm(true, X29, SP, 0);
        a.stp64(X19, X20, SP, 32);
        a.stp64(X21, X22, SP, 48);
        a.stp64(X23, X24, SP, 64);
        a.stp64(X25, X26, SP, 80);
        a.stp64(X27, X28, SP, 96);
        a.mov(true, rCORE, X0);
        a.mov(true, rCTX, X3);
        a.mov(true, rBUD, X2);
        a.movz(false, rLAZF, 0);
        a.br(X1);

        exit_code = a.p;
        a.mov(true, X0, rBUD);
        a.ldp64(X27, X28, SP, 96);
        a.ldp64(X25, X26, SP, 80);
        a.ldp64(X23, X24, SP, 64);
        a.ldp64(X21, X22, SP, 48);
        a.ldp64(X19, X20, SP, 32);
        a.ldp64_post(X29, X30, SP, 128);
        a.ret();

        if (a.failed) return false;
        code_base = (uint8_t *)(((uintptr_t)a.p + 15u) & ~(uintptr_t)15u);
        guard.commit(buf, (size_t)(a.p - buf));
    }
    reset();
    nc_log("hakuX-apu", "dsp: ARM64 DSP56300 JIT initialized");
    return true;
}

void Rec::reset()
{
    p = code_base;
    memset(entry, 0, sizeof(entry));
    memset(warm, 0, sizeof(warm));
    gen = dsp->core.pram_gen;
    scan();
    n_resets++;
}

void Rec::scan()
{
    memset(la_cand, 0, sizeof(la_cand));
    const dsp_core_t *c = &dsp->core;
    for (uint32_t pc = 0; pc + 1 < DSP_PRAM_SIZE; pc++) {
        const uint32_t w = c->pram[pc];
        if (w >= 0x100000 || (w & 0xff000000)) continue;
        const TKind t = tkind_of(w);
        if (t == T_DO || t == T_DO_IMM) la_cand[c->pram[pc + 1] & 0xffff] = 1;
        if (t == T_DOR || t == T_DOR_IMM) la_cand[(pc + c->pram[pc + 1]) & 0xffff] = 1;
    }
}

struct CompileTimer {
    Rec *r;
    std::chrono::steady_clock::time_point t0 = std::chrono::steady_clock::now();
    ~CompileTimer()
    {
        const uint64_t ns = (uint64_t)std::chrono::duration_cast<std::chrono::nanoseconds>(
                                std::chrono::steady_clock::now() - t0).count();
        r->st_compile_ns += ns;
        r->st_frame_compile_ns += ns;
        r->run_compile_ns += ns;
    }
};

static uint64_t compile_cap_ns()
{
    static int64_t cap = -1;
    if (cap < 0) {
        const char *e = getenv("HAKUX_DSP_COMPILE_CAP_US");
        cap = (e && *e ? strtoll(e, nullptr, 10) : 250) * 1000;
        if (cap < 0) cap = 0;
    }
    return (uint64_t)cap;
}

void *Rec::compile(uint32_t pc0, int mode)
{
    if (pc0 >= DSP_PRAM_SIZE) return nullptr;
    if (entry[mode][pc0]) return entry[mode][pc0];
    if (dsp->is_gp && !g_step_mode && !g_exact_budget && compile_cap_ns() &&
        run_compile_ns >= compile_cap_ns()) {
        st_deferred++;
        return nullptr;
    }
    CompileTimer timer{this};
    if (end - p < 64 * 1024) {
        reset();
    }
    const dsp_core_t *c = &dsp->core;

    std::vector<Ins> v;
    uint32_t pc = pc0;
    bool ends_at_la = false;
    for (;;) {
        Ins in = decode(c, pc, la_cand);
        v.push_back(in);
        if (in.term) break;
        const uint32_t next = pc + in.len;
        if (next - 1 <= 0xffff && la_cand[next - 1]) { ends_at_la = true; break; }
        if (v.size() >= max_block || next >= DSP_PRAM_SIZE) break;
        pc = next;
    }

    uint8_t live = F_ALL;
    for (size_t i = v.size(); i-- > 0;) {
        v[i].live = live;
        live = (uint8_t)((live & ~v[i].fw) | v[i].fr);
    }
    bool backedge = ends_at_la;
    for (const Ins &in : v) {
        if (in.term && in.target == pc0 && in.kind != K_RTS && in.kind != K_FALLBACK) backedge = true;
    }

    JitWriteGuard guard;
    Gen g(*this, p, end);
    g.pc0 = pc0;
    g.scale = mode & 3;
    g.mode = mode;
    g.sm = (mode & 4) != 0;
    g.n_ins = (int)v.size();
    uint8_t *start = g.a.p;

    for (int i = 0; i < 2; i++) {
        g.acc_load(i);
        g.acc[i] = C_DIRTY;
        g.loop_state[i] = C_DIRTY;
    }
    if (backedge) {
        int last = -1;
        for (size_t i = 0; i < v.size(); i++) {
            if (v[i].fw) last = (int)i;
        }
        bool ok = last >= 0 && lazy_capable(v[last]);
        for (size_t i = last + 1; ok && i < v.size(); i++) {
            if (v[i].fr) ok = false;
        }
        if (ok) {
            uint8_t lb = 0;
            for (size_t i = v.size(); i-- > 0;) {
                lb = (uint8_t)((lb & ~v[i].fw) | v[i].fr);
            }
            if (!(lb & v[last].fw)) g.lazy_k = last;
        }
    }

    uint8_t *warm_at = g.a.p;
    g.bind(g.loop_head);
    {
        Label &stub = g.newlabel();
        g.a.subs_imm(true, rBUD, rBUD, (uint32_t)g.n_ins);
        g.b_cond(LT, stub);
        Gen *gp = &g;
        g.exit_stub(stub, 0, [gp, pc0]() {
            if (gp->lazy_k >= 0) {
                Label &skip = gp->newlabel();
                gp->tbz(rLAZF, 31, skip);
                gp->materialize();
                gp->bind(skip);
            }
            gp->st_pc_imm(pc0);
        });
    }
    for (size_t i = 0; i < v.size(); i++) {
        g.k = (int)i;
        g.ins(v[i]);
    }
    const Ins &last = v.back();
    if (!last.term) {
        g.transfer(last.pc + last.len);
    }
    for (size_t i = 0; i < g.deferred.size(); i++) {
        g.deferred[i]();
    }
    if (g.a.failed || g.failed) {
        return nullptr;
    }
    guard.commit(start, (size_t)(g.a.p - start));
    p = g.a.p;
    entry[mode][pc0] = start;
    warm[mode][pc0] = warm_at;
    n_blocks++;
    return start;
}

Rec *rec_of(DSPState *dsp)
{
    Rec *r = (Rec *)dsp->rec;
    if (r) return r->broken ? nullptr : r;
    r = new Rec();
    r->dsp = dsp;
    if (!r->init()) {
        nc_log("hakuX-apu", "dsp: no executable memory for the ARM64 DSP recompiler, falling back to interpreter");
        r->broken = true;
        dsp->rec = r;
        return nullptr;
    }
    dsp->rec = r;
    return r;
}

} // namespace

extern "C" bool dsp_rec_run(DSPState *dsp, int cycles)
{
    Rec *r = rec_of(dsp);
    if (!r) return false;
    dsp_core_t *c = &dsp->core;
    dsp->save_cycles += cycles;
    if (dsp->save_cycles <= 0) return true;
    r->run_compile_ns = 0;
    int dma_timer = 0;
    while (dsp->save_cycles > 0) {
        if (c->pram_gen != r->gen) r->reset();
        if (r->clean() && c->pc < DSP_PRAM_SIZE) {
            void *code = r->compile(c->pc, mode_of(c));
            if (code) {
                const int64_t budget = dsp->save_cycles / 2 + ((g_step_mode || g_exact_budget) ? 1 : 64);
                r->ctx.native_irq = 0;
                const int64_t left = r->enter(c, code, budget, &r->ctx);
                int64_t ran = budget - left;
                if (ran < 0) ran = 0;
                r->st_enter++;
                r->st_jit += ran;
                dsp->save_cycles -= (int)(2 * ran);
                c->cycle_count += (uint32_t)ran;
                if (r->ctx.native_irq) {
                    dsp56k_rec_post_interrupts(c);
                }
                if (c->is_idle) break;
                if (ran > 0) continue;
            }
        }
        {
            const uint32_t sr = c->registers[DSP_REG_SR];
            r->st_interp++;
            r->st_unclean[(sr & SR_GUARD) ? 0 : (c->loop_rep || c->pc_on_rep) ? 1 :
                          (c->interrupt_state || c->interrupt_counter) ? 2 :
                          (dsp->dma.control & DMA_CONTROL_RUNNING) ? 3 :
                          ((sr & SR_LF) && !r->la_cand[c->registers[DSP_REG_LA] & 0xffff]) ? 4 :
                          c->pc >= DSP_PRAM_SIZE ? 5 : 6]++;
        }
        dsp56k_execute_instruction(c);
        dsp->save_cycles -= c->instr_cycle;
        c->cycle_count++;
        if (dsp->dma.control & DMA_CONTROL_RUNNING) {
            dma_timer++;
        }
        if (dma_timer > 2) {
            dma_timer = 0;
            dsp->dma.control &= ~DMA_CONTROL_RUNNING;
            dsp->dma.control |= DMA_CONTROL_STOPPED;
        }
        if (c->is_idle) break;
    }
    return true;
}

extern "C" void dsp_rec_frame_stats(DSPState *dsp)
{
    Rec *r = (Rec *)dsp->rec;
    if (!r || r->broken) return;
    if (r->st_frame_compile_ns > r->st_max_frame_compile_ns) r->st_max_frame_compile_ns = r->st_frame_compile_ns;
    r->st_frame_compile_ns = 0;
    if (++r->st_frames < 1500) return;
    r->st_frames = 0;
    nc_log("hakuX-apu", "dsp rec: compiled %llu blocks, %.2f ms this sec, %.2f ms worst frame, %llu deferred",
           (unsigned long long)r->n_blocks, r->st_compile_ns / 1e6,
           r->st_max_frame_compile_ns / 1e6, (unsigned long long)r->st_deferred);
    r->st_compile_ns = 0;
    r->st_max_frame_compile_ns = 0;
    r->st_deferred = 0;
    char top[256];
    size_t o = 0;
    for (int k = 0; k < 6; k++) {
        int best = -1;
        for (int i = 0; i < DSP_PRAM_SIZE; i++) {
            if (r->st_fb_pc[i] && (best < 0 || r->st_fb_pc[i] > r->st_fb_pc[best])) best = i;
        }
        if (best < 0) break;
        o += snprintf(top + o, sizeof(top) - o, " %04x:%06x*%u", best, dsp->core.pram[best], r->st_fb_pc[best]);
        r->st_fb_pc[best] = 0;
    }
    top[o] = 0;
    nc_log("hakuX-apu", "dsp rec: enters=%llu jit=%llu interp=%llu (scale/T %llu rep %llu irq %llu dma %llu la %llu pc %llu other %llu) fallbacks=%llu blocks=%llu resets=%llu top:%s",
           (unsigned long long)r->st_enter, (unsigned long long)r->st_jit, (unsigned long long)r->st_interp,
           (unsigned long long)r->st_unclean[0], (unsigned long long)r->st_unclean[1], (unsigned long long)r->st_unclean[2],
           (unsigned long long)r->st_unclean[3], (unsigned long long)r->st_unclean[4], (unsigned long long)r->st_unclean[5],
           (unsigned long long)r->st_unclean[6], (unsigned long long)r->st_fallback, (unsigned long long)r->n_blocks,
           (unsigned long long)r->n_resets, top);
    r->st_enter = r->st_jit = r->st_interp = r->st_fallback = 0;
    memset(r->st_unclean, 0, sizeof(r->st_unclean));
    memset(r->st_fb_pc, 0, sizeof(r->st_fb_pc));
}

extern "C" bool dsp_rec_available(DSPState *dsp)
{
    return rec_of(dsp) != nullptr;
}

extern "C" void dsp_rec_destroy(DSPState *dsp)
{
    Rec *r = (Rec *)dsp->rec;
    if (!r) return;
    if (r->buf) free_exec(r->buf, r->size);
    delete r;
    dsp->rec = nullptr;
}

/* ---------------------------------------------------------------------- */
/* Randomized bit-exact self-test & Motorola manual unit tests            */

namespace {

struct Rng {
    uint64_t s;
    uint32_t next()
    {
        s ^= s << 13;
        s ^= s >> 7;
        s ^= s << 17;
        return (uint32_t)(s >> 11);
    }
    uint32_t below(uint32_t n) { return n ? next() % n : 0; }
};

uint32_t g_fz_hash;

uint32_t fz_read_periph(dsp_core_t *core, uint32_t address)
{
    (void)core;
    return (address * 2654435761u) & 0xffffff;
}

void fz_write_periph(dsp_core_t *core, uint32_t address, uint32_t value)
{
    g_fz_hash = (g_fz_hash ^ address) * 16777619u;
    g_fz_hash = (g_fz_hash ^ value) * 16777619u;
    if (address == 0xffffc4 && (value & 1)) {
        core->is_idle = true;
    }
}

void fz_scratch(void *, uint8_t *ptr, uint32_t, size_t len, bool dir)
{
    if (!dir) memset(ptr, 0, len);
}

void fz_fifo(void *, uint8_t *ptr, unsigned int, size_t len, bool dir)
{
    if (!dir) memset(ptr, 0, len);
}

uint32_t fz_word(Rng &g, uint32_t pc, uint32_t len, uint32_t *w2, int *nw)
{
    *nw = 1;
    *w2 = g.below(4) ? g.below(0x2000) : (g.next() & 0xffffff);
    const uint32_t tgt = g.below(8) ? pc + 1 + g.below(len + 8 - pc) : g.below(len + 8);
    switch (g.below(32)) {
    default: {
        uint32_t w = 0x100000 | (g.next() & 0xefffff);
        if ((g.next() & 3) == 0) w = (w & 0xffff00) | (0x80 + g.below(0x80));
        *nw = pm_len(w);
        if (*nw == 2 && g.below(4) == 0) *w2 = 0xffffc0 + g.below(64);
        else if (*nw == 2 && is_periph_x(*w2)) *w2 &= 0xffff;
        return w;
    }
    case 0: return 0x000000;
    case 1: return 0x0c0000 | (tgt & 0xfff);
    case 2: return 0x0e0000 | (g.below(16) << 12) | (tgt & 0xfff);
    case 3: {
        const int32_t off = (int32_t)tgt - (int32_t)pc;
        if (off < -256 || off > 255) return 0;
        const uint32_t x = (uint32_t)off & 0x1ff;
        const uint32_t enc = (x & 0x1f) | ((x & 0x1e0) << 1);
        return g.below(2) ? (0x050c00 | enc) : (0x050400 | (g.below(16) << 12) | enc);
    }
    case 4: {
        static const int regs[] = {4, 5, 6, 7, 14, 15, 16, 17, 18, 19, 24, 25};
        const int reg = regs[g.below(12)];
        *nw = 2;
        const uint32_t b = g.below(24);
        switch (g.below(4)) {
        case 0: *w2 = tgt; return 0x0ac000 | (reg << 8) | 0x00 | b;
        case 1: *w2 = tgt; return 0x0ac000 | (reg << 8) | 0x20 | b;
        case 2: *w2 = (tgt - pc) & 0xffffff; return 0x0cc000 | (reg << 8) | 0x80 | b;
        default: *w2 = (tgt - pc) & 0xffffff; return 0x0cc000 | (reg << 8) | 0xa0 | b;
        }
    }
    case 5: {
        const uint32_t xxx = g.below(128);
        return 0x020080 | ((xxx >> 1) << 11) | ((xxx & 1) << 6) | (g.below(8) << 8) |
               (g.below(2) << 5) | (g.below(2) << 4) | g.below(16);
    }
    case 6: return 0x0600a0 | (g.below(6) << 8);
    case 7: {
        *nw = 2;
        const uint32_t n = g.below(5);
        if (g.below(2)) {
            *w2 = 2 + g.below(6);
            return 0x060090 | (n << 8);
        }
        *w2 = (pc + 2 + g.below(6)) & 0xffff;
        return 0x060080 | (n << 8);
    }
    case 8:
        if (g.below(2)) return 0x00000c;
        return 0x0d0000 | (tgt & 0xfff);
    case 9: return 0x0500a0 | (g.below(256) << 8) | g.below(32);
    case 15: {
        const uint32_t W = g.below(2), pp = g.below(64);
        switch (g.below(3)) {
        case 0: {
            const uint32_t mm = g.below(2) ? (4 << 3) | g.below(8) : (g.below(4) << 3) | g.below(8);
            return 0x080080 | (g.below(2) << 16) | (W << 15) | 0x4000 | (mm << 8) | (g.below(2) << 6) | pp;
        }
        case 1: {
            const uint32_t mm = (g.below(4) << 3) | g.below(8);
            return 0x070000 | (W << 15) | 0x4000 | (mm << 8) | (g.below(2) << 6) | pp;
        }
        default: {
            static const int regs[] = {4, 5, 6, 7, 14, 15, 16, 17, 24, 25};
            return 0x084000 | (g.below(2) << 16) | (W << 15) | (regs[g.below(10)] << 8) | pp;
        }
        }
    }
    case 16: return 0x202000 | (g.below(2) << 12) | (g.below(16) << 8) | g.below(256);
    case 17: {
        const uint32_t d = g.below(2), r3 = 2 + g.below(6), q3 = 2 + g.below(6);
        switch (g.below(16)) {
        case 0: return 0x014082 | (g.below(64) << 8) | (d << 3) | g.below(2);
        case 1: *nw = 2; *w2 = g.next() & 0xffffff; return (0x0140cb & ~8u) | (d << 3);
        case 2: return 0x0c1e80 | (g.below(2) << 6) | (g.below(32) << 1) | d;
        case 3: return 0x0c1e10 | (g.below(2) << 5) | (r3 << 1) | d;
        case 4: return 0x0c1e40 | (g.below(2) << 5) | (g.below(2) << 4) | (r3 << 1) | d;
        case 5: return 0x0c1e00 | (g.below(2) << 1) | d;
        case 6: return 0x0c1e20 | (r3 << 1) | d;
        case 7: return 0x0c1b80 | (r3 << 1) | d;
        case 8: return 0x0c1b00 | (q3 << 4) | (r3 << 1) | d;
        case 9: return 0x0c1a00 | (g.below(2) << 7) | (g.below(2) << 4) | (r3 << 1) | d;
        case 10: return 0x0100c0 | (g.below(32) << 8) | g.below(64);
        case 11: *nw = 2; *w2 = g.next() & 0xffffff;
            return 0x0141c0 | (g.below(16) << 2) | (1 + g.below(3));
        case 12: return 0x012680 | (g.below(2) << 8) | g.below(128);
        case 13: { const uint32_t ss = g.below(3);
            return 0x012480 | ((ss ? 1u : 0u) << 8) | ((ss == 2 ? 1u : 0u) << 6) | g.below(64); }
        case 14: return 0x020000 | (g.below(16) << 12) | (g.below(2) ? 0x800 | (g.below(8) << 8) | g.below(8)
                                                                   : ((8 + g.below(8)) << 3));
        default: *nw = 2; *w2 = g.below(0x40);
            return 0x0b7080 | (g.below(8) << 8) | (g.below(2) << 6) | (4 + g.below(12));
        }
    }
    case 14: return 0x0c1ff0 | (g.below(8) << 1) | g.below(2);
    case 13: {
        switch (g.below(3)) {
        case 0: return 0x040000 | (g.below(8) << 11) | (g.below(8) << 8) | (g.below(16) << 4) | g.below(16);
        case 1: return 0x044000 | (g.below(4) << 11) | (g.below(8) << 8) | g.below(32);
        default: return (g.below(2) ? 0x0c1d00 : 0x0c1c00) | (g.below(2) << 7) | (g.below(64) << 1) | g.below(2);
        }
    }
    case 12: {
        const uint32_t ee = g.below(3);
        uint32_t v = g.next() & 0xff;
        if (ee == 0 && g.below(4)) v = g.below(2) ? (v & 0x0c) : (v | 0xa3);
        return (g.below(2) ? 0x0000f8 : 0x0000b8) | (v << 8) | ee;
    }
    case 10: case 11: {
        static const uint32_t ops[] = {0, 4, 5, 6, 2};
        const uint32_t op = ops[g.below(5)], d = g.below(2);
        if (g.below(2)) {
            *nw = 2;
            *w2 = g.next() & 0xffffff;
            return 0x0140c0 | (d << 3) | op;
        }
        return 0x014080 | (g.below(64) << 8) | (d << 3) | op;
    }
    }
}

bool fz_equal(const dsp_core_t *a, const dsp_core_t *b, char *why, size_t n)
{
    if (a->pc != b->pc) { snprintf(why, n, "pc %x %x", a->pc, b->pc); return false; }
    for (int i = 0; i < DSP_REG_MAX; i++) {
        if (a->registers[i] != b->registers[i]) {
            snprintf(why, n, "reg %02x: %06x %06x", i, a->registers[i], b->registers[i]);
            return false;
        }
    }
    if (memcmp(a->stack, b->stack, sizeof(a->stack))) { snprintf(why, n, "stack"); return false; }
    if (a->sr_ext != b->sr_ext) { snprintf(why, n, "sr_ext %06x %06x", a->sr_ext, b->sr_ext); return false; }
    for (int i = 0; i < DSP_XRAM_SIZE; i++)
        if (a->xram[i] != b->xram[i]) { snprintf(why, n, "x:%04x %06x %06x", i, a->xram[i], b->xram[i]); return false; }
    for (int i = 0; i < DSP_YRAM_SIZE; i++)
        if (a->yram[i] != b->yram[i]) { snprintf(why, n, "y:%04x %06x %06x", i, a->yram[i], b->yram[i]); return false; }
    for (int i = 0; i < DSP_MIXBUFFER_SIZE; i++)
        if (a->mixbuffer[i] != b->mixbuffer[i]) { snprintf(why, n, "mix:%04x", i); return false; }
    if (a->loop_rep != b->loop_rep || a->pc_on_rep != b->pc_on_rep) { snprintf(why, n, "rep"); return false; }
    if (a->is_idle != b->is_idle) { snprintf(why, n, "idle"); return false; }
    if (a->interrupt_state != b->interrupt_state || a->interrupt_counter != b->interrupt_counter ||
        a->interrupt_pipeline_count != b->interrupt_pipeline_count ||
        memcmp(a->interrupt_is_pending, b->interrupt_is_pending, sizeof(a->interrupt_is_pending))) {
        snprintf(why, n, "interrupts (state %d %d, pending %d %d)", a->interrupt_state, b->interrupt_state,
                 a->interrupt_counter, b->interrupt_counter);
        return false;
    }
    return true;
}

void step_compare(DSPState *ref, DSPState *jit, const dsp_core_t &init)
{
    Rec *r = rec_of(jit);
    ref->core = init;
    jit->core = init;
    jit->core.pram_gen = init.pram_gen + 7;
    ref->save_cycles = jit->save_cycles = 0;
    r->max_block = 1;
    g_step_mode = true;
    r->reset();
    for (int step = 0; step < 200000 && !ref->core.is_idle; step++) {
        const dsp_core_t before = ref->core;
        ref->save_cycles = 0;
        dsp_run_interp(ref, 1);
        jit->save_cycles = 0;
        dsp_rec_run(jit, 1);
        char why[96];
        if (!fz_equal(&ref->core, &jit->core, why, sizeof(why))) {
            nc_log("hakuX-apu", "dsp rec selftest:  step %d at p:%04x %06x %06x (sr %04x a %02x:%06x:%06x b %02x:%06x:%06x"
                   " ssh %04x la %04x lc %04x sp %02x): %s",
                   step, before.pc, before.pram[before.pc & 0xfff], before.pram[(before.pc + 1) & 0xfff],
                   before.registers[DSP_REG_SR], before.registers[DSP_REG_A2], before.registers[DSP_REG_A1],
                   before.registers[DSP_REG_A0], before.registers[DSP_REG_B2], before.registers[DSP_REG_B1],
                   before.registers[DSP_REG_B0], before.registers[DSP_REG_SSH], before.registers[DSP_REG_LA],
                   before.registers[DSP_REG_LC], before.registers[DSP_REG_SP], why);
            break;
        }
    }
    r->max_block = 64;
    g_step_mode = false;
    r->reset();

    for (int mb = 2; mb <= 64; mb *= 2) {
        r->max_block = mb;
        g_exact_budget = true;
        r->reset();
        ref->core = init;
        jit->core = init;
        jit->core.pram_gen = init.pram_gen + 9 + mb;
        bool found = false;
        for (int run = 0; run < 20000 && !ref->core.is_idle && !jit->core.is_idle; run++) {
            const dsp_core_t before = jit->core;
            const uint32_t c0 = jit->core.cycle_count;
            jit->save_cycles = 0;
            dsp_rec_run(jit, 2 * (mb - 1));
            const uint32_t n = jit->core.cycle_count - c0;
            for (uint32_t i = 0; i < n && !ref->core.is_idle; i++) {
                dsp56k_execute_instruction(&ref->core);
                ref->core.cycle_count++;
            }
            char why[96];
            if (!fz_equal(&ref->core, &jit->core, why, sizeof(why))) {
                nc_log("hakuX-apu", "dsp rec selftest:  blocks of %d: run %d from p:%04x (%u words, sr %04x la %04x lc %04x"
                       " sp %02x ssh %04x): %s",
                       mb, run, before.pc, n, before.registers[DSP_REG_SR], before.registers[DSP_REG_LA],
                       before.registers[DSP_REG_LC], before.registers[DSP_REG_SP], before.registers[DSP_REG_SSH], why);
                found = true;
                break;
            }
        }
        if (found) break;
    }
    g_exact_budget = false;
    r->max_block = 64;
    r->reset();
}

struct MTest {
    const char *what;
    uint32_t w, w2;
    uint32_t in[6][2];
    uint32_t out[7][3];
};

enum : uint32_t {
    mX0 = DSP_REG_X0, mX1 = DSP_REG_X1, mY0 = DSP_REG_Y0, mY1 = DSP_REG_Y1,
    mA0 = DSP_REG_A0, mB0 = DSP_REG_B0, mA2 = DSP_REG_A2, mB2 = DSP_REG_B2,
    mA1 = DSP_REG_A1, mB1 = DSP_REG_B1, mR0 = DSP_REG_R0, mR1 = DSP_REG_R0 + 1,
    mR2 = DSP_REG_R0 + 2, mSR = DSP_REG_SR, mPC = 0x2000, mX = 0x1000, mEXT = 0x3000, SM = 0x100000,
    fC = 1, fV = 2, fZ = 4, fN = 8, fU = 0x10, fE = 0x20, fL = 0x40,
    M24 = 0xffffff, M8 = 0xff,
};

const MTest k_mtests[] = {
    {"clb b,a (example)", 0x0c1e02, 0, {{mB2, 0xf8}, {mB1, 0xc54a91}},
     {{mA2, 0, M8}, {mA1, 4, M24}, {mA0, 0, M24}, {mSR, 0, fN | fZ | fV}}},
    {"clb a,b (normf example)", 0x0c1e01, 0, {{mA2, 0x20}},
     {{mB2, 0, M8}, {mB1, 7, M24}, {mB0, 0, M24}}},
    {"normf b1,a (example)", 0x0c1e26, 0, {{mA2, 0x20}, {mB1, 7}},
     {{mA2, 0, M8}, {mA1, 0x400000, M24}, {mA0, 0, M24}, {mSR, 0, fV}}},
    {"normf x0,a (-2: asl 2)", 0x0c1e28, 0, {{mA1, 0x100000}, {mX0, 0xfffffe}},
     {{mA2, 0, M8}, {mA1, 0x400000, M24}, {mSR, 0, fV}}},
    {"lsl #7,a (example)", 0x0c1e8e, 0, {{mA1, 0x98ca91}, {mSR, fC}},
     {{mA1, 0x654880, M24}, {mSR, 0, fC | fV}}},
    {"lsl #0,a", 0x0c1e80, 0, {{mSR, fC}},
     {{mA1, 0, M24}, {mSR, fZ, fC | fZ | fN | fV}}},
    {"lsr x0,b (example)", 0x0c1e39, 0, {{mB1, 0xf07c1f}, {mX0, 3}},
     {{mB1, 0x1e0f83, M24}, {mSR, fC, fC | fN | fV}}},
    {"lsr #4,a", 0x0c1ec8, 0, {{mA1, 0x000018}},
     {{mA1, 1, M24}, {mSR, fC, fC | fN | fZ}}},
    {"merge x0,b (example)", 0x0c1b89, 0, {{mX0, 0x000aa2}, {mB1, 0x000883}},
     {{mB1, 0xaa2883, M24}, {mSR, fN, fN | fZ | fV}}},
    {"extract b1,a,a (example)", 0x0c1a06, 0, {{mB1, 0x00500b}, {mA0, 0x00a800}},
     {{mA2, 0xff, M8}, {mA1, 0xffffff, M24}, {mA0, 0xfffff5, M24}, {mSR, 0, fV | fC}}},
    {"extractu b1,a,a (example)", 0x0c1a86, 0, {{mB1, 0x00700b}, {mA0, 0x03a800}},
     {{mA2, 0, M8}, {mA1, 0, M24}, {mA0, 0x75, M24}}},
    {"insert b1,x0,a (example)", 0x0c1b46, 0, {{mB1, 0x00500a}, {mX0, 0x000012}},
     {{mA2, 0, M8}, {mA1, 0, M24}, {mA0, 0x004800, M24}}},
    {"rol a (c in)", 0x200037, 0, {{mA1, 0x800000}, {mSR, fC}},
     {{mA1, 0x000001, M24}, {mSR, fC, fC | fN | fZ | fV}}},
    {"ror a (c out)", 0x200027, 0, {{mA1, 0x000001}},
     {{mA1, 0, M24}, {mSR, fC | fZ, fC | fN | fZ | fV}}},
    {"ror a (c in)", 0x200027, 0, {{mA1, 0x000002}, {mSR, fC}},
     {{mA1, 0x800001, M24}, {mSR, fN, fC | fN | fZ | fV}}},
    {"maxm a,b (moved)", 0x200015, 0, {{mA2, 0xff}, {mA1, 0xffffff}, {mB0, 0x800000}},
     {{mB2, 0xff, M8}, {mB1, 0xffffff, M24}, {mB0, 0, M24}, {mSR, 0, fC}}},
    {"maxm a,b (kept)", 0x200015, 0, {{mA1, 0x000001}, {mB1, 0x000002}},
     {{mB1, 2, M24}, {mSR, fC, fC}}},
    {"rnd a (overflow)", 0x200011, 0, {{mA2, 0x7f}, {mA1, 0xffffff}, {mA0, 0x800000}},
     {{mA2, 0x80, M8}, {mA1, 0, M24}, {mA0, 0, M24}, {mSR, fV | fL | fN, fV | fL | fN}}},
    {"rnd a (no overflow clears V)", 0x200011, 0, {{mA1, 0x123456}, {mA0, 0x400000}, {mSR, fV}},
     {{mA1, 0x123456, M24}, {mA0, 0, M24}, {mSR, 0, fV}}},
    {"macr x0,x0,a (round overflows)", 0x200083, 0, {{mA2, 0x7f}, {mA1, 0xffffff}, {mA0, 0x800000}},
     {{mA2, 0x80, M8}, {mA1, 0, M24}, {mSR, fV | fL, fV | fL}}},
    {"ifeq add x0,a (true)", 0x202a40, 0, {{mX0, 0x100000}, {mSR, fZ}},
     {{mA1, 0x100000, M24}, {mA2, 0, M8}, {mSR, fZ, 0xff}}},
    {"ifeq.u add x0,a (true)", 0x203a40, 0, {{mX0, 0x100000}, {mSR, fZ}},
     {{mA1, 0x100000, M24}, {mSR, fU, 0xff}}},
    {"ifne add x0,a (false)", 0x202240, 0, {{mX0, 0x100000}, {mSR, fZ}},
     {{mA1, 0, M24}, {mSR, fZ, 0xff}}},
    {"tcc r1,r2", 0x020902, 0, {{mR1, 0x123}, {mA1, 5}, {DSP_REG_B1, 0x77}},
     {{mR2, 0x123, 0xffff}, {mA1, 5, M24}}},
    {"mpy y1,#3,a", 0x0103c0, 0, {{mY1, 0x400000}},
     {{mA2, 0, M8}, {mA1, 0x080000, M24}, {mA0, 0, M24}}},
    {"mac x0,#1,b", 0x0101da, 0, {{mX0, 0x200000}, {mB1, 0x100000}},
     {{mB2, 0, M8}, {mB1, 0x200000, M24}, {mB0, 0, M24}}},
    {"dmacss x0,x0,a", 0x012480, 0, {{mA1, 0x000001}},
     {{mA2, 0, M8}, {mA1, 0, M24}, {mA0, 1, M24}}},
    {"jclr #20,x0 (clear: jumps)", 0x0ac414, 0x40, {{mX0, 0x0fffff}}, {{mPC, 0x40, 0xffff}}},
    {"jclr #20,x0 (set: goes on)", 0x0ac414, 0x40, {{mX0, 0x100000}}, {{mPC, 2, 0xffff}}},
    {"move x:(r0+5),a", 0x0a70ce, 5, {{mR0, 0x10}, {mX | 0x15, 0x123456}},
     {{mA2, 0, M8}, {mA1, 0x123456, M24}, {mA0, 0, M24}, {mPC, 2, 0xffff}}},
    {"norm r0,a (c kept)", 0x01d815, 0, {{mA1, 0x200000}, {mR0, 0x1000}, {mSR, fC | fU}},
     {{mA1, 0x400000, M24}, {mR0, 0x0fff, 0xffff}, {mSR, fC, fC | fV}}},
    {"bclr #3,sr (c kept)", 0x0af943, 0, {{mSR, fC | fN}}, {{mSR, fC, fC | fN}}},
    {"movec x0,sr (s kept)", 0x04c4b9, 0, {{mX0, 0x000081}}, {{mSR, 0x81, 0xff}}},
    {"sm: add x0,a saturates", 0x200040, 0, {{mEXT, SM}, {mA1, 0x600000}, {mX0, 0x400000}},
     {{mA2, 0, M8}, {mA1, 0x7fffff, M24}, {mA0, 0xffffff, M24}, {mSR, fV | fL, fV | fL | fE | fN}}},
    {"sm: add x0,a negative", 0x200040, 0, {{mEXT, SM}, {mA2, 0xff}, {mA1, 0xa00000}, {mX0, 0xc00000}},
     {{mA2, 0xff, M8}, {mA1, 0x800000, M24}, {mA0, 0, M24}, {mSR, fV | fL | fN, fV | fL | fN | fE}}},
    {"sm off: add x0,a doesn't", 0x200040, 0, {{mA1, 0x600000}, {mX0, 0x400000}},
     {{mA2, 0, M8}, {mA1, 0xa00000, M24}, {mSR, fE, fV | fE}}},
    {"sm: bits 55 48 47 alike stay", 0x200040, 0, {{mEXT, SM}, {mA2, 0x7e}}, {{mA2, 0x7e, M8}, {mSR, 0, fV}}},
    {"sm: macr rounds the constant", 0x200083, 0, {{mEXT, SM}, {mA1, 0x700000}, {mX0, 0x400000}},
     {{mA2, 0, M8}, {mA1, 0x7fffff, M24}, {mA0, 0, M24}, {mSR, fV | fL, fV | fL}}},
    {"sm: tfr a,b doesn't", 0x200009, 0, {{mEXT, SM}, {mA1, 0xa00000}}, {{mB2, 0, M8}, {mB1, 0xa00000, M24}}},
    {"sm: cmp x0,a sets V", 0x200045, 0, {{mEXT, SM}, {mA1, 0x700000}, {mX0, 0x900000}},
     {{mA1, 0x700000, M24}, {mSR, fV | fL, fV | fL | fN}}},
    {"movec #$10,sr: sm off", 0x0510b9, 0, {{mEXT, SM}}, {{mEXT, 0, 0xffffff}}},
    {"or #$21,a", 0x016182, 0, {{mA1, 0x800000}},
     {{mA1, 0x800021, M24}, {mSR, fN, fN | fZ | fV}}},
    {"eor #$ffffff,b", 0x0140cb, 0xffffff, {{mB1, 0x0f0f0f}},
     {{mB1, 0xf0f0f0, M24}, {mSR, fN, fN | fZ | fV}}},
};

int manual_tests(DSPState *ref, DSPState *jit)
{
    Rec *r = rec_of(jit);
    int bad = 0;
    for (const MTest &t : k_mtests) {
        dsp56k_reset_cpu(&ref->core);
        dsp_core_t init = ref->core;
        init.read_peripheral = fz_read_periph;
        init.write_peripheral = fz_write_periph;
        init.is_gp = true;
        for (uint32_t i = 0; i < DSP_PRAM_SIZE; i++) init.pram[i] = 0x0a8420;
        init.pram[0] = t.w;
        init.pram[1] = t.w2;
        memset(init.pram_opcache, 0, sizeof(init.pram_opcache));
        memset(init.xram, 0, sizeof(init.xram));
        memset(init.yram, 0, sizeof(init.yram));
        for (const auto &p : t.in) {
            if (!p[0]) break;
            if (p[0] == mEXT) init.sr_ext = p[1];
            else if (p[0] & mX) init.xram[p[0] & 0xfff] = p[1];
            else init.registers[p[0]] = p[1];
        }
        init.is_idle = false;
        init.pram_gen = jit->core.pram_gen + 1;
        for (int side = 0; side < 2; side++) {
            DSPState *s = side ? jit : ref;
            s->core = init;
            s->save_cycles = 0;
            s->dma.control = 0;
            if (side) {
                r->max_block = 1;
                g_step_mode = true;
                r->reset();
                dsp_rec_run(jit, 1);
                r->max_block = 64;
                g_step_mode = false;
                r->reset();
            } else {
                dsp_run_interp(ref, 1);
            }
            for (const auto &o : t.out) {
                if (!o[0]) break;
                const uint32_t got = o[0] == mPC ? s->core.pc :
                                     o[0] == mEXT ? s->core.sr_ext : s->core.registers[o[0]];
                if ((got & o[2]) != o[1]) {
                    nc_log("hakuX-apu", "dsp manual test %s: %s gives reg %02x = %06x (mask %06x), manual %06x",
                           t.what, side ? "recompiler" : "interpreter", o[0], got & o[2], o[2], o[1]);
                    bad++;
                }
            }
        }
    }
    nc_log("hakuX-apu", "dsp manual tests: %d, %d checks failed",
           (int)(sizeof(k_mtests) / sizeof(k_mtests[0])), bad);
    return bad;
}

} // namespace

extern "C" int dsp_rec_selftest(int programs, uint32_t seed)
{
    DSPState *ref = dsp_init(nullptr, fz_scratch, fz_fifo);
    DSPState *jit = dsp_init(nullptr, fz_scratch, fz_fifo);
    if (!rec_of(jit)) {
        dsp_destroy(ref);
        dsp_destroy(jit);
        return -1;
    }
    int bad = manual_tests(ref, jit);
    Rng g{0x9e3779b97f4a7c15ull ^ seed};
    int ran = 0, capped = 0;
    for (int prog = 0; prog < programs; prog++) {
        dsp_core_t init;
        dsp56k_reset_cpu(&ref->core);
        init = ref->core;
        init.read_peripheral = fz_read_periph;
        init.write_peripheral = fz_write_periph;
        init.is_gp = true;
        const uint32_t len = 8 + g.below(48);
        for (uint32_t i = 0; i < DSP_PRAM_SIZE; i++) init.pram[i] = 0x0a8420;
        for (uint32_t pc = 0; pc < len;) {
            uint32_t w2;
            int nw;
            const uint32_t w = fz_word(g, pc, len, &w2, &nw);
            init.pram[pc] = w;
            if (nw == 2 && pc + 1 < len) init.pram[pc + 1] = w2;
            pc += nw;
        }
        memset(init.pram_opcache, 0, sizeof(init.pram_opcache));
        for (int i = 4; i < 0x10; i++) init.registers[i] = g.next() & 0xffffff;
        init.registers[DSP_REG_A2] &= 0xff;
        init.registers[DSP_REG_B2] &= 0xff;
        if (g.below(4) == 0) init.registers[DSP_REG_A2] = g.below(2) ? 0 : 0xff;
        if (g.below(4) == 0) init.registers[DSP_REG_B2] = g.below(2) ? 0 : 0xff;
        for (int i = 0; i < 8; i++) {
            init.registers[DSP_REG_R0 + i] = g.below(3) ? g.below(0x900) :
                                             (g.below(2) ? 0xbf0 + g.below(0x420) : (g.next() & 0xffff));
            init.registers[DSP_REG_N0 + i] = g.below(2) ? g.below(8) : (g.next() & 0xffff);
            const uint32_t m = g.below(8);
            init.registers[DSP_REG_M0 + i] = m < 5 ? 0xffff : (m == 5 ? g.below(64) : (m == 6 ? 0 : (g.next() & 0xffff)));
        }
        init.registers[DSP_REG_SR] = g.next() & 0x7f;
        init.sr_ext = g.below(2) ? 0x100000 : 0;
        if (g.below(2)) init.registers[DSP_REG_SR] |= g.below(4) << DSP_SR_S0;
        for (int i = 0; i < DSP_XRAM_SIZE; i++) init.xram[i] = g.next() & 0xffffff;
        for (int i = 0; i < DSP_YRAM_SIZE; i++) init.yram[i] = g.next() & 0xffffff;
        for (int i = 0; i < DSP_MIXBUFFER_SIZE; i++) init.mixbuffer[i] = g.next() & 0xffffff;
        init.is_idle = false;
        init.pram_gen = jit->core.pram_gen + 1;

        ref->core = init;
        jit->core = init;
        ref->dma.control = jit->dma.control = 0;
        ref->save_cycles = jit->save_cycles = 0;
        g_fz_hash = 0;
        dsp_run_interp(ref, 40000);
        const uint32_t h_ref = g_fz_hash;
        if (!ref->core.is_idle) {
            capped++;
            continue;
        }
        g_fz_hash = 0;
        dsp_rec_run(jit, 40000);
        const uint32_t h_jit = g_fz_hash;
        ran++;
        char why[96];
        bool same = fz_equal(&ref->core, &jit->core, why, sizeof(why));
        if (same && h_ref != h_jit) {
            snprintf(why, sizeof(why), "peripheral writes");
            same = false;
        }
        if (!same) {
            if (bad < 12) {
                step_compare(ref, jit, init);
                nc_log("hakuX-apu", "dsp rec selftest: program %d differs: %s", prog, why);
                char line[400];
                size_t o = 0;
                for (uint32_t pc = 0; pc < len && o < sizeof(line) - 8; pc++) {
                    o += snprintf(line + o, sizeof(line) - o, " %06x", init.pram[pc]);
                }
                nc_log("hakuX-apu", "dsp rec selftest:  P:%s", line);
                nc_log("hakuX-apu", "dsp rec selftest:  sr %04x m0-7 %04x %04x %04x %04x %04x %04x %04x %04x",
                       init.registers[DSP_REG_SR], init.registers[DSP_REG_M0], init.registers[DSP_REG_M1],
                       init.registers[DSP_REG_M2], init.registers[DSP_REG_M3], init.registers[DSP_REG_M4],
                       init.registers[DSP_REG_M5], init.registers[DSP_REG_M6], init.registers[DSP_REG_M7]);
            }
            bad++;
        }
    }
    nc_log("hakuX-apu", "dsp rec selftest: %d programs compared, %d differ (%d past cap)", ran, bad, capped);
    dsp_rec_destroy(jit);
    dsp_destroy(ref);
    dsp_destroy(jit);
    return bad;
}

#else /* !__aarch64__ */

#include "dsp_rec.h"

extern "C" {
bool dsp_rec_run(DSPState *, int) { return false; }
bool dsp_rec_available(DSPState *) { return false; }
void dsp_rec_destroy(DSPState *) {}
void dsp_rec_frame_stats(DSPState *) {}
int dsp_rec_selftest(int, uint32_t) { return -1; }
}

#endif
