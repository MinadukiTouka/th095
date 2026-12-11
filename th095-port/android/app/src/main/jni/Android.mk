# TH095 Android native build (ndk-build).
#
# Modules:
#   SDL2      shared  <- third_party/SDL2/Android.mk (unmodified)
#   freetype  static  <- FreeType amalgamations, zlib from the NDK
#   main      shared  <- generated game tree + platform/android
LOCAL_PATH := $(call my-dir)
JNI_PATH := $(LOCAL_PATH)

# workspace root = th095-port/android/app/src/main/jni -> six levels up
TH095_ROOT := $(abspath $(JNI_PATH)/../../../../../..)
TH095_PORT := $(TH095_ROOT)/th095-port
TH095_TP   := $(TH095_ROOT)/third_party
TH095_GEN  := $(TH095_ROOT)/build/gen/th095-src

ifeq ($(wildcard $(TH095_GEN)/Main.cpp),)
$(error generated source missing at $(TH095_GEN); run scripts/prepare-source.ps1)
endif
ifeq ($(wildcard $(TH095_TP)/SDL2/Android.mk),)
$(error SDL2 sources missing under $(TH095_TP))
endif

# ---------------------------------------------------------------------- SDL2
SDL2_PATH := $(TH095_TP)/SDL2
include $(CLEAR_VARS)
LOCAL_PATH := $(SDL2_PATH)
include $(SDL2_PATH)/Android.mk
LOCAL_PATH := $(JNI_PATH)

# ------------------------------------------------------------------ FreeType
FREETYPE_PATH := $(TH095_TP)/freetype
include $(CLEAR_VARS)
LOCAL_PATH := $(FREETYPE_PATH)
LOCAL_MODULE := freetype
LOCAL_SRC_FILES := \
  src/base/ftbase.c src/base/ftsystem.c src/base/ftinit.c src/base/ftdebug.c \
  src/base/ftbbox.c src/base/ftbdf.c src/base/ftbitmap.c src/base/ftcid.c \
  src/base/ftfstype.c src/base/ftgasp.c src/base/ftglyph.c src/base/ftgxval.c \
  src/base/ftmm.c src/base/ftotval.c src/base/ftpatent.c src/base/ftpfr.c \
  src/base/ftstroke.c src/base/ftsynth.c src/base/fttype1.c src/base/ftwinfnt.c \
  src/autofit/autofit.c \
  src/bdf/bdf.c \
  src/cff/cff.c \
  src/cid/type1cid.c \
  src/gzip/ftgzip.c \
  src/hvf/hvf.c \
  src/lzw/ftlzw.c \
  src/pcf/pcf.c \
  src/pfr/pfr.c \
  src/psaux/psaux.c \
  src/pshinter/pshinter.c \
  src/psnames/psnames.c \
  src/raster/raster.c \
  src/sdf/sdf.c \
  src/sfnt/sfnt.c \
  src/smooth/smooth.c \
  src/svg/svg.c \
  src/truetype/truetype.c \
  src/type1/type1.c \
  src/type42/type42.c \
  src/winfonts/winfnt.c
LOCAL_C_INCLUDES := $(FREETYPE_PATH)/include
LOCAL_EXPORT_C_INCLUDES := $(FREETYPE_PATH)/include
LOCAL_CFLAGS := -O2 -fno-strict-aliasing -DFT2_BUILD_LIBRARY \
  -Wno-unused-function -Wno-unused-variable -Wno-unused-but-set-variable
LOCAL_LDLIBS := -lz
include $(BUILD_STATIC_LIBRARY)

# ---------------------------------------------------------------------- main
include $(CLEAR_VARS)
LOCAL_PATH := $(TH095_ROOT)
LOCAL_MODULE := main

GAME_SRC := $(patsubst $(TH095_GEN)/%,%,$(wildcard $(TH095_GEN)/*.cpp) \
  $(wildcard $(TH095_GEN)/*/*.cpp))
PLATFORM_SRC := android_compat.cpp d3d8_gles.cpp d3dx8_compat.cpp entry.cpp \
  runtime.cpp upload.cpp
LOCAL_SRC_FILES := $(addprefix build/gen/th095-src/,$(GAME_SRC)) \
  $(addprefix th095-port/platform/android/,$(PLATFORM_SRC))

LOCAL_C_INCLUDES := \
  $(TH095_PORT)/platform/android \
  $(TH095_PORT)/platform/android/include \
  $(TH095_GEN) \
  $(TH095_TP)/freetype/include \
  $(TH095_TP)/stb

LOCAL_CFLAGS := -O2 -ffp-contract=off -fno-strict-aliasing -w
LOCAL_CPPFLAGS := -std=c++98 -fms-extensions -mms-bitfields -fno-exceptions -fno-rtti \
  -DTH095_ANDROID -D__forceinline=inline \
  -include $(TH095_PORT)/platform/android/android_compat.hpp \
  -include $(TH095_PORT)/platform/android/th095-apis.hpp

LOCAL_SHARED_LIBRARIES := SDL2
LOCAL_STATIC_LIBRARIES := freetype
LOCAL_LDLIBS := -lGLESv3 -lEGL -landroid -llog -lz -lm -ldl

include $(BUILD_SHARED_LIBRARY)
