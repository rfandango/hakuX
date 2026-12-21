// SPDX-License-Identifier: GPL-3.0-or-later
//
// hakuX HLE GPU — frame generation's side of the presenter (vk/framegen.h): the ported passes
// (FrameGen, from Eden by way of ARMSX2) driven on the HLE GPU's device, and what they need of
// hakuX (FrameGenTypes.h hakux::fg).
//
// ARMSX2's GSLsfg.cpp acquires extra swap chain images and presents the generated frames all at
// once, paced by VK_GOOGLE_display_timing. hakuX's presenter already runs once per refresh, so
// the generated frames are only images here: it shows them over the refreshes that follow, through
// the same pass as the game's frame (its place in the window, the panel's turn, the gamma ramp,
// the upscaling), and nothing of the swap chain changes.

#include "FrameGen.h"
#include "LosslessDll.h"
#include "LsfgVkCompat.h"

#include <array>
#include <atomic>
#include <cstdarg>
#include <cstdio>
#include <mutex>
#include <optional>
#include <string>
#include <thread>

extern "C" {
#include "hw/xbox/hle/vk/framegen.h"
#include "hw/xbox/hle/vk/vkdev.h"

void hle_log(const char* tag, const char* fmt, ...) __attribute__((format(printf, 2, 3)));
}

static_assert(HLE_FG_MAX == VideoCore::FrameGen::MAX_GENERATIONS);

// --- the host side of FrameGenTypes.h ----------------------------------------------------------

namespace
{
	void Say(const char* level, const char* fmt, va_list ap)
	{
		char line[512];
		std::vsnprintf(line, sizeof(line), fmt, ap);
		hle_log("hakuX-fg", "%s%s", level, line);
	}

	void (*s_idle)(void) = nullptr;
} // namespace

void FrameGenConsole::WriteLn(const char* fmt, ...) const
{
	va_list ap;
	va_start(ap, fmt);
	Say("", fmt, ap);
	va_end(ap);
}

void FrameGenConsole::Warning(const char* fmt, ...) const
{
	va_list ap;
	va_start(ap, fmt);
	Say("warning: ", fmt, ap);
	va_end(ap);
}

void FrameGenConsole::Error(const char* fmt, ...) const
{
	va_list ap;
	va_start(ap, fmt);
	Say("error: ", fmt, ap);
	va_end(ap);
}

namespace hakux::fg
{
	VkDevice Device()
	{
		return g_hvk.dev;
	}

	int MemoryType(u32 bits, VkMemoryPropertyFlags want)
	{
		return hle_vk_memtype(bits, want, 0);
	}

	void WaitIdle()
	{
		if (s_idle)
			s_idle();
	}
} // namespace hakux::fg

// --- the presenter's side ----------------------------------------------------------------------

namespace
{
	constexpr VkFormat k_format = VK_FORMAT_R8G8B8A8_UNORM; // the display images' (vk/display.c)

	struct Owned
	{
		Vulkan::vk::Image image;
		Vulkan::vk::ImageView view;
	};

	struct State
	{
		bool requested = false;
		bool memory_model = false, null_descriptor = false;
		bool loaded = false; // volk's device entry points
		bool failed = false;
		bool announced = false, announced_status = false;
		/// The DLL's shaders read, translated and cached (Warm): until then the frames are shown
		/// as they come, rather than the presenter stalling seconds on the translation.
		std::atomic<bool> warm{false};
		std::mutex status_lock; // the status is read by the app's threads
		std::string status = "off";
		// Declared in the order they depend on each other: destroyed the other way round.
		std::optional<Vulkan::Device> device;
		std::optional<Vulkan::MemoryAllocator> allocator;
		std::optional<Vulkan::FrameGen> frame_gen;
		Owned capture;
		std::array<Owned, HLE_FG_MAX> gen;
		VkExtent2D extent{};
	} s;

	void SetStatus(std::string text)
	{
		std::lock_guard lock(s.status_lock);
		s.status = std::move(text);
	}

	void Fail(const std::string& why)
	{
		if (!s.failed)
			hle_log("hakuX-fg", "frame generation off: %s", why.c_str());
		s.failed = true;
		SetStatus("unavailable: " + why);
	}

	void Release()
	{
		s.frame_gen.reset();
		for (Owned& g : s.gen)
			g = {};
		s.capture = {};
		s.extent = {};
	}

	Owned MakeImage(VkExtent2D extent, VkImageUsageFlags usage)
	{
		VkImageCreateInfo ici = {};
		ici.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
		ici.imageType = VK_IMAGE_TYPE_2D;
		ici.format = k_format;
		ici.extent = {extent.width, extent.height, 1};
		ici.mipLevels = 1;
		ici.arrayLayers = 1;
		ici.samples = VK_SAMPLE_COUNT_1_BIT;
		ici.tiling = VK_IMAGE_TILING_OPTIMAL;
		ici.usage = usage;
		ici.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
		ici.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
		Owned o;
		o.image = s.allocator->CreateImage(ici);
		if (o.image)
			o.view = Vulkan::CreateWrappedImageView(*s.device, o.image, k_format);
		return o;
	}

	/// The device side, once: entry points, adapters, the generator.
	bool Start()
	{
		if (s.frame_gen)
			return true;
		if (!s.memory_model || !s.null_descriptor)
		{
			Fail("the GPU lacks the Vulkan memory model or nullDescriptor");
			return false;
		}
		if (!s.loaded)
		{
			// The ported passes call volk's global entry points (the presenter and the back end use
			// device tables of their own, nothing else the globals): loaded for the HLE GPU's device.
			volkLoadDevice(g_hvk.dev);
			s.loaded = true;
		}
		s.device.emplace(g_hvk.dev, s.memory_model, s.null_descriptor, false);
		s.allocator.emplace(g_hvk.dev);
		s.frame_gen.emplace(*s.allocator);
		return true;
	}

	void Barrier(VkCommandBuffer cb, VkImage image, VkImageLayout from, VkImageLayout to, VkPipelineStageFlags src,
		VkAccessFlags src_access, VkPipelineStageFlags dst, VkAccessFlags dst_access)
	{
		VkImageMemoryBarrier b = {};
		b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
		b.srcAccessMask = src_access;
		b.dstAccessMask = dst_access;
		b.oldLayout = from;
		b.newLayout = to;
		b.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
		b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
		b.image = image;
		b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
		vkCmdPipelineBarrier(cb, src, dst, 0, 0, nullptr, 0, nullptr, 1, &b);
	}
} // namespace

extern "C" void hle_fg_configure(const HleFgConfig* c)
{
	FgConfig = {};
	FgConfig.LsfgEnabled = c->multiplier >= 2 && c->dll && c->dll[0];
	FgConfig.LsfgMultiplier = static_cast<u8>(std::clamp(c->multiplier, 2u, 4u));
	FgConfig.LsfgDllPath = c->dll ? c->dll : "";
	FgConfig.LsfgCacheDir = c->cache_dir ? c->cache_dir : "";
	FgConfig.LsfgModel = c->model ? 1 : 0;
	FgConfig.LsfgPerformance = c->performance;
	FgConfig.LsfgFlowAuto = c->flow == 0;
	FgConfig.LsfgFlowScale = static_cast<u8>(std::clamp(c->flow ? c->flow : 100u, 25u, 100u));
	s.requested = FgConfig.LsfgEnabled;
	SetStatus(s.requested ? "starting" : "off");
	if (s.requested)
	{
		// The shaders read out of the DLL and translated (DXBC to SPIR-V: seconds on a phone, the
		// first time) on a thread of their own, into the cache the passes then load from (the
		// variant they will ask for: full precision). A failure is reported where the passes load
		// them, on the presenter's thread.
		std::thread([] {
			VideoCore::FrameGen::ShaderModules modules;
			const auto status = VideoCore::FrameGen::LoadShaderModules(modules, FgConfig.LsfgFp16, FgConfig.LsfgFp16);
			hle_log("hakuX-fg", "Lossless.dll: %zu shaders ready (status %d)", modules.size(), static_cast<int>(status));
			s.warm.store(true, std::memory_order_release);
		}).detach();
	}
	if (c->multiplier >= 2 && !s.requested)
		hle_log("hakuX-fg", "frame generation x%u asked for, but no Lossless.dll was given: off", c->multiplier);
}

extern "C" bool hle_fg_requested(void)
{
	return s.requested;
}

extern "C" void hle_fg_device_features(bool memory_model, bool null_descriptor)
{
	s.memory_model = memory_model;
	s.null_descriptor = null_descriptor;
}

extern "C" unsigned hle_fg_multiplier(void)
{
	return s.requested ? FgConfig.LsfgMultiplier : 1u;
}

extern "C" VkImageView hle_fg_capture(uint32_t w, uint32_t h, uint32_t fit_w, uint32_t fit_h, uint32_t* cw,
	uint32_t* ch, VkImage* img, void (*idle)(void))
{
	if (!s.requested || s.failed || hle_vk_lost() || !w || !h || !s.warm.load(std::memory_order_acquire))
		return VK_NULL_HANDLE;
	s_idle = idle;
	if (!Start())
		return VK_NULL_HANDLE;
	// No larger than the frame's place on screen, each side: past it the passes would work on
	// detail the window averages away (a 4x render scale is 16 times the pixels of 1x).
	const VkExtent2D want = {std::max(1u, std::min(w, fit_w ? fit_w : w)), std::max(1u, std::min(h, fit_h ? fit_h : h))};
	if (want.width != s.extent.width || want.height != s.extent.height || !s.capture.view)
	{
		if (s.extent.width)
			hakux::fg::WaitIdle(); // the images may still be read by an earlier refresh
		for (Owned& g : s.gen)
			g = {};
		s.capture = {};
		s.extent = {};
		// The capture is drawn into, then copied out of by the passes; the generated frames are
		// written by them and sampled by the window's pass.
		s.capture = MakeImage(want, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
		bool ok = static_cast<bool>(s.capture.view);
		for (Owned& g : s.gen)
		{
			g = MakeImage(want, VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
			ok = ok && g.view;
		}
		if (!ok)
		{
			Release();
			Fail("no memory for " + std::to_string(want.width) + "x" + std::to_string(want.height) + " images");
			return VK_NULL_HANDLE;
		}
		s.extent = want;
	}
	*cw = s.extent.width;
	*ch = s.extent.height;
	*img = *s.capture.image;
	return *s.capture.view;
}

extern "C" unsigned hle_fg_run(VkCommandBuffer cb, uint32_t guest_w, uint32_t guest_h, unsigned cap)
{
	if (!s.frame_gen || !s.capture.view || s.failed)
		return 0;
	const Vulkan::vk::CommandBuffer cmdbuf{cb};
	// The flow scale's automatic detail compares the game's own size with the picture's.
	s.frame_gen->Process(*s.device, cmdbuf, *s.capture.image, *s.gen[0].view, s.extent, k_format,
		VkExtent2D{guest_w ? guest_w : s.extent.width, guest_h ? guest_h : s.extent.height});
	if (s.frame_gen->IsUnavailable())
	{
		Fail(s.frame_gen->UnavailableReason());
		return 0;
	}
	if (!s.announced)
	{
		s.announced = true;
		hle_log("hakuX-fg", "frame generation: x%u, %s%s, motion detail %s, %ux%u",
			static_cast<unsigned>(FgConfig.LsfgMultiplier), FgConfig.LsfgModel ? "LSFG 4 asked for" : "LSFG 3.1",
			FgConfig.LsfgModel ? (FgConfig.LsfgPerformance ? " (performance)" : " (quality)") : "",
			FgConfig.LsfgFlowAuto ? "automatic" : (std::to_string(FgConfig.LsfgFlowScale) + "%").c_str(),
			s.extent.width, s.extent.height);
	}
	if (!s.announced_status)
	{
		s.announced_status = true;
		SetStatus("x" + std::to_string(FgConfig.LsfgMultiplier));
	}

	// As GSLsfg: the pacer decides how many to make of the frames the passes can give.
	const size_t wanted = s.frame_gen->WantedGenerations(std::min<size_t>(cap, HLE_FG_MAX));
	const size_t available = s.frame_gen->GeneratedFrameCount();
	const unsigned n = static_cast<unsigned>(std::min({wanted, available, static_cast<size_t>(HLE_FG_MAX)}));
	for (unsigned i = 0; i < n; i++)
	{
		Owned& g = s.gen[i];
		// The window's pass sampled this image at an earlier refresh: the passes' own barrier into
		// it waits for compute only, so the fragment reads are waited for here (write after read).
		VkMemoryBarrier none = {VK_STRUCTURE_TYPE_MEMORY_BARRIER, nullptr, 0, 0};
		vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 1,
			&none, 0, nullptr, 0, nullptr);
		s.frame_gen->GenerateInto(*s.device, cmdbuf, *g.image, *g.view, i);
		Barrier(cb, *g.image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
			VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
			VK_ACCESS_SHADER_READ_BIT);
	}
	return n;
}

extern "C" VkImageView hle_fg_view(unsigned i)
{
	return i < HLE_FG_MAX && s.gen[i].view ? *s.gen[i].view : VK_NULL_HANDLE;
}

extern "C" void hle_fg_status(char* out, size_t n)
{
	if (!out || !n)
		return;
	std::lock_guard lock(s.status_lock);
	std::snprintf(out, n, "%s", s.status.c_str());
}
