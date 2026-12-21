/*
 * hakuX HLE GPU — frame generation (vk/framegen/): Lossless Scaling's
 * interpolation (LSFG 3.1 or 4) run on the HLE GPU's own device, its shaders
 * read out of the user's own Lossless.dll (nothing of Lossless Scaling ships
 * with hakuX). The passes are Eden's port of lsfg-vk, by way of ARMSX2
 * (GPL-3.0-or-later); the D3D11 shaders are translated by DXVK's DXBC
 * compiler (external/dxbc, zlib).
 *
 * The window's presenter (vk/swapchain.c) drives it: each new frame is drawn
 * into the capture image (at most its size on screen), the passes run on it
 * and write up to three frames between the last one and this one into images
 * of their own, and the presenter shows them over the refreshes that follow,
 * then the frame itself: the picture is one frame late, and moves at up to
 * four times the game's rate.
 */
#ifndef HW_XBOX_HLE_VK_FRAMEGEN_H
#define HW_XBOX_HLE_VK_FRAMEGEN_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include <volk.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Frames generated per game frame, at most (x4). */
#define HLE_FG_MAX 3

typedef struct HleFgConfig {
    unsigned multiplier;        /* frames shown per game frame: 2-4; below 2 off */
    const char *dll;            /* the user's Lossless.dll (a copy in the app's storage) */
    const char *cache_dir;      /* where the translated shaders are kept */
    unsigned model;             /* 0 LSFG 3.1, 1 LSFG 4 (Lossless Scaling 3.3 or later) */
    bool performance;           /* LSFG 4: motion at 324 lines and a level fewer */
    unsigned flow;              /* motion detail, 25-100 % of the picture's size; 0 automatic
                                   (at most 432 lines, the game's own detail) */
} HleFgConfig;

/* Before the GPU comes up (the app's options): what frame generation runs
 * with. Copied. */
void hle_fg_configure(const HleFgConfig *c);
/* On, with a DLL: the device is made with what the passes need (vk/vkdev.c). */
bool hle_fg_requested(void);
/* vk/vkdev.c: what the device was made with of it (vulkanMemoryModel,
 * nullDescriptor); without both, frame generation stays off. */
void hle_fg_device_features(bool memory_model, bool null_descriptor);
/* The multiplier asked for (1: off). */
unsigned hle_fg_multiplier(void);

/* The presenter's thread, recording its refresh's command buffer: */
/* The capture image for a w x h frame shown at fit_w x fit_h window pixels:
 * the frame's size, no larger than that place (each side). Made or remade
 * here (idle first: the presenter's submits done). *cw, *ch its size, *img
 * the image, in whatever layout it was left (the caller draws into it from
 * UNDEFINED and leaves it GENERAL). VK_NULL_HANDLE: no frame generation (off,
 * unavailable, or it failed: hle_fg_status says why). */
VkImageView hle_fg_capture(uint32_t w, uint32_t h, uint32_t fit_w, uint32_t fit_h, uint32_t *cw,
                           uint32_t *ch, VkImage *img, void (*idle)(void));
/* The capture holds a new frame (GENERAL, its writes done before cb's next
 * commands): the passes recorded into cb, and up to cap frames between the
 * last capture and this one written into the generated images, left
 * SHADER_READ_ONLY_OPTIMAL. The count written: 0 while the history fills
 * (the first two frames), or when it can't run. */
unsigned hle_fg_run(VkCommandBuffer cb, uint32_t guest_w, uint32_t guest_h, unsigned cap);
/* Generated image i (< the last run's count), the capture's size. A stall
 * (frames more than 100 ms apart) holds generation off for a second
 * (FrameGenPacer), so frames either side of a pause aren't stitched. */
VkImageView hle_fg_view(unsigned i);
/* A line for the app (any thread): "off", "starting", "x2", or why it isn't
 * running ("unavailable: ..."), into out (n bytes). */
void hle_fg_status(char *out, size_t n);

#ifdef __cplusplus
}
#endif

#endif
