# DXVK's DXBC -> SPIR-V translator, as packaged by github.com/PancakeTAS/dxbc (78ab59a8), zlib
# licence (LICENSE.md), taken from ARMSX2 (platforms/android/app/src/main/cpp/3rdparty/dxbc,
# cfc31261). It turns the compute shaders in the user's own Lossless.dll into SPIR-V on the
# device: Lossless Scaling 3.3 no longer ships SPIR-V, and LSFG 4 never did
# (hw/xbox/hle/vk/framegen). Nothing from Lossless Scaling is in this directory.
#
# Altered from the original by ARMSX2 (marked "ARMSX2:" in the source): min16float hints decoded
# into RelaxedPrecision, an lzcnt call made unambiguous, and armsx2/, the exception boundary the
# core calls through. hakuX: only this file (the target's name and its Vulkan headers: the NDK's).

file(GLOB HAKUX_DXBC_SOURCES
	"${CMAKE_CURRENT_SOURCE_DIR}/src/dxbc/*.cpp"
	"${CMAKE_CURRENT_SOURCE_DIR}/src/spirv/*.cpp"
	"${CMAKE_CURRENT_SOURCE_DIR}/src/util/*.cpp")

add_library(hakux_dxbc STATIC ${HAKUX_DXBC_SOURCES} armsx2/dxbc_translate.cpp)
set_target_properties(hakux_dxbc PROPERTIES
	CXX_STANDARD 20
	CXX_STANDARD_REQUIRED ON
	POSITION_INDEPENDENT_CODE ON
	CXX_VISIBILITY_PRESET hidden
	VISIBILITY_INLINES_HIDDEN ON)
target_include_directories(hakux_dxbc SYSTEM PRIVATE
	include/dxbc include/spirv include/util include/dxvk)
target_include_directories(hakux_dxbc PRIVATE armsx2)
# The one header the frame generator includes (dxbc_translate.h).
target_include_directories(hakux_dxbc INTERFACE armsx2)
# The translator throws; armsx2/dxbc_translate.cpp catches everything, so nothing crosses into
# the core. Its only Vulkan use is the headers' types (no prototypes are called).
target_compile_options(hakux_dxbc PRIVATE -fexceptions -w)
target_compile_definitions(hakux_dxbc PRIVATE VK_NO_PROTOTYPES)
