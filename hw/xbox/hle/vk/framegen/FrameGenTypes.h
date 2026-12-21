// SPDX-FileCopyrightText: Copyright 2026 Eden Emulator Project
// SPDX-FileCopyrightText: Copyright 2025 lsfg-vk
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Compatibility shim for code ported from Eden (eden-emu PR #4263), by way of ARMSX2
// (pcsx2/GS/Renderers/Vulkan/FrameGen, cfc31261), whose port this directory is.
//
// The port is deliberately kept close to the original so upstream fixes stay easy to follow.
// What the passes need of their host is provided here once: the scalar aliases, the settings
// (ARMSX2's GSConfig.Lsfg* fields, here FgConfig.Lsfg*), a log (ARMSX2's Console), and the few
// things only hakuX knows (its device, memory types and how to idle the GPU), which
// hw/xbox/hle/vk/framegen/fg.cpp implements.
//
// LICENSING: Eden, lsfg-vk and ARMSX2 are GPL-3.0-or-later, as hakuX is, so this code may be
// combined.

#pragma once

#include <volk.h>

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <string>

using u8 = std::uint8_t;
using u16 = std::uint16_t;
using u32 = std::uint32_t;
using u64 = std::uint64_t;
using s8 = std::int8_t;
using s16 = std::int16_t;
using s32 = std::int32_t;
using s64 = std::int64_t;
// yuzu/Eden spell the float aliases this way.
using f32 = float;
using f64 = double;

namespace VideoCore::FrameGen
{
	/// Hard ceiling on interpolated frames per rendered frame. Matches LSFG_MAX_GENERATIONS in
	/// the pass code — the shader set only carries weights for three.
	inline constexpr size_t MAX_GENERATIONS = 3;
} // namespace VideoCore::FrameGen

/// hakuX: the settings the ported code reads, with ARMSX2's names and defaults. Set once, by
/// hle_fg_configure (fg.cpp), before the GPU comes up; read on the presenter's thread only.
struct FrameGenConfigValues
{
	bool LsfgEnabled = false;
	u8 LsfgMultiplier = 2; ///< frames displayed per rendered frame: 2 = one interpolated
	std::string LsfgDllPath; ///< the user's own Lossless.dll, copied into the app's storage
	std::string LsfgCacheDir; ///< where the translated SPIR-V is kept
	bool LsfgPerformance = true;
	bool LsfgFp16 = false; ///< hakuX: off; the device is not built with shaderFloat16
	u8 LsfgModel = 0; ///< 0: LSFG 3.1, 1: LSFG 4 (Lossless Scaling 3.3 or later)
	u8 LsfgFlowScale = 100; ///< the motion detail when LsfgFlowAuto is off: 25..100 %
	bool LsfgFlowAuto = true; ///< hakuX: Eden's frame_gen_flow_scale_auto (the detail from the sizes)
	u16 LsfgTargetRate = 0; ///< 0 holds the multiplier fixed
};
inline FrameGenConfigValues FgConfig;

/// hakuX: ARMSX2's Console, onto hle_log ("hakuX-fg").
struct FrameGenConsole
{
	void WriteLn(const char* fmt, ...) const __attribute__((format(printf, 2, 3)));
	void Warning(const char* fmt, ...) const __attribute__((format(printf, 2, 3)));
	void Error(const char* fmt, ...) const __attribute__((format(printf, 2, 3)));
};
inline constexpr FrameGenConsole Console{};

/// hakuX: what the passes need of the emulator (fg.cpp).
namespace hakux::fg
{
	/// The HLE GPU's device (vk/vkdev.h g_hvk.dev).
	VkDevice Device();
	/// A memory type index of [bits] with every flag of [want], -1 when there is none.
	int MemoryType(u32 bits, VkMemoryPropertyFlags want);
	/// Every submit that may still use frame generation's resources done (the presenter's own
	/// idle: its timeline, then the queue).
	void WaitIdle();
} // namespace hakux::fg

namespace Vulkan::FrameGenSettings
{
	/// Interpolated frames per rendered frame, as the user configured it.
	///
	/// The setting is the MULTIPLIER (2 = one interpolated frame, 3 = two, ...) because that is
	/// what the UI shows; the ported code counts GENERATIONS. The two differ by one, and mixing
	/// them up shows as "x2 looks like x3", so the conversion lives only here.
	inline size_t Generations()
	{
		const u32 mult = std::max<u32>(FgConfig.LsfgMultiplier, 2u);
		return std::min<size_t>(mult - 1u, VideoCore::FrameGen::MAX_GENERATIONS);
	}

	/// Upper bound the pacer may probe up to.
	inline size_t MaxGenerations()
	{
		return FgConfig.LsfgEnabled ? Generations() : 0;
	}

	/// Target OUTPUT rate in Hz, or 0 to hold the multiplier fixed (see FrameGenPacer).
	inline f32 TargetRate()
	{
		return static_cast<f32>(FgConfig.LsfgTargetRate);
	}
} // namespace Vulkan::FrameGenSettings
