// SPDX-FileCopyrightText: Copyright 2026 Eden Emulator Project
// SPDX-FileCopyrightText: Copyright 2025 lsfg-vk
// SPDX-License-Identifier: GPL-3.0-or-later
//
// See LsfgVkCompat.h for why this layer exists. hakuX: VMA replaced by plain allocations.

#include "LsfgVkCompat.h"

namespace Vulkan
{
	namespace vk
	{
		// Destroy() is specialised per handle type rather than carrying a function pointer: the
		// vkDestroy* entry points are volk's globals, so a template specialisation costs
		// nothing at runtime and keeps Handle<> a two-pointer object.
		template <>
		void Handle<VkImageView>::Destroy()
		{
			if (m_handle != VK_NULL_HANDLE)
				vkDestroyImageView(m_device, m_handle, nullptr);
			m_handle = VK_NULL_HANDLE;
		}
		template <>
		void Handle<VkSampler>::Destroy()
		{
			if (m_handle != VK_NULL_HANDLE)
				vkDestroySampler(m_device, m_handle, nullptr);
			m_handle = VK_NULL_HANDLE;
		}
		template <>
		void Handle<VkShaderModule>::Destroy()
		{
			if (m_handle != VK_NULL_HANDLE)
				vkDestroyShaderModule(m_device, m_handle, nullptr);
			m_handle = VK_NULL_HANDLE;
		}
		template <>
		void Handle<VkDescriptorSetLayout>::Destroy()
		{
			if (m_handle != VK_NULL_HANDLE)
				vkDestroyDescriptorSetLayout(m_device, m_handle, nullptr);
			m_handle = VK_NULL_HANDLE;
		}
		template <>
		void Handle<VkPipelineLayout>::Destroy()
		{
			if (m_handle != VK_NULL_HANDLE)
				vkDestroyPipelineLayout(m_device, m_handle, nullptr);
			m_handle = VK_NULL_HANDLE;
		}
		template <>
		void Handle<VkPipeline>::Destroy()
		{
			if (m_handle != VK_NULL_HANDLE)
				vkDestroyPipeline(m_device, m_handle, nullptr);
			m_handle = VK_NULL_HANDLE;
		}
		template <>
		void Handle<VkDescriptorPool>::Destroy()
		{
			if (m_handle != VK_NULL_HANDLE)
				vkDestroyDescriptorPool(m_device, m_handle, nullptr);
			m_handle = VK_NULL_HANDLE;
		}

		// --- Image -------------------------------------------------------------------------

		Image::Image(VkDevice device, VkImage image, VkDeviceMemory memory)
			: m_device(device)
			, m_image(image)
			, m_memory(memory)
		{
		}
		Image::Image(Image&& o) noexcept
			: m_device(std::exchange(o.m_device, VK_NULL_HANDLE))
			, m_image(std::exchange(o.m_image, VK_NULL_HANDLE))
			, m_memory(std::exchange(o.m_memory, VK_NULL_HANDLE))
		{
		}
		Image& Image::operator=(Image&& o) noexcept
		{
			if (this != &o)
			{
				Destroy();
				m_device = std::exchange(o.m_device, VK_NULL_HANDLE);
				m_image = std::exchange(o.m_image, VK_NULL_HANDLE);
				m_memory = std::exchange(o.m_memory, VK_NULL_HANDLE);
			}
			return *this;
		}
		Image::~Image() { Destroy(); }
		void Image::Destroy()
		{
			if (m_image != VK_NULL_HANDLE)
				vkDestroyImage(m_device, m_image, nullptr);
			if (m_memory != VK_NULL_HANDLE)
				vkFreeMemory(m_device, m_memory, nullptr);
			m_image = VK_NULL_HANDLE;
			m_memory = VK_NULL_HANDLE;
		}

		// --- Buffer ------------------------------------------------------------------------

		Buffer::Buffer(VkDevice device, VkBuffer buffer, VkDeviceMemory memory, void* mapped, VkDeviceSize size,
			bool coherent)
			: m_device(device)
			, m_buffer(buffer)
			, m_memory(memory)
			, m_mapped(mapped)
			, m_size(size)
			, m_coherent(coherent)
		{
		}
		Buffer::Buffer(Buffer&& o) noexcept
			: m_device(std::exchange(o.m_device, VK_NULL_HANDLE))
			, m_buffer(std::exchange(o.m_buffer, VK_NULL_HANDLE))
			, m_memory(std::exchange(o.m_memory, VK_NULL_HANDLE))
			, m_mapped(std::exchange(o.m_mapped, nullptr))
			, m_size(std::exchange(o.m_size, 0))
			, m_coherent(o.m_coherent)
		{
		}
		Buffer& Buffer::operator=(Buffer&& o) noexcept
		{
			if (this != &o)
			{
				Destroy();
				m_device = std::exchange(o.m_device, VK_NULL_HANDLE);
				m_buffer = std::exchange(o.m_buffer, VK_NULL_HANDLE);
				m_memory = std::exchange(o.m_memory, VK_NULL_HANDLE);
				m_mapped = std::exchange(o.m_mapped, nullptr);
				m_size = std::exchange(o.m_size, 0);
				m_coherent = o.m_coherent;
			}
			return *this;
		}
		Buffer::~Buffer() { Destroy(); }
		void Buffer::Flush() const
		{
			if (m_memory == VK_NULL_HANDLE || m_coherent)
				return;
			const VkMappedMemoryRange range = {VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE, nullptr, m_memory, 0, VK_WHOLE_SIZE};
			vkFlushMappedMemoryRanges(m_device, 1, &range);
		}
		void Buffer::Destroy()
		{
			if (m_buffer != VK_NULL_HANDLE)
				vkDestroyBuffer(m_device, m_buffer, nullptr);
			if (m_memory != VK_NULL_HANDLE)
			{
				if (m_mapped)
					vkUnmapMemory(m_device, m_memory);
				vkFreeMemory(m_device, m_memory, nullptr);
			}
			m_buffer = VK_NULL_HANDLE;
			m_memory = VK_NULL_HANDLE;
			m_mapped = nullptr;
		}

		// --- LogicalDevice factories -------------------------------------------------------
		//
		// yuzu's wrapper throws on failure; hakuX's core is C (no exceptions), so these log and
		// return an empty handle instead. Every caller stores the result in a member that is
		// checked before use, and FrameGen's init bails when any of them come back null — so a
		// failure here disables frame generation rather than taking the renderer down with it.

		ImageView LogicalDevice::CreateImageView(const VkImageViewCreateInfo& ci) const
		{
			VkImageView handle = VK_NULL_HANDLE;
			const VkResult res = vkCreateImageView(m_device, &ci, nullptr, &handle);
			if (res != VK_SUCCESS)
			{
				Console.Error("LSFG: vkCreateImageView() failed: %d", static_cast<int>(res));
				return {};
			}
			return ImageView(m_device, handle);
		}

		Sampler LogicalDevice::CreateSampler(const VkSamplerCreateInfo& ci) const
		{
			VkSampler handle = VK_NULL_HANDLE;
			const VkResult res = vkCreateSampler(m_device, &ci, nullptr, &handle);
			if (res != VK_SUCCESS)
			{
				Console.Error("LSFG: vkCreateSampler() failed: %d", static_cast<int>(res));
				return {};
			}
			return Sampler(m_device, handle);
		}

		ShaderModule LogicalDevice::CreateShaderModule(const VkShaderModuleCreateInfo& ci) const
		{
			VkShaderModule handle = VK_NULL_HANDLE;
			const VkResult res = vkCreateShaderModule(m_device, &ci, nullptr, &handle);
			if (res != VK_SUCCESS)
			{
				Console.Error("LSFG: vkCreateShaderModule() failed: %d", static_cast<int>(res));
				return {};
			}
			return ShaderModule(m_device, handle);
		}

		DescriptorSetLayout LogicalDevice::CreateDescriptorSetLayout(const VkDescriptorSetLayoutCreateInfo& ci) const
		{
			VkDescriptorSetLayout handle = VK_NULL_HANDLE;
			const VkResult res = vkCreateDescriptorSetLayout(m_device, &ci, nullptr, &handle);
			if (res != VK_SUCCESS)
			{
				Console.Error("LSFG: vkCreateDescriptorSetLayout() failed: %d", static_cast<int>(res));
				return {};
			}
			return DescriptorSetLayout(m_device, handle);
		}

		PipelineLayout LogicalDevice::CreatePipelineLayout(const VkPipelineLayoutCreateInfo& ci) const
		{
			VkPipelineLayout handle = VK_NULL_HANDLE;
			const VkResult res = vkCreatePipelineLayout(m_device, &ci, nullptr, &handle);
			if (res != VK_SUCCESS)
			{
				Console.Error("LSFG: vkCreatePipelineLayout() failed: %d", static_cast<int>(res));
				return {};
			}
			return PipelineLayout(m_device, handle);
		}

		Pipeline LogicalDevice::CreateComputePipeline(const VkComputePipelineCreateInfo& ci) const
		{
			VkPipeline handle = VK_NULL_HANDLE;
			const VkResult res = vkCreateComputePipelines(m_device, VK_NULL_HANDLE, 1, &ci, nullptr, &handle);
			if (res != VK_SUCCESS)
			{
				Console.Error("LSFG: vkCreateComputePipelines() failed: %d", static_cast<int>(res));
				return {};
			}
			return Pipeline(m_device, handle);
		}

		DescriptorPool LogicalDevice::CreateDescriptorPool(const VkDescriptorPoolCreateInfo& ci) const
		{
			VkDescriptorPool handle = VK_NULL_HANDLE;
			const VkResult res = vkCreateDescriptorPool(m_device, &ci, nullptr, &handle);
			if (res != VK_SUCCESS)
			{
				Console.Error("LSFG: vkCreateDescriptorPool() failed: %d", static_cast<int>(res));
				return {};
			}
			return DescriptorPool(m_device, handle);
		}

		void LogicalDevice::UpdateDescriptorSets(std::span<const VkWriteDescriptorSet> writes,
			std::span<const VkCopyDescriptorSet> copies) const
		{
			vkUpdateDescriptorSets(m_device, static_cast<u32>(writes.size()),
				writes.empty() ? nullptr : writes.data(), static_cast<u32>(copies.size()),
				copies.empty() ? nullptr : copies.data());
		}
	} // namespace vk

	// --- Device ----------------------------------------------------------------------------

	Device::Device(VkDevice dev, bool vulkan_memory_model, bool null_descriptor, bool float16)
		: m_logical(dev)
		// ★ What the LOGICAL device actually ENABLED, not what the physical device reports
		// (ARMSX2's note): a driver can report both features as supported while the device was
		// created without either, and then declaring the Vulkan memory model in a shader module,
		// or relying on a null descriptor, is invalid usage. On Adreno that surfaces as
		// device-lost mid-frame rather than as a clean failure. vk/vkdev.c reports what it
		// enabled (hle_fg_device_features).
		, m_vulkan_memory_model(vulkan_memory_model)
		, m_null_descriptor(null_descriptor)
		, m_float16(float16)
	{
	}

	// --- MemoryAllocator -------------------------------------------------------------------

	vk::Image MemoryAllocator::CreateImage(const VkImageCreateInfo& ci) const
	{
		VkImage image = VK_NULL_HANDLE;
		VkResult res = vkCreateImage(m_device, &ci, nullptr, &image);
		if (res != VK_SUCCESS)
		{
			Console.Error("LSFG: vkCreateImage() failed: %d", static_cast<int>(res));
			return {};
		}
		VkMemoryRequirements mr;
		vkGetImageMemoryRequirements(m_device, image, &mr);
		const int type = hakux::fg::MemoryType(mr.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
		VkMemoryAllocateInfo ai = {VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, nullptr, mr.size, static_cast<u32>(type)};
		VkDeviceMemory memory = VK_NULL_HANDLE;
		res = type < 0 ? VK_ERROR_OUT_OF_DEVICE_MEMORY : vkAllocateMemory(m_device, &ai, nullptr, &memory);
		if (res == VK_SUCCESS)
			res = vkBindImageMemory(m_device, image, memory, 0);
		if (res != VK_SUCCESS)
		{
			Console.Error("LSFG: %ux%u image memory: %d", ci.extent.width, ci.extent.height, static_cast<int>(res));
			if (memory != VK_NULL_HANDLE)
				vkFreeMemory(m_device, memory, nullptr);
			vkDestroyImage(m_device, image, nullptr);
			return {};
		}
		return vk::Image(m_device, image, memory);
	}

	vk::Buffer MemoryAllocator::CreateBuffer(const VkBufferCreateInfo& ci, MemoryUsage usage) const
	{
		// Both usages are CPU-visible and touched every frame, so they are persistently mapped —
		// the uniform is rewritten per generated frame and must not pay a map/unmap each time.
		// Coherent memory first (Flush is then free); cached memory first for reads back.
		VkBuffer buffer = VK_NULL_HANDLE;
		VkResult res = vkCreateBuffer(m_device, &ci, nullptr, &buffer);
		if (res != VK_SUCCESS)
		{
			Console.Error("LSFG: vkCreateBuffer() failed: %d", static_cast<int>(res));
			return {};
		}
		VkMemoryRequirements mr;
		vkGetBufferMemoryRequirements(m_device, buffer, &mr);
		const VkMemoryPropertyFlags visible = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
		const VkMemoryPropertyFlags coherent = visible | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
		int type = usage == MemoryUsage::Download ?
					   hakux::fg::MemoryType(mr.memoryTypeBits, coherent | VK_MEMORY_PROPERTY_HOST_CACHED_BIT) :
					   -1;
		if (type < 0)
			type = hakux::fg::MemoryType(mr.memoryTypeBits, coherent);
		const bool is_coherent = type >= 0;
		if (type < 0)
			type = hakux::fg::MemoryType(mr.memoryTypeBits, visible);
		VkMemoryAllocateInfo ai = {VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, nullptr, mr.size, static_cast<u32>(type)};
		VkDeviceMemory memory = VK_NULL_HANDLE;
		void* mapped = nullptr;
		res = type < 0 ? VK_ERROR_OUT_OF_DEVICE_MEMORY : vkAllocateMemory(m_device, &ai, nullptr, &memory);
		if (res == VK_SUCCESS)
			res = vkBindBufferMemory(m_device, buffer, memory, 0);
		if (res == VK_SUCCESS)
			res = vkMapMemory(m_device, memory, 0, VK_WHOLE_SIZE, 0, &mapped);
		if (res != VK_SUCCESS)
		{
			Console.Error("LSFG: buffer memory (%llu bytes): %d", static_cast<unsigned long long>(ci.size),
				static_cast<int>(res));
			if (memory != VK_NULL_HANDLE)
				vkFreeMemory(m_device, memory, nullptr);
			vkDestroyBuffer(m_device, buffer, nullptr);
			return {};
		}
		return vk::Buffer(m_device, buffer, memory, mapped, ci.size, is_coherent);
	}
} // namespace Vulkan
