/*
 * hakuX native core — minimal self-contained ARM64 (AArch64) instruction emitter
 * for the MCPX GP DSP56300 JIT recompiler (dsp_rec_arm64.cpp).
 *
 * All instructions are 32-bit little-endian words (ARMv8-A A64 encoding).
 * Never touches x18 (reserved platform register on Darwin/macOS arm64).
 */
#ifndef DSP_ARM64ASM_H
#define DSP_ARM64ASM_H

#include <cstdint>
#include <cstddef>
#include <cstring>

namespace a64 {

/* AArch64 general-purpose register indices (0..30, 31 = SP or ZR) */
using Reg = uint32_t;
constexpr Reg X0  = 0,  X1  = 1,  X2  = 2,  X3  = 3;
constexpr Reg X4  = 4,  X5  = 5,  X6  = 6,  X7  = 7;
constexpr Reg X8  = 8,  X9  = 9,  X10 = 10, X11 = 11;
constexpr Reg X12 = 12, X13 = 13, X14 = 14, X15 = 15;
constexpr Reg X16 = 16, X17 = 17; /* X18 reserved on Apple Silicon */
constexpr Reg X19 = 19, X20 = 20, X21 = 21, X22 = 22;
constexpr Reg X23 = 23, X24 = 24, X25 = 25, X26 = 26;
constexpr Reg X27 = 27, X28 = 28, X29 = 29, X30 = 30;
constexpr Reg SP  = 31, ZR  = 31;
constexpr Reg REG_NONE = 32;

/* AArch64 condition codes */
enum Cond : uint32_t {
    EQ = 0x0, NE = 0x1,
    CS = 0x2, HS = 0x2, /* carry set / unsigned >= */
    CC = 0x3, LO = 0x3, /* carry clear / unsigned < */
    MI = 0x4, PL = 0x5, /* minus (N=1) / plus (N=0) */
    VS = 0x6, VC = 0x7, /* overflow set / clear */
    HI = 0x8, LS = 0x9, /* unsigned > / <= */
    GE = 0xA, LT = 0xB, /* signed >= / < */
    GT = 0xC, LE = 0xD, /* signed > / <= */
    AL = 0xE,
};

/* Shift types for shifted-register data processing */
enum Shift : uint32_t {
    SH_LSL = 0,
    SH_LSR = 1,
    SH_ASR = 2,
};

/* Encode an AArch64 logical bitmask immediate (AND/ORR/EOR/TST imm).
 * Returns false if imm cannot be represented as a repeating rotated run of 1s. */
inline bool encode_bitmask(bool sf, uint64_t imm, uint32_t &out_N, uint32_t &out_immr, uint32_t &out_imms)
{
    const uint32_t width = sf ? 64u : 32u;
    if (!sf) imm &= 0xffffffffULL;
    if (imm == 0 || (sf ? (imm == ~0ULL) : (imm == 0xffffffffULL))) return false;

    /* Find smallest repeating element size esize in {2, 4, 8, 16, 32, 64} */
    uint32_t esize = width;
    while (esize > 2) {
        const uint32_t half = esize / 2;
        const uint64_t mask = (1ULL << half) - 1;
        if ((imm & mask) == ((imm >> half) & mask)) {
            esize = half;
            imm &= mask;
        } else {
            break;
        }
    }
    const uint64_t emask = (esize == 64) ? ~0ULL : ((1ULL << esize) - 1);
    imm &= emask;
    if (imm == 0 || imm == emask) return false;

    /* Rotate right until bit 0 is 1 and bit (esize-1) is 0 (single contiguous run) */
    uint32_t rot = 0;
    uint64_t v = imm;
    while ((v & 1ULL) == 0 || ((v >> (esize - 1)) & 1ULL) != 0) {
        v = ((v >> 1) | ((v & 1ULL) << (esize - 1))) & emask;
        if (++rot >= esize) return false;
    }

    /* Count trailing ones; verify remaining bits are all zero */
    uint32_t ones = 0;
    uint64_t t = v;
    while (t & 1ULL) {
        ones++;
        t >>= 1;
    }
    if (t != 0) return false;

    /* To get imm from canonical run of `ones` at LSB, rotate right by (esize - rot) % esize */
    out_N = (esize == 64) ? 1u : 0u;
    out_immr = (esize - rot) & (esize - 1);
    out_imms = ((~(esize * 2 - 1)) & 0x3fu) | (ones - 1);
    return true;
}

/* Patch an already-emitted branch instruction at `site` to target `dst`.
 * Supports B, BL, B.cond, CBZ/CBNZ, TBZ/TBNZ. Returns false if out of range. */
inline bool patch_branch(uint8_t *site, const void *dst)
{
    const intptr_t disp = (const uint8_t *)dst - site;
    if (disp & 3) return false;
    const int64_t off = disp >> 2;
    uint32_t ins;
    memcpy(&ins, site, 4);

    if ((ins & 0x7c000000u) == 0x14000000u) {
        /* B / BL: signed 26-bit word offset */
        if (off < -(1LL << 25) || off >= (1LL << 25)) return false;
        ins = (ins & 0xfc000000u) | ((uint32_t)off & 0x03ffffffu);
    } else if ((ins & 0xff000010u) == 0x54000000u || (ins & 0x7e000000u) == 0x34000000u) {
        /* B.cond or CBZ/CBNZ: signed 19-bit word offset in bits [23:5] */
        if (off < -(1LL << 18) || off >= (1LL << 18)) return false;
        ins = (ins & 0xff00001fu) | (((uint32_t)off & 0x7ffffu) << 5);
    } else if ((ins & 0x7e000000u) == 0x36000000u) {
        /* TBZ / TBNZ: signed 14-bit word offset in bits [18:5] */
        if (off < -(1LL << 13) || off >= (1LL << 13)) return false;
        ins = (ins & 0xfff8001fu) | (((uint32_t)off & 0x3fffu) << 5);
    } else {
        return false;
    }
    memcpy(site, &ins, 4);
    return true;
}

struct Asm {
    uint8_t *p = nullptr;
    uint8_t *end = nullptr;
    bool failed = false;

    Asm(uint8_t *at, uint8_t *lim) : p(at), end(lim) {}

    void emit(uint32_t ins)
    {
        if (p + 4 > end) {
            failed = true;
            return;
        }
        memcpy(p, &ins, 4);
        p += 4;
    }

    /* --- Moves / Immediates --- */
    void movz(bool sf, Reg rd, uint16_t imm16, uint32_t shift = 0)
    {
        const uint32_t hw = (shift >> 4) & 3u;
        emit((sf ? 0x80000000u : 0u) | 0x52800000u | (hw << 21) | ((uint32_t)imm16 << 5) | (rd & 31u));
    }
    void movn(bool sf, Reg rd, uint16_t imm16, uint32_t shift = 0)
    {
        const uint32_t hw = (shift >> 4) & 3u;
        emit((sf ? 0x80000000u : 0u) | 0x12800000u | (hw << 21) | ((uint32_t)imm16 << 5) | (rd & 31u));
    }
    void movk(bool sf, Reg rd, uint16_t imm16, uint32_t shift = 0)
    {
        const uint32_t hw = (shift >> 4) & 3u;
        emit((sf ? 0x80000000u : 0u) | 0x72800000u | (hw << 21) | ((uint32_t)imm16 << 5) | (rd & 31u));
    }

    void mov_imm32(Reg rd, uint32_t v)
    {
        const uint16_t lo = (uint16_t)(v & 0xffffu);
        const uint16_t hi = (uint16_t)(v >> 16);
        if (hi == 0) {
            movz(false, rd, lo, 0);
        } else if (hi == 0xffffu) {
            movn(false, rd, (uint16_t)~lo, 0);
        } else if (lo == 0) {
            movz(false, rd, hi, 16);
        } else {
            movz(false, rd, lo, 0);
            movk(false, rd, hi, 16);
        }
    }

    void mov_imm64(Reg rd, uint64_t v)
    {
        if (v <= 0xffffffffULL) {
            mov_imm32(rd, (uint32_t)v);
            return;
        }
        /* Try logical immediate ORR rd, xzr, #imm in 1 instruction */
        uint32_t N, immr, imms;
        if (encode_bitmask(true, v, N, immr, imms)) {
            emit(0xb2000000u | (N << 22) | (immr << 16) | (imms << 10) | (ZR << 5) | (rd & 31u));
            return;
        }
        uint16_t h[4] = {
            (uint16_t)(v & 0xffffu), (uint16_t)((v >> 16) & 0xffffu),
            (uint16_t)((v >> 32) & 0xffffu), (uint16_t)((v >> 48) & 0xffffu)
        };
        int n0 = 0, nf = 0;
        for (int i = 0; i < 4; i++) {
            if (h[i] == 0) n0++;
            if (h[i] == 0xffffu) nf++;
        }
        bool first = true;
        if (nf > n0) {
            for (int i = 0; i < 4; i++) {
                if (h[i] == 0xffffu) continue;
                if (first) { movn(true, rd, (uint16_t)~h[i], (uint32_t)(i * 16)); first = false; }
                else movk(true, rd, h[i], (uint32_t)(i * 16));
            }
            if (first) movn(true, rd, 0, 0);
        } else {
            for (int i = 0; i < 4; i++) {
                if (h[i] == 0) continue;
                if (first) { movz(true, rd, h[i], (uint32_t)(i * 16)); first = false; }
                else movk(true, rd, h[i], (uint32_t)(i * 16));
            }
            if (first) movz(true, rd, 0, 0);
        }
    }

    /* --- Register-to-register MOV (does NOT support SP; use add_imm(.., 0) for SP) --- */
    void mov(bool sf, Reg rd, Reg rm)
    {
        orr_reg(sf, rd, ZR, rm);
    }

    /* --- Add / Sub Immediate --- */
    void add_imm(bool sf, Reg rd, Reg rn, uint32_t imm12, bool lsl12 = false)
    {
        emit((sf ? 0x80000000u : 0u) | 0x11000000u | (lsl12 ? (1u << 22) : 0u) |
             ((imm12 & 0xfffu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void adds_imm(bool sf, Reg rd, Reg rn, uint32_t imm12, bool lsl12 = false)
    {
        emit((sf ? 0x80000000u : 0u) | 0x31000000u | (lsl12 ? (1u << 22) : 0u) |
             ((imm12 & 0xfffu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void sub_imm(bool sf, Reg rd, Reg rn, uint32_t imm12, bool lsl12 = false)
    {
        emit((sf ? 0x80000000u : 0u) | 0x51000000u | (lsl12 ? (1u << 22) : 0u) |
             ((imm12 & 0xfffu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void subs_imm(bool sf, Reg rd, Reg rn, uint32_t imm12, bool lsl12 = false)
    {
        emit((sf ? 0x80000000u : 0u) | 0x71000000u | (lsl12 ? (1u << 22) : 0u) |
             ((imm12 & 0xfffu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void cmp_imm(bool sf, Reg rn, uint32_t imm12) { subs_imm(sf, ZR, rn, imm12); }
    void cmn_imm(bool sf, Reg rn, uint32_t imm12) { adds_imm(sf, ZR, rn, imm12); }

    /* Arbitrary signed/unsigned offset add: rd = rn + off (uses tmp if off doesn't fit in 12 bits) */
    void add_any(bool sf, Reg rd, Reg rn, int32_t off, Reg tmp = X16)
    {
        if (off == 0) {
            if (rd != rn) {
                if (rd == SP || rn == SP) add_imm(sf, rd, rn, 0);
                else mov(sf, rd, rn);
            }
            return;
        }
        if (off > 0 && off < 4096) { add_imm(sf, rd, rn, (uint32_t)off); return; }
        if (off < 0 && -off < 4096) { sub_imm(sf, rd, rn, (uint32_t)(-off)); return; }
        if (off > 0 && (off & 0xfff) == 0 && (off >> 12) < 4096) {
            add_imm(sf, rd, rn, (uint32_t)(off >> 12), true);
            return;
        }
        if (off < 0 && ((-off) & 0xfff) == 0 && ((-off) >> 12) < 4096) {
            sub_imm(sf, rd, rn, (uint32_t)((-off) >> 12), true);
            return;
        }
        if (off > 0 && off < (1 << 24)) {
            add_imm(sf, rd, rn, (uint32_t)(off >> 12), true);
            add_imm(sf, rd, rd, (uint32_t)(off & 0xfff));
            return;
        }
        if (off < 0 && -off < (1 << 24)) {
            const uint32_t u = (uint32_t)(-off);
            sub_imm(sf, rd, rn, u >> 12, true);
            sub_imm(sf, rd, rd, u & 0xfff);
            return;
        }
        if (sf) mov_imm64(tmp, (uint64_t)(int64_t)off);
        else mov_imm32(tmp, (uint32_t)off);
        add_reg(sf, rd, rn, tmp);
    }

    /* --- Add / Sub Shifted Register --- */
    void add_reg(bool sf, Reg rd, Reg rn, Reg rm, Shift sh = SH_LSL, uint32_t amt = 0)
    {
        emit((sf ? 0x80000000u : 0u) | 0x0b000000u | ((uint32_t)sh << 22) |
             ((rm & 31u) << 16) | ((amt & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void adds_reg(bool sf, Reg rd, Reg rn, Reg rm, Shift sh = SH_LSL, uint32_t amt = 0)
    {
        emit((sf ? 0x80000000u : 0u) | 0x2b000000u | ((uint32_t)sh << 22) |
             ((rm & 31u) << 16) | ((amt & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void sub_reg(bool sf, Reg rd, Reg rn, Reg rm, Shift sh = SH_LSL, uint32_t amt = 0)
    {
        emit((sf ? 0x80000000u : 0u) | 0x4b000000u | ((uint32_t)sh << 22) |
             ((rm & 31u) << 16) | ((amt & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void subs_reg(bool sf, Reg rd, Reg rn, Reg rm, Shift sh = SH_LSL, uint32_t amt = 0)
    {
        emit((sf ? 0x80000000u : 0u) | 0x6b000000u | ((uint32_t)sh << 22) |
             ((rm & 31u) << 16) | ((amt & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void cmp_reg(bool sf, Reg rn, Reg rm) { subs_reg(sf, ZR, rn, rm); }
    void neg(bool sf, Reg rd, Reg rm) { sub_reg(sf, rd, ZR, rm); }
    void negs(bool sf, Reg rd, Reg rm) { subs_reg(sf, rd, ZR, rm); }

    /* --- Logical Shifted Register --- */
    void and_reg(bool sf, Reg rd, Reg rn, Reg rm, Shift sh = SH_LSL, uint32_t amt = 0)
    {
        emit((sf ? 0x80000000u : 0u) | 0x0a000000u | ((uint32_t)sh << 22) |
             ((rm & 31u) << 16) | ((amt & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void bic_reg(bool sf, Reg rd, Reg rn, Reg rm, Shift sh = SH_LSL, uint32_t amt = 0)
    {
        emit((sf ? 0x80000000u : 0u) | 0x0a200000u | ((uint32_t)sh << 22) |
             ((rm & 31u) << 16) | ((amt & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void orr_reg(bool sf, Reg rd, Reg rn, Reg rm, Shift sh = SH_LSL, uint32_t amt = 0)
    {
        emit((sf ? 0x80000000u : 0u) | 0x2a000000u | ((uint32_t)sh << 22) |
             ((rm & 31u) << 16) | ((amt & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void orn_reg(bool sf, Reg rd, Reg rn, Reg rm, Shift sh = SH_LSL, uint32_t amt = 0)
    {
        emit((sf ? 0x80000000u : 0u) | 0x2a200000u | ((uint32_t)sh << 22) |
             ((rm & 31u) << 16) | ((amt & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void eor_reg(bool sf, Reg rd, Reg rn, Reg rm, Shift sh = SH_LSL, uint32_t amt = 0)
    {
        emit((sf ? 0x80000000u : 0u) | 0x4a000000u | ((uint32_t)sh << 22) |
             ((rm & 31u) << 16) | ((amt & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void ands_reg(bool sf, Reg rd, Reg rn, Reg rm, Shift sh = SH_LSL, uint32_t amt = 0)
    {
        emit((sf ? 0x80000000u : 0u) | 0x6a000000u | ((uint32_t)sh << 22) |
             ((rm & 31u) << 16) | ((amt & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void mvn(bool sf, Reg rd, Reg rm) { orn_reg(sf, rd, ZR, rm); }
    void tst_reg(bool sf, Reg rn, Reg rm) { ands_reg(sf, ZR, rn, rm); }

    /* --- Logical Immediates (auto-fallback to mov_imm + reg op if non-bitmask) --- */
    void and_imm(bool sf, Reg rd, Reg rn, uint64_t imm, Reg tmp = X16)
    {
        uint32_t N, immr, imms;
        if (encode_bitmask(sf, imm, N, immr, imms)) {
            emit((sf ? 0x80000000u : 0u) | 0x12000000u | (N << 22) | (immr << 16) |
                 (imms << 10) | ((rn & 31u) << 5) | (rd & 31u));
            return;
        }
        if (sf) mov_imm64(tmp, imm); else mov_imm32(tmp, (uint32_t)imm);
        and_reg(sf, rd, rn, tmp);
    }
    void orr_imm(bool sf, Reg rd, Reg rn, uint64_t imm, Reg tmp = X16)
    {
        uint32_t N, immr, imms;
        if (encode_bitmask(sf, imm, N, immr, imms)) {
            emit((sf ? 0x80000000u : 0u) | 0x32000000u | (N << 22) | (immr << 16) |
                 (imms << 10) | ((rn & 31u) << 5) | (rd & 31u));
            return;
        }
        if (sf) mov_imm64(tmp, imm); else mov_imm32(tmp, (uint32_t)imm);
        orr_reg(sf, rd, rn, tmp);
    }
    void eor_imm(bool sf, Reg rd, Reg rn, uint64_t imm, Reg tmp = X16)
    {
        uint32_t N, immr, imms;
        if (encode_bitmask(sf, imm, N, immr, imms)) {
            emit((sf ? 0x80000000u : 0u) | 0x52000000u | (N << 22) | (immr << 16) |
                 (imms << 10) | ((rn & 31u) << 5) | (rd & 31u));
            return;
        }
        if (sf) mov_imm64(tmp, imm); else mov_imm32(tmp, (uint32_t)imm);
        eor_reg(sf, rd, rn, tmp);
    }
    void tst_imm(bool sf, Reg rn, uint64_t imm, Reg tmp = X16)
    {
        uint32_t N, immr, imms;
        if (encode_bitmask(sf, imm, N, immr, imms)) {
            emit((sf ? 0x80000000u : 0u) | 0x72000000u | (N << 22) | (immr << 16) |
                 (imms << 10) | ((rn & 31u) << 5) | ZR);
            return;
        }
        if (sf) mov_imm64(tmp, imm); else mov_imm32(tmp, (uint32_t)imm);
        tst_reg(sf, rn, tmp);
    }

    /* --- Bitfield (SBFM / BFM / UBFM) --- */
    void sbfm(bool sf, Reg rd, Reg rn, uint32_t immr, uint32_t imms)
    {
        const uint32_t N = sf ? 1u : 0u;
        emit((sf ? 0x80000000u : 0u) | 0x13000000u | (N << 22) | ((immr & 0x3fu) << 16) |
             ((imms & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void bfm(bool sf, Reg rd, Reg rn, uint32_t immr, uint32_t imms)
    {
        const uint32_t N = sf ? 1u : 0u;
        emit((sf ? 0x80000000u : 0u) | 0x33000000u | (N << 22) | ((immr & 0x3fu) << 16) |
             ((imms & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void ubfm(bool sf, Reg rd, Reg rn, uint32_t immr, uint32_t imms)
    {
        const uint32_t N = sf ? 1u : 0u;
        emit((sf ? 0x80000000u : 0u) | 0x53000000u | (N << 22) | ((immr & 0x3fu) << 16) |
             ((imms & 0x3fu) << 10) | ((rn & 31u) << 5) | (rd & 31u));
    }

    void lsl_imm(bool sf, Reg rd, Reg rn, uint32_t shift)
    {
        const uint32_t w = sf ? 64u : 32u;
        if (shift == 0) { if (rd != rn || !sf) mov(sf, rd, rn); return; }
        ubfm(sf, rd, rn, (w - shift) & (w - 1), w - 1 - shift);
    }
    void lsr_imm(bool sf, Reg rd, Reg rn, uint32_t shift)
    {
        const uint32_t w = sf ? 64u : 32u;
        if (shift == 0) { if (rd != rn || !sf) mov(sf, rd, rn); return; }
        ubfm(sf, rd, rn, shift, w - 1);
    }
    void asr_imm(bool sf, Reg rd, Reg rn, uint32_t shift)
    {
        const uint32_t w = sf ? 64u : 32u;
        if (shift == 0) { if (rd != rn || !sf) mov(sf, rd, rn); return; }
        sbfm(sf, rd, rn, shift, w - 1);
    }
    void ubfx(bool sf, Reg rd, Reg rn, uint32_t lsb, uint32_t width)
    {
        ubfm(sf, rd, rn, lsb, lsb + width - 1);
    }
    void sbfx(bool sf, Reg rd, Reg rn, uint32_t lsb, uint32_t width)
    {
        sbfm(sf, rd, rn, lsb, lsb + width - 1);
    }
    void sbfiz(bool sf, Reg rd, Reg rn, uint32_t lsb, uint32_t width)
    {
        const uint32_t w = sf ? 64u : 32u;
        sbfm(sf, rd, rn, (w - lsb) & (w - 1), width - 1);
    }
    void bfi(bool sf, Reg rd, Reg rn, uint32_t lsb, uint32_t width)
    {
        const uint32_t w = sf ? 64u : 32u;
        bfm(sf, rd, rn, (w - lsb) & (w - 1), width - 1);
    }
    void bfc(bool sf, Reg rd, uint32_t lsb, uint32_t width)
    {
        bfi(sf, rd, ZR, lsb, width);
    }
    void uxth(Reg rd, Reg rn) { ubfm(false, rd, rn, 0, 15); }
    void uxtb(Reg rd, Reg rn) { ubfm(false, rd, rn, 0, 7); }
    void sxtw(Reg rd, Reg rn) { sbfm(true, rd, rn, 0, 31); }

    /* --- Multiply --- */
    void mul(bool sf, Reg rd, Reg rn, Reg rm)
    {
        emit((sf ? 0x80000000u : 0u) | 0x1b007c00u | ((rm & 31u) << 16) | ((rn & 31u) << 5) | (rd & 31u));
    }

    /* --- Conditional Select --- */
    void csel(bool sf, Reg rd, Reg rn, Reg rm, Cond cc)
    {
        emit((sf ? 0x80000000u : 0u) | 0x1a800000u | ((rm & 31u) << 16) |
             (((uint32_t)cc & 0xfu) << 12) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void csinc(bool sf, Reg rd, Reg rn, Reg rm, Cond cc)
    {
        emit((sf ? 0x80000000u : 0u) | 0x1a800400u | ((rm & 31u) << 16) |
             (((uint32_t)cc & 0xfu) << 12) | ((rn & 31u) << 5) | (rd & 31u));
    }
    void cset(bool sf, Reg rd, Cond cc)
    {
        csinc(sf, rd, ZR, ZR, (Cond)((uint32_t)cc ^ 1u));
    }

    /* --- Loads / Stores (unsigned scaled immediate) --- */
    void ldr32(Reg rt, Reg rn, uint32_t byte_off = 0)
    {
        if ((byte_off & 3u) || (byte_off >> 2) >= 4096u) { failed = true; return; }
        emit(0xb9400000u | ((byte_off >> 2) << 10) | ((rn & 31u) << 5) | (rt & 31u));
    }
    void str32(Reg rt, Reg rn, uint32_t byte_off = 0)
    {
        if ((byte_off & 3u) || (byte_off >> 2) >= 4096u) { failed = true; return; }
        emit(0xb9000000u | ((byte_off >> 2) << 10) | ((rn & 31u) << 5) | (rt & 31u));
    }
    void ldr64(Reg rt, Reg rn, uint32_t byte_off = 0)
    {
        if ((byte_off & 7u) || (byte_off >> 3) >= 4096u) { failed = true; return; }
        emit(0xf9400000u | ((byte_off >> 3) << 10) | ((rn & 31u) << 5) | (rt & 31u));
    }
    void str64(Reg rt, Reg rn, uint32_t byte_off = 0)
    {
        if ((byte_off & 7u) || (byte_off >> 3) >= 4096u) { failed = true; return; }
        emit(0xf9000000u | ((byte_off >> 3) << 10) | ((rn & 31u) << 5) | (rt & 31u));
    }
    void ldrh(Reg rt, Reg rn, uint32_t byte_off = 0)
    {
        if ((byte_off & 1u) || (byte_off >> 1) >= 4096u) { failed = true; return; }
        emit(0x79400000u | ((byte_off >> 1) << 10) | ((rn & 31u) << 5) | (rt & 31u));
    }
    void ldrb(Reg rt, Reg rn, uint32_t byte_off = 0)
    {
        if (byte_off >= 4096u) { failed = true; return; }
        emit(0x39400000u | (byte_off << 10) | ((rn & 31u) << 5) | (rt & 31u));
    }

    /* Register-indexed load/store:
     * ldr32_uxtw2: Wt = *(uint32_t *)(Xn + ((uint64_t)Wm << 2))
     * str32_uxtw2: *(uint32_t *)(Xn + ((uint64_t)Wm << 2)) = Wt
     * ldrb_reg:    Wt = *(uint8_t  *)(Xn + Xm) */
    void ldr32_uxtw2(Reg rt, Reg rn, Reg rm)
    {
        emit(0xb8605800u | ((rm & 31u) << 16) | ((rn & 31u) << 5) | (rt & 31u));
    }
    void str32_uxtw2(Reg rt, Reg rn, Reg rm)
    {
        emit(0xb8205800u | ((rm & 31u) << 16) | ((rn & 31u) << 5) | (rt & 31u));
    }
    void ldrb_reg(Reg rt, Reg rn, Reg rm)
    {
        emit(0x38606800u | ((rm & 31u) << 16) | ((rn & 31u) << 5) | (rt & 31u));
    }

    /* Pair load/store (64-bit) for prologue / epilogue */
    void stp64(Reg rt1, Reg rt2, Reg rn, int32_t byte_off)
    {
        const int32_t imm7 = byte_off >> 3;
        if ((byte_off & 7) || imm7 < -64 || imm7 > 63) { failed = true; return; }
        emit(0xa9000000u | (((uint32_t)imm7 & 0x7fu) << 15) | ((rt2 & 31u) << 10) | ((rn & 31u) << 5) | (rt1 & 31u));
    }
    void stp64_pre(Reg rt1, Reg rt2, Reg rn, int32_t byte_off)
    {
        const int32_t imm7 = byte_off >> 3;
        if ((byte_off & 7) || imm7 < -64 || imm7 > 63) { failed = true; return; }
        emit(0xa9800000u | (((uint32_t)imm7 & 0x7fu) << 15) | ((rt2 & 31u) << 10) | ((rn & 31u) << 5) | (rt1 & 31u));
    }
    void ldp64(Reg rt1, Reg rt2, Reg rn, int32_t byte_off)
    {
        const int32_t imm7 = byte_off >> 3;
        if ((byte_off & 7) || imm7 < -64 || imm7 > 63) { failed = true; return; }
        emit(0xa9400000u | (((uint32_t)imm7 & 0x7fu) << 15) | ((rt2 & 31u) << 10) | ((rn & 31u) << 5) | (rt1 & 31u));
    }
    void ldp64_post(Reg rt1, Reg rt2, Reg rn, int32_t byte_off)
    {
        const int32_t imm7 = byte_off >> 3;
        if ((byte_off & 7) || imm7 < -64 || imm7 > 63) { failed = true; return; }
        emit(0xa8c00000u | (((uint32_t)imm7 & 0x7fu) << 15) | ((rt2 & 31u) << 10) | ((rn & 31u) << 5) | (rt1 & 31u));
    }

    /* --- Branches --- */
    uint8_t *b(const void *dst = nullptr)
    {
        uint8_t *site = p;
        emit(0x14000000u);
        if (dst && !failed && !patch_branch(site, dst)) failed = true;
        return site;
    }
    uint8_t *b_cond(Cond cc, const void *dst = nullptr)
    {
        uint8_t *site = p;
        emit(0x54000000u | ((uint32_t)cc & 0xfu));
        if (dst && !failed && !patch_branch(site, dst)) failed = true;
        return site;
    }
    uint8_t *cbz(bool sf, Reg rt, const void *dst = nullptr)
    {
        uint8_t *site = p;
        emit((sf ? 0x80000000u : 0u) | 0x34000000u | (rt & 31u));
        if (dst && !failed && !patch_branch(site, dst)) failed = true;
        return site;
    }
    uint8_t *cbnz(bool sf, Reg rt, const void *dst = nullptr)
    {
        uint8_t *site = p;
        emit((sf ? 0x80000000u : 0u) | 0x35000000u | (rt & 31u));
        if (dst && !failed && !patch_branch(site, dst)) failed = true;
        return site;
    }
    uint8_t *tbz(Reg rt, uint32_t bit, const void *dst = nullptr)
    {
        uint8_t *site = p;
        emit(((bit >> 5) << 31) | 0x36000000u | ((bit & 0x1fu) << 19) | (rt & 31u));
        if (dst && !failed && !patch_branch(site, dst)) failed = true;
        return site;
    }
    uint8_t *tbnz(Reg rt, uint32_t bit, const void *dst = nullptr)
    {
        uint8_t *site = p;
        emit(((bit >> 5) << 31) | 0x37000000u | ((bit & 0x1fu) << 19) | (rt & 31u));
        if (dst && !failed && !patch_branch(site, dst)) failed = true;
        return site;
    }
    void br(Reg rn)  { emit(0xd61f0000u | ((rn & 31u) << 5)); }
    void blr(Reg rn) { emit(0xd63f0000u | ((rn & 31u) << 5)); }
    void ret()       { emit(0xd65f03c0u); }
};

} // namespace a64

#endif /* DSP_ARM64ASM_H */
