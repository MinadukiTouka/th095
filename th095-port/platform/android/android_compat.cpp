#include "android_compat.hpp"

#include <SDL.h>
#include <dinput.h>
#include <dsound.h>
#include <jni.h>

#include <android/log.h>
#include <algorithm>
#include <dlfcn.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <math.h>
#include <map>
#include <new>
#include <set>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <string>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <unistd.h>
#include <vector>

#include <ft2build.h>
#include FT_FREETYPE_H
#include FT_GLYPH_H
#include FT_SYNTHESIS_H

#define TH095_ERR(...) __android_log_print(ANDROID_LOG_ERROR, "th095", __VA_ARGS__)

namespace
{
#include "cp932_table.inc"
#include "gbk_table.inc"

int g_textEncoding = 0;

enum HandleKind { HANDLE_FILE, HANDLE_THREAD, HANDLE_EVENT, HANDLE_MUTEX, HANDLE_FIND };

struct LinuxHandle
{
    explicit LinuxHandle(HandleKind value) : kind(value) {}
    virtual ~LinuxHandle() {}
    HandleKind kind;
};

struct FileHandle : LinuxHandle
{
    explicit FileHandle(int value) : LinuxHandle(HANDLE_FILE), fd(value) {}
    ~FileHandle() { if (fd >= 0) close(fd); }
    int fd;
};

struct ThreadHandle : LinuxHandle
{
    ThreadHandle() : LinuxHandle(HANDLE_THREAD), finished(false), joined(false), result(0), id(0) {}
    pthread_t thread;
    volatile bool finished;
    bool joined;
    DWORD result;
    DWORD id;
    LPTHREAD_START_ROUTINE start;
    LPVOID parameter;
};

struct EventHandle : LinuxHandle
{
    EventHandle(bool manualReset, bool initial)
        : LinuxHandle(HANDLE_EVENT), manual(manualReset), signaled(initial)
    {
        pthread_mutex_init(&mutex, NULL);
        pthread_cond_init(&condition, NULL);
    }
    ~EventHandle()
    {
        pthread_cond_destroy(&condition);
        pthread_mutex_destroy(&mutex);
    }
    pthread_mutex_t mutex;
    pthread_cond_t condition;
    bool manual;
    bool signaled;
};

struct MutexHandle : LinuxHandle
{
    MutexHandle() : LinuxHandle(HANDLE_MUTEX) { pthread_mutex_init(&mutex, NULL); }
    ~MutexHandle() { pthread_mutex_destroy(&mutex); }
    pthread_mutex_t mutex;
};

struct FindHandle : LinuxHandle
{
    FindHandle() : LinuxHandle(HANDLE_FIND), index(0) {}
    std::vector<std::string> paths;
    size_t index;
};

struct GdiObject
{
    enum Kind { BITMAP, FONT } kind;
    virtual ~GdiObject() {}
};

struct GdiBitmap : GdiObject
{
    GdiBitmap(int width_, int height_, int bits_)
        : width(width_), height(height_ < 0 ? -height_ : height_), bits(bits_)
    {
        kind = BITMAP;
        pitch = ((width * bits + 31) / 32) * 4;
        pixels.resize(pitch * height);
    }
    int width, height, bits, pitch;
    std::vector<BYTE> pixels;
};

struct GdiFont : GdiObject
{
    GdiFont() : face(NULL), pixelHeight(0), bold(false) { kind = FONT; }
    GdiFont(FT_Face face_, int height_, bool bold_)
        : face(face_), pixelHeight(height_), bold(bold_) { kind = FONT; }
    ~GdiFont() { if (face != NULL) FT_Done_Face(face); }
    FT_Face face;
    int pixelHeight;
    bool bold;
};

struct GdiDc
{
    GdiDc() : bitmap(NULL), font(&stockFont), color(0xffffffff) {}
    GdiBitmap *bitmap;
    GdiFont stockFont;
    GdiFont *font;
    COLORREF color;
};

FT_Library g_freetype;
DWORD g_lastError;
WNDPROC g_windowProcedure;
SDL_Window *g_window;
std::map<DWORD, std::vector<MSG> > g_threadMessages;
pthread_mutex_t g_messageMutex = PTHREAD_MUTEX_INITIALIZER;

std::string g_dataDirectory;

extern "C" void th095_android_set_data_directory(const char *path)
{
    g_dataDirectory = path != NULL ? path : "";
}

extern "C" const char *th095_android_data_directory()
{
    return g_dataDirectory.c_str();
}

DWORD CurrentThreadIdImpl()
{
    // pthread_t is a pointer on LP64; the original DWORD id must stay unique
    // per thread because the message queues are keyed by it.
    return static_cast<DWORD>(syscall(__NR_gettid));
}

std::string ConvertCp932ToUtf8(const char *text, size_t length)
{
    if (text == NULL || length == 0) return std::string();
    std::string output;
    output.reserve(length * 3);
    for (size_t i = 0; i < length; ++i)
    {
        const unsigned char byte = static_cast<unsigned char>(text[i]);
        if (byte < 0x80)
        {
            output.push_back(static_cast<char>(byte));
            continue;
        }
        unsigned short key = byte;
        size_t width = 1;
        const bool lead = (byte >= 0x81 && byte <= 0x9F) ||
                          (byte >= 0xE0 && byte <= 0xFC);
        if (lead && i + 1 < length)
        {
            key = (static_cast<unsigned short>(byte) << 8) |
                  static_cast<unsigned char>(text[i + 1]);
            width = 2;
        }
        size_t low = 0, high = sizeof(kCp932Table) / sizeof(kCp932Table[0]);
        while (low < high)
        {
            const size_t middle = (low + high) / 2;
            if (kCp932Table[middle].key < key) low = middle + 1;
            else high = middle;
        }
        if (low < sizeof(kCp932Table) / sizeof(kCp932Table[0]) &&
            kCp932Table[low].key == key)
        {
            output.append(reinterpret_cast<const char *>(kCp932Table[low].bytes),
                          kCp932Table[low].length);
            i += width - 1;
        }
        else
        {
            output.append("?");
        }
    }
    return output;
}

std::string ConvertGbkToUtf8(const char *text, size_t length)
{
    if (text == NULL || length == 0) return std::string();
    std::string output;
    output.reserve(length * 3);
    for (size_t i = 0; i < length; ++i)
    {
        const unsigned char byte = static_cast<unsigned char>(text[i]);
        if (byte < 0x80)
        {
            output.push_back(static_cast<char>(byte));
            continue;
        }
        if (byte == 0x80)
        {
            output.append("\xE2\x82\xAC");
            continue;
        }
        if (byte >= 0x81 && byte <= 0xFE && i + 1 < length)
        {
            const unsigned short key =
                (static_cast<unsigned short>(byte) << 8) |
                static_cast<unsigned char>(text[i + 1]);
            size_t low = 0, high = sizeof(kGbkTable) / sizeof(kGbkTable[0]);
            while (low < high)
            {
                const size_t middle = (low + high) / 2;
                if (kGbkTable[middle].key < key) low = middle + 1;
                else high = middle;
            }
            if (low < sizeof(kGbkTable) / sizeof(kGbkTable[0]) &&
                kGbkTable[low].key == key)
            {
                const unsigned int cp = kGbkTable[low].codepoint;
                if (cp < 0x800)
                {
                    output.push_back(static_cast<char>(0xC0 | (cp >> 6)));
                    output.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
                }
                else
                {
                    output.push_back(static_cast<char>(0xE0 | (cp >> 12)));
                    output.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
                    output.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
                }
                ++i;
                continue;
            }
        }
        output.push_back('?');
    }
    return output;
}

bool IsValidUtf8(const char *text, size_t length)
{
    size_t i = 0;
    while (i < length)
    {
        const unsigned char lead = static_cast<unsigned char>(text[i]);
        if (lead < 0x80) { ++i; continue; }
        size_t extra;
        unsigned int value;
        if ((lead & 0xE0) == 0xC0) { extra = 1; value = lead & 0x1F; }
        else if ((lead & 0xF0) == 0xE0) { extra = 2; value = lead & 0x0F; }
        else if ((lead & 0xF8) == 0xF0) { extra = 3; value = lead & 0x07; }
        else return false;
        if (i + extra >= length) return false;
        for (size_t n = 1; n <= extra; ++n)
        {
            const unsigned char next = static_cast<unsigned char>(text[i + n]);
            if ((next & 0xC0) != 0x80) return false;
            value = (value << 6) | (next & 0x3F);
        }
        if ((extra == 1 && value < 0x80) ||
            (extra == 2 && value < 0x800) ||
            (extra == 3 && value < 0x10000) ||
            value > 0x10FFFF) return false;
        i += extra + 1;
    }
    return true;
}

std::string g_cachedText;
std::string g_cachedUtf8;
int g_cachedEncoding = -1;

std::string ConvertTextToUtf8(const char *text, size_t length)
{
    if (text == NULL || length == 0) return std::string();
    if (g_cachedEncoding == g_textEncoding &&
        g_cachedText.size() == length &&
        memcmp(g_cachedText.data(), text, length) == 0)
        return g_cachedUtf8;
    std::string result;
    if (g_textEncoding == 1) result = ConvertGbkToUtf8(text, length);
    else if (g_textEncoding == 2 && IsValidUtf8(text, length))
        result.assign(text, length);
    else result = ConvertCp932ToUtf8(text, length);
    g_cachedText.assign(text, length);
    g_cachedUtf8 = result;
    g_cachedEncoding = g_textEncoding;
    return result;
}

const char *ResolveJapaneseFont()
{
    static std::string path;
    static bool resolved;
    if (resolved) return path.empty() ? NULL : path.c_str();
    resolved = true;

    const char *overridePath = getenv("TH095_FONT");
    if (overridePath != NULL && access(overridePath, R_OK) == 0)
    {
        path = overridePath;
        return path.c_str();
    }

    const char *candidates[] = {
        "/system/fonts/NotoSansCJK-Regular.ttc",
        "/system/fonts/NotoSansCJKjp-Regular.otf",
        "/system/fonts/NotoSansCJKsc-Regular.otf",
        "/system/fonts/NotoSansCJKtc-Regular.otf",
        "/system/fonts/DroidSansJapanese.ttf",
        "/system/fonts/DroidSansFallback.ttf",
    };
    for (size_t i = 0; i < sizeof(candidates) / sizeof(candidates[0]); ++i)
    {
        if (access(candidates[i], R_OK) == 0)
        {
            path = candidates[i];
            return path.c_str();
        }
    }
    TH095_ERR("no Japanese system font found");
    return NULL;
}

void PutGdiTextPixel(GdiBitmap *bitmap, int x, int y, COLORREF color, BYTE coverage)
{
    if (bitmap == NULL || x < 0 || y < 0 || x >= bitmap->width || y >= bitmap->height || coverage == 0) return;
    const int red = color & 0xff;
    const int green = (color >> 8) & 0xff;
    const int blue = (color >> 16) & 0xff;
    BYTE *pixel = &bitmap->pixels[y * bitmap->pitch + x * bitmap->bits / 8];
    if (bitmap->bits == 16)
    {
        uint16_t packed;
        memcpy(&packed, pixel, sizeof(packed));
        int oldRed = ((packed >> 10) & 0x1f) * 255 / 31;
        int oldGreen = ((packed >> 5) & 0x1f) * 255 / 31;
        int oldBlue = (packed & 0x1f) * 255 / 31;
        oldRed = (oldRed * (255 - coverage) + red * coverage) / 255;
        oldGreen = (oldGreen * (255 - coverage) + green * coverage) / 255;
        oldBlue = (oldBlue * (255 - coverage) + blue * coverage) / 255;
        packed = static_cast<uint16_t>(((oldRed >> 3) << 10) | ((oldGreen >> 3) << 5) | (oldBlue >> 3));
        memcpy(pixel, &packed, sizeof(packed));
    }
    else if (bitmap->bits == 32)
    {
        pixel[0] = static_cast<BYTE>((pixel[0] * (255 - coverage) + blue * coverage) / 255);
        pixel[1] = static_cast<BYTE>((pixel[1] * (255 - coverage) + green * coverage) / 255);
        pixel[2] = static_cast<BYTE>((pixel[2] * (255 - coverage) + red * coverage) / 255);
        pixel[3] = 0;
    }
}

void *ThreadTrampoline(void *opaque)
{
    ThreadHandle *handle = static_cast<ThreadHandle *>(opaque);
    handle->id = CurrentThreadIdImpl();
    handle->result = handle->start(handle->parameter);
    handle->finished = true;
    return NULL;
}

bool FillFindData(FindHandle *handle, WIN32_FIND_DATAA *data)
{
    if (handle->index >= handle->paths.size())
        return false;
    memset(data, 0, sizeof(*data));
    const std::string &path = handle->paths[handle->index++];
    const char *name = strrchr(path.c_str(), '/');
    strncpy(data->cFileName, name != NULL ? name + 1 : path.c_str(), MAX_PATH - 1);
    struct stat info;
    if (stat(path.c_str(), &info) == 0 && S_ISDIR(info.st_mode))
        data->dwFileAttributes |= FILE_ATTRIBUTE_DIRECTORY;
    return true;
}

// TH10-style touch policy: drag anywhere for relative movement, two fingers
// hold the normal low speed (X), and either black bar is the Z action area
// (hold to charge, release to shoot). The Java overlay owns Esc.
struct TouchState
{
    TouchState() : primary(-1), startX(0), startY(0), lastX(0), lastY(0),
                   analogX(0), analogY(0), analogActive(false),
                   barDown(false), barId(0), barDownTime(0),
                   primaryDownTime(0), tapUntil(0), escapePulse(0) {}
    std::set<SDL_FingerID> fingers;
    SDL_FingerID primary;
    float startX, startY, lastX, lastY;
    float analogX, analogY;
    bool analogActive;
    bool barDown;
    SDL_FingerID barId;
    Uint32 barDownTime;
    Uint32 primaryDownTime;
    Uint32 tapUntil;
    int escapePulse;
};

TouchState g_touch;
int g_handedness = 1; // +1 right-handed (Esc right, Z left), -1 left-handed
int g_cheatMove = 0;
volatile int g_physicalMask = 0;
volatile int g_touchActionMask = 0;
volatile int g_portMenuPaused = 0;
volatile int g_touchGesturesEnabled = 1;
std::string g_patchLanguage;
extern "C" int th095_android_combat_active();

bool ScreenToPicture(float normalizedX, float normalizedY, float *x, float *y, bool *outside)
{
    if (g_window == NULL) return false;
    int drawableWidth = 0, drawableHeight = 0;
    SDL_GL_GetDrawableSize(g_window, &drawableWidth, &drawableHeight);
    if (drawableWidth <= 0 || drawableHeight <= 0) return false;
    const float scale = fminf(drawableWidth / 640.0f, drawableHeight / 480.0f);
    const float width = 640.0f * scale;
    const float height = 480.0f * scale;
    const float left = (drawableWidth - width) * 0.5f;
    const float top = (drawableHeight - height) * 0.5f;
    *x = (normalizedX * drawableWidth - left) / width;
    *y = (normalizedY * drawableHeight - top) / height;
    *outside = *x < 0.0f || *x > 1.0f || *y < 0.0f || *y > 1.0f;
    return true;
}

void HandleTouchEvent(const SDL_Event &event)
{
    if (event.type == SDL_FINGERDOWN)
    {
        float x = 0.0f, y = 0.0f;
        bool outside = false;
        if (!ScreenToPicture(event.tfinger.x, event.tfinger.y, &x, &y, &outside)) return;
        if (outside)
        {
            // Only the black bar opposite the Java Esc button is the Z area;
            // the bar behind Esc is inert. Holding it charges; releasing it
            // takes the shot. Two fingers + this bar gives X + Z.
            const bool actionBar =
                (g_handedness > 0 && x < 0.0f) ||
                (g_handedness < 0 && x > 1.0f);
            if (!actionBar) return;
            g_touch.barDown = true;
            g_touch.barId = event.tfinger.fingerId;
            g_touch.barDownTime = SDL_GetTicks();
            return;
        }
        const SDL_FingerID id = event.tfinger.fingerId;
        g_touch.fingers.insert(id);
        if (g_touch.primary < 0)
        {
            g_touch.primary = id;
            g_touch.startX = g_touch.lastX = x;
            g_touch.startY = g_touch.lastY = y;
            g_touch.analogX = g_touch.analogY = 0.0f;
            g_touch.analogActive = true;
            g_touch.primaryDownTime = SDL_GetTicks();
        }
    }
    else if (event.type == SDL_FINGERMOTION)
    {
        if (event.tfinger.fingerId != g_touch.primary) return;
        float x = 0.0f, y = 0.0f;
        bool outside = false;
        if (!ScreenToPicture(event.tfinger.x, event.tfinger.y, &x, &y, &outside)) return;
        g_touch.analogX += (x - g_touch.lastX) * 640.0f;
        g_touch.analogY += (y - g_touch.lastY) * 480.0f;
        g_touch.lastX = x;
        g_touch.lastY = y;
    }
    else if (event.type == SDL_FINGERUP)
    {
        const SDL_FingerID id = event.tfinger.fingerId;
        // The bar finger is not part of `fingers`. Clear Z on its release even
        // if the backend renumbered the pointer, so a movement finger that is
        // still down keeps working immediately after the shot.
        const bool playfieldFinger =
            g_touch.fingers.find(id) != g_touch.fingers.end();
        if (g_touch.barDown && !playfieldFinger)
        {
            g_touch.barDown = false;
            g_touch.barId = 0;
            return;
        }
        g_touch.fingers.erase(id);
        if (id == g_touch.primary)
        {
            const float dx = (g_touch.lastX - g_touch.startX) * 640.0f;
            const float dy = (g_touch.lastY - g_touch.startY) * 480.0f;
            // A short, stationary tap is a full-screen Z pulse for menus,
            // dialogue and other non-combat screens. Holding still does not
            // charge; the black bar is the charging surface.
            if (g_touch.fingers.empty() &&
                SDL_GetTicks() - g_touch.primaryDownTime < 250 &&
                dx * dx + dy * dy < 24.0f * 24.0f)
                g_touch.tapUntil = SDL_GetTicks() + 140;
            g_touch.primary = -1;
            g_touch.analogActive = false;
            g_touch.analogX = g_touch.analogY = 0.0f;
        }
    }
}

extern "C" bool th095_android_consume_analog_delta(float *deltaX, float *deltaY)
{
    if (deltaX != NULL) *deltaX = g_touch.analogX;
    if (deltaY != NULL) *deltaY = g_touch.analogY;
    g_touch.analogX = g_touch.analogY = 0.0f;
    return g_touch.analogActive;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeTapEsc(JNIEnv *, jclass)
{
    g_touch.escapePulse = 3;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeSetHandedness(JNIEnv *, jclass, jint leftHanded)
{
    g_handedness = leftHanded != 0 ? -1 : 1;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeSetCheatMove(JNIEnv *, jclass, jint enabled)
{
    g_cheatMove = enabled != 0 ? 1 : 0;
}

extern "C" int th095_android_cheat_move()
{
    return g_cheatMove;
}

extern "C" int th095_android_port_menu_paused()
{
    return g_portMenuPaused != 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeSetPhysicalAction(JNIEnv *, jclass,
                                                        jint action, jint down)
{
    if (action < 0 || action >= 9) return;
    const int bit = 1 << action;
    if (down) g_physicalMask |= bit;
    else g_physicalMask &= ~bit;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeSetTouchAction(JNIEnv *, jclass,
                                                     jint action, jint down)
{
    if (action < 0 || action >= 9) return;
    const int bit = 1 << action;
    if (down) g_touchActionMask |= bit;
    else g_touchActionMask &= ~bit;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeClearTouchActions(JNIEnv *, jclass)
{
    g_touchActionMask = 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeClearPhysicalInput(JNIEnv *, jclass)
{
    g_physicalMask = 0;
    g_touch.fingers.clear();
    g_touch.primary = -1;
    g_touch.barDown = false;
    g_touch.barId = 0;
    g_touch.tapUntil = 0;
    g_touch.escapePulse = 0;
    g_touch.analogX = g_touch.analogY = 0.0f;
    g_touch.analogActive = false;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeSetPortMenuPaused(JNIEnv *, jclass, jint paused)
{
    g_portMenuPaused = paused ? 1 : 0;
}

static int ConvertTh15ActionMask(int mask)
{
    int out = 0;
    if (mask & 0x00001) out |= 1 << 4;  // Shot -> Z/photo
    if (mask & 0x00002) out |= 1 << 5;  // Bomb -> X/aim
    if (mask & 0x00008) out |= 1 << 6;  // Focus -> Shift
    if (mask & 0x00100) out |= 1 << 7;  // Pause -> Esc
    if (mask & 0x00010) out |= 1 << 0;  // Up
    if (mask & 0x00020) out |= 1 << 1;  // Down
    if (mask & 0x00040) out |= 1 << 2;  // Left
    if (mask & 0x00080) out |= 1 << 3;  // Right
    if (mask & 0x80000) out |= 1 << 9;  // Confirm -> Enter
    if (mask & 0x00200) out |= 1 << 8;  // Skip -> Ctrl
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeSetHardwareActions(JNIEnv *, jclass, jint mask)
{
    g_physicalMask = ConvertTh15ActionMask(mask);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeSetOverlayActions(JNIEnv *, jclass, jint mask)
{
    g_touchActionMask = ConvertTh15ActionMask(mask);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeSetTouchGesturesEnabled(JNIEnv *, jclass, jint enabled)
{
    g_touchGesturesEnabled = enabled ? 1 : 0;
}

extern "C" JNIEXPORT void JNICALL
 Java_com_zun_th095_GameActivity_nativeSetPortMenuActive(JNIEnv *, jclass, jboolean active)
{
    g_portMenuPaused = active ? 1 : 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeSetPatchLanguage(JNIEnv *env, jclass, jstring language)
{
    g_patchLanguage.clear();
    if (language == NULL) return;
    const char *text = env->GetStringUTFChars(language, NULL);
    if (text != NULL)
    {
        g_patchLanguage = text;
        if (g_patchLanguage == "zh") g_textEncoding = 1;
        else if (g_patchLanguage == "en") g_textEncoding = 2;
        env->ReleaseStringUTFChars(language, text);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_zun_th095_GameActivity_nativeSetTextEncoding(JNIEnv *env, jclass, jstring encoding)
{
    g_textEncoding = 0;
    if (encoding == NULL) return;
    const char *text = env->GetStringUTFChars(encoding, NULL);
    if (text != NULL)
    {
        if (strcmp(text, "gbk") == 0) g_textEncoding = 1;
        else if (strcmp(text, "utf-8") == 0) g_textEncoding = 2;
        env->ReleaseStringUTFChars(encoding, text);
    }
}

extern "C" void *th095_android_read_patch(const char *filename, unsigned int *size)
{
    if (size == NULL) return NULL;
    *size = 0;
    if (filename == NULL || g_patchLanguage.empty() || g_dataDirectory.empty())
        return NULL;
    std::string name(filename);
    while (!name.empty() && (name[0] == '/' || name[0] == '\\')) name.erase(0, 1);
    if (name.empty() || name.find("..") != std::string::npos) return NULL;
    const std::string path =
        g_dataDirectory + "/patches/" + g_patchLanguage + "/" + name;
    FILE *file = fopen(path.c_str(), "rb");
    if (file == NULL) return NULL;
    if (fseek(file, 0, SEEK_END) != 0) { fclose(file); return NULL; }
    const long length = ftell(file);
    if (length <= 0 || length > 64 * 1024 * 1024) { fclose(file); return NULL; }
    rewind(file);
    void *buffer = malloc(static_cast<size_t>(length));
    if (buffer == NULL) { fclose(file); return NULL; }
    const size_t read = fread(buffer, 1, static_cast<size_t>(length), file);
    fclose(file);
    if (read != static_cast<size_t>(length)) { free(buffer); return NULL; }
    *size = static_cast<unsigned int>(length);
    return buffer;
}

void PumpSdlEvents(MSG *message, bool *hasMessage)
{
    *hasMessage = false;
    if (SDL_WasInit(SDL_INIT_VIDEO) == 0)
        return;
    memset(message, 0, sizeof(*message));
    message->hwnd = reinterpret_cast<HWND>(g_window);
    SDL_Event event;
    // Drain touch/controller events without turning each one into a Win32
    // message: the game's loop renders only in the PeekMessage false branch.
    while (SDL_PollEvent(&event))
    {
        HandleTouchEvent(event);
        if (event.type == SDL_QUIT)
        {
            message->message = WM_CLOSE;
            *hasMessage = true;
            return;
        }
        if (event.type == SDL_WINDOWEVENT &&
            event.window.event == SDL_WINDOWEVENT_FOCUS_GAINED)
        {
            message->message = WM_ACTIVATEAPP;
            message->wParam = TRUE;
            *hasMessage = true;
            return;
        }
        if (event.type == SDL_WINDOWEVENT &&
            event.window.event == SDL_WINDOWEVENT_FOCUS_LOST)
        {
            g_touch.fingers.clear();
            g_touch.primary = -1;
            g_touch.barDown = false;
            g_touch.barId = 0;
            g_touch.tapUntil = 0;
            message->message = WM_ACTIVATEAPP;
            message->wParam = FALSE;
            *hasMessage = true;
            return;
        }
        if (event.type == SDL_APP_WILLENTERBACKGROUND)
        {
            g_touch.fingers.clear();
            g_touch.primary = -1;
            g_touch.barDown = false;
            g_touch.barId = 0;
            g_touch.tapUntil = 0;
        }
    }
}

void FillKeyboard(BYTE *state, bool directInput)
{
    memset(state, 0, 256);
    SDL_PumpEvents();
    const Uint8 *keys = SDL_GetKeyboardState(NULL);
#define MAP_KEY(win, sdl) state[(win)] = keys[(sdl)] ? 0x80 : 0
    if (directInput)
    {
        MAP_KEY(DIK_UP, SDL_SCANCODE_UP); MAP_KEY(DIK_DOWN, SDL_SCANCODE_DOWN);
        MAP_KEY(DIK_LEFT, SDL_SCANCODE_LEFT); MAP_KEY(DIK_RIGHT, SDL_SCANCODE_RIGHT);
        MAP_KEY(DIK_NUMPAD1, SDL_SCANCODE_KP_1); MAP_KEY(DIK_NUMPAD2, SDL_SCANCODE_KP_2);
        MAP_KEY(DIK_NUMPAD3, SDL_SCANCODE_KP_3); MAP_KEY(DIK_NUMPAD4, SDL_SCANCODE_KP_4);
        MAP_KEY(DIK_NUMPAD6, SDL_SCANCODE_KP_6); MAP_KEY(DIK_NUMPAD7, SDL_SCANCODE_KP_7);
        MAP_KEY(DIK_NUMPAD8, SDL_SCANCODE_KP_8); MAP_KEY(DIK_NUMPAD9, SDL_SCANCODE_KP_9);
        MAP_KEY(DIK_HOME, SDL_SCANCODE_HOME); MAP_KEY(DIK_P, SDL_SCANCODE_P);
        MAP_KEY(DIK_D, SDL_SCANCODE_D); MAP_KEY(DIK_Z, SDL_SCANCODE_Z); MAP_KEY(DIK_X, SDL_SCANCODE_X);
        MAP_KEY(DIK_LSHIFT, SDL_SCANCODE_LSHIFT); MAP_KEY(DIK_RSHIFT, SDL_SCANCODE_RSHIFT);
        MAP_KEY(DIK_ESCAPE, SDL_SCANCODE_ESCAPE); MAP_KEY(DIK_LCONTROL, SDL_SCANCODE_LCTRL);
        MAP_KEY(DIK_RCONTROL, SDL_SCANCODE_RCTRL); MAP_KEY(DIK_Q, SDL_SCANCODE_Q);
        MAP_KEY(DIK_S, SDL_SCANCODE_S); MAP_KEY(DIK_R, SDL_SCANCODE_R); MAP_KEY(DIK_RETURN, SDL_SCANCODE_RETURN);
    }
    else
    {
        MAP_KEY(VK_UP, SDL_SCANCODE_UP); MAP_KEY(VK_DOWN, SDL_SCANCODE_DOWN);
        MAP_KEY(VK_LEFT, SDL_SCANCODE_LEFT); MAP_KEY(VK_RIGHT, SDL_SCANCODE_RIGHT);
        MAP_KEY(VK_NUMPAD1, SDL_SCANCODE_KP_1); MAP_KEY(VK_NUMPAD2, SDL_SCANCODE_KP_2);
        MAP_KEY(VK_NUMPAD3, SDL_SCANCODE_KP_3); MAP_KEY(VK_NUMPAD4, SDL_SCANCODE_KP_4);
        MAP_KEY(VK_NUMPAD6, SDL_SCANCODE_KP_6); MAP_KEY(VK_NUMPAD7, SDL_SCANCODE_KP_7);
        MAP_KEY(VK_NUMPAD8, SDL_SCANCODE_KP_8); MAP_KEY(VK_NUMPAD9, SDL_SCANCODE_KP_9);
        MAP_KEY(VK_HOME, SDL_SCANCODE_HOME); MAP_KEY('P', SDL_SCANCODE_P); MAP_KEY('D', SDL_SCANCODE_D);
        MAP_KEY('Z', SDL_SCANCODE_Z); MAP_KEY('X', SDL_SCANCODE_X); MAP_KEY(VK_SHIFT, SDL_SCANCODE_LSHIFT);
        MAP_KEY(VK_ESCAPE, SDL_SCANCODE_ESCAPE); MAP_KEY(VK_CONTROL, SDL_SCANCODE_LCTRL);
        MAP_KEY('Q', SDL_SCANCODE_Q); MAP_KEY('S', SDL_SCANCODE_S); MAP_KEY('R', SDL_SCANCODE_R);
        MAP_KEY(VK_RETURN, SDL_SCANCODE_RETURN);
    }
#undef MAP_KEY
    // TH10-style touch: the first finger is a floating movement anchor, a
    // touch/release pulse is Z (photo), two fingers hold X (aim), and the Java
    // overlay/black-bar tap supplies Escape.
    // Two fingers hold X (normal low speed). A third finger anywhere in the
    // playfield adds Z, giving the TH095 third speed (X + Z). Outside combat a
    // short tap is full-screen Z; in combat only the action bar/third finger
    // can provide Z (movement taps stay movement).
    if (g_touch.barDown && SDL_GetTicks() - g_touch.barDownTime > 30000)
    {
        g_touch.barDown = false;
        g_touch.barId = 0;
    }
    const bool combat = th095_android_combat_active() != 0;
    const bool tapFire = !combat &&
        static_cast<Sint32>(SDL_GetTicks() - g_touch.tapUntil) < 0;
    bool fire = g_touch.barDown || g_touch.fingers.size() >= 3 || tapFire;
    bool aim = g_touch.fingers.size() >= 2;
    bool escape = g_touch.escapePulse > 0;
    if (g_touch.escapePulse > 0) --g_touch.escapePulse;
    bool left = false, right = false, up = false, down = false;
    if (g_touch.primary >= 0)
    {
        const float dx = (g_touch.lastX - g_touch.startX) * 640.0f;
        const float dy = (g_touch.lastY - g_touch.startY) * 480.0f;
        left = dx < -16.0f; right = dx > 16.0f;
        up = dy < -16.0f; down = dy > 16.0f;
    }
    if (!g_touchGesturesEnabled)
    {
        left = right = up = down = false;
        fire = aim = escape = false;
    }
    if (directInput)
    {
        if (up) state[DIK_UP] = 0x80;
        if (down) state[DIK_DOWN] = 0x80;
        if (left) state[DIK_LEFT] = 0x80;
        if (right) state[DIK_RIGHT] = 0x80;
        if (fire) state[DIK_Z] = 0x80;
        if (aim) state[DIK_X] = 0x80;
        if (escape) state[DIK_ESCAPE] = 0x80;
    }
    else
    {
        if (up) state[VK_UP] = 0x80;
        if (down) state[VK_DOWN] = 0x80;
        if (left) state[VK_LEFT] = 0x80;
        if (right) state[VK_RIGHT] = 0x80;
        if (fire) state['Z'] = 0x80;
        if (aim) state['X'] = 0x80;
        if (escape) state[VK_ESCAPE] = 0x80;
    }
    // Physical keys are opt-in and injected by the Android port menu. ESC is
    // handled in Java as a tap pulse / long-press menu trigger.
    const int physical = g_physicalMask | g_touchActionMask;
    if (directInput)
    {
        if (physical & (1 << 0)) state[DIK_UP] = 0x80;
        if (physical & (1 << 1)) state[DIK_DOWN] = 0x80;
        if (physical & (1 << 2)) state[DIK_LEFT] = 0x80;
        if (physical & (1 << 3)) state[DIK_RIGHT] = 0x80;
        if (physical & (1 << 4)) state[DIK_Z] = 0x80;
        if (physical & (1 << 5)) state[DIK_X] = 0x80;
        if (physical & (1 << 6)) state[DIK_LSHIFT] = 0x80;
        if (physical & (1 << 7)) state[DIK_ESCAPE] = 0x80;
        if (physical & (1 << 8)) state[DIK_LCONTROL] = 0x80;
        if (physical & (1 << 9)) state[DIK_RETURN] = 0x80;
    }
    else
    {
        if (physical & (1 << 0)) state[VK_UP] = 0x80;
        if (physical & (1 << 1)) state[VK_DOWN] = 0x80;
        if (physical & (1 << 2)) state[VK_LEFT] = 0x80;
        if (physical & (1 << 3)) state[VK_RIGHT] = 0x80;
        if (physical & (1 << 4)) state['Z'] = 0x80;
        if (physical & (1 << 5)) state['X'] = 0x80;
        if (physical & (1 << 6)) state[VK_SHIFT] = 0x80;
        if (physical & (1 << 7)) state[VK_ESCAPE] = 0x80;
        if (physical & (1 << 8)) state[VK_CONTROL] = 0x80;
        if (physical & (1 << 9)) state[VK_RETURN] = 0x80;
    }
}
} // namespace

extern "C" void th095_android_release_level_memory()
{
    // Called after PhotoGameTask deletion (every completed/aborted level).
    // Drop per-frame text caches first, then ask bionic to purge free pages.
    // mallopt(M_PURGE) exists from API 26; older Android versions simply skip.
    g_cachedText.clear();
    g_cachedUtf8.clear();
    g_cachedEncoding = -1;
    typedef int (*MalloptFn)(int, int);
    static MalloptFn malloptFn = (MalloptFn)dlsym(RTLD_DEFAULT, "mallopt");
    if (malloptFn != NULL)
    {
        malloptFn(-101 /* M_PURGE */, 0);
    }
}

extern "C" SDL_Window *th08_linux_get_window() { return g_window; }

extern "C" {
HANDLE CreateFileA(LPCSTR path, DWORD access, DWORD, LPVOID, DWORD disposition, DWORD, HANDLE)
{
    if (path == NULL) return INVALID_HANDLE_VALUE;
    std::string native(path);
    if (native.size() >= 3 && native[0] == 'Z' && native[1] == ':')
        native.erase(0, 2);
    for (size_t i = 0; i < native.size(); ++i)
        if (native[i] == '\\') native[i] = '/';
    int flags = (access & (GENERIC_WRITE | FILE_APPEND_DATA)) ? O_WRONLY : O_RDONLY;
    if ((access & GENERIC_READ) && (access & GENERIC_WRITE)) flags = O_RDWR;
    if (access & FILE_APPEND_DATA) flags |= O_APPEND;
    if (disposition == CREATE_ALWAYS) flags |= O_CREAT | O_TRUNC;
    if (disposition == OPEN_ALWAYS) flags |= O_CREAT;
    int fd = open(native.c_str(), flags, 0666);
    if (fd < 0) { g_lastError = errno; return INVALID_HANDLE_VALUE; }
    return new FileHandle(fd);
}

HANDLE CreateFileW(LPCWSTR path, DWORD access, DWORD share, LPVOID security, DWORD disposition, DWORD attrs, HANDLE templ)
{
    char converted[PATH_MAX];
    if (wcstombs(converted, path, sizeof(converted) - 1) == static_cast<size_t>(-1))
        return INVALID_HANDLE_VALUE;
    converted[sizeof(converted) - 1] = 0;
    return CreateFileA(converted, access, share, security, disposition, attrs, templ);
}

BOOL ReadFile(HANDLE raw, LPVOID data, DWORD size, LPDWORD readSize, LPVOID)
{
    if (raw == INVALID_HANDLE_VALUE || raw == NULL) return FALSE;
    ssize_t result = read(static_cast<FileHandle *>(raw)->fd, data, size);
    if (readSize != NULL) *readSize = result < 0 ? 0 : static_cast<DWORD>(result);
    return result >= 0;
}

BOOL WriteFile(HANDLE raw, LPCVOID data, DWORD size, LPDWORD written, LPVOID)
{
    if (raw == INVALID_HANDLE_VALUE || raw == NULL) return FALSE;
    ssize_t result = write(static_cast<FileHandle *>(raw)->fd, data, size);
    if (written != NULL) *written = result < 0 ? 0 : static_cast<DWORD>(result);
    return result >= 0;
}

DWORD SetFilePointer(HANDLE raw, LONG offset, LONG *, DWORD origin)
{
    int whence = origin == FILE_BEGIN ? SEEK_SET : origin == FILE_CURRENT ? SEEK_CUR : SEEK_END;
    off_t result = lseek(static_cast<FileHandle *>(raw)->fd, offset, whence);
    return result < 0 ? static_cast<DWORD>(-1) : static_cast<DWORD>(result);
}

DWORD GetFileSize(HANDLE raw, LPDWORD high)
{
    struct stat info;
    if (fstat(static_cast<FileHandle *>(raw)->fd, &info) != 0) return static_cast<DWORD>(-1);
    if (high != NULL) *high = static_cast<DWORD>(static_cast<unsigned long long>(info.st_size) >> 32);
    return static_cast<DWORD>(info.st_size);
}

BOOL CloseHandle(HANDLE raw)
{
    if (raw == NULL || raw == INVALID_HANDLE_VALUE) return FALSE;
    LinuxHandle *handle = static_cast<LinuxHandle *>(raw);
    if (handle->kind == HANDLE_THREAD)
    {
        ThreadHandle *thread = static_cast<ThreadHandle *>(handle);
        if (!thread->finished) return TRUE;
        if (!thread->joined) pthread_join(thread->thread, NULL);
    }
    delete handle;
    return TRUE;
}

BOOL FlushFileBuffers(HANDLE raw) { return fsync(static_cast<FileHandle *>(raw)->fd) == 0; }
BOOL DeleteFileA(LPCSTR path) { return unlink(path) == 0; }

DWORD GetFileAttributesW(LPCWSTR path)
{
    char converted[PATH_MAX];
    if (wcstombs(converted, path, sizeof(converted) - 1) == static_cast<size_t>(-1)) return INVALID_FILE_ATTRIBUTES;
    struct stat info;
    if (stat(converted, &info) != 0) return INVALID_FILE_ATTRIBUTES;
    return S_ISDIR(info.st_mode) ? FILE_ATTRIBUTE_DIRECTORY : FILE_ATTRIBUTE_NORMAL;
}

BOOL SetCurrentDirectoryW(LPCWSTR path)
{
    char converted[PATH_MAX];
    if (wcstombs(converted, path, sizeof(converted) - 1) == static_cast<size_t>(-1)) return FALSE;
    return chdir(converted) == 0;
}

static bool WildcardMatch(const char *pattern, const char *name)
{
    while (*pattern != '\0')
    {
        if (*pattern == '*')
        {
            while (*pattern == '*') ++pattern;
            if (*pattern == '\0') return true;
            for (const char *cursor = name; ; ++cursor)
            {
                if (WildcardMatch(pattern, cursor)) return true;
                if (*cursor == '\0') return false;
            }
        }
        if (*pattern == '?')
        {
            if (*name == '\0') return false;
            ++pattern;
            ++name;
            continue;
        }
        if (*pattern != *name) return false;
        ++pattern;
        ++name;
    }
    return *name == '\0';
}

HANDLE FindFirstFileA(LPCSTR pattern, WIN32_FIND_DATAA *data)
{
    if (pattern == NULL) return INVALID_HANDLE_VALUE;
    std::string patternText(pattern);
    const size_t slash = patternText.find_last_of('/');
    const std::string directory = slash == std::string::npos
        ? "." : (slash == 0 ? "/" : patternText.substr(0, slash));
    const std::string mask = slash == std::string::npos
        ? patternText : patternText.substr(slash + 1);
    DIR *dir = opendir(directory.c_str());
    if (dir == NULL) return INVALID_HANDLE_VALUE;

    FindHandle *handle = new FindHandle();
    struct dirent *entry;
    while ((entry = readdir(dir)) != NULL)
    {
        if (strcmp(entry->d_name, ".") == 0 || strcmp(entry->d_name, "..") == 0)
            continue;
        if (!WildcardMatch(mask.c_str(), entry->d_name)) continue;
        if (directory == ".")
            handle->paths.push_back(entry->d_name);
        else
            handle->paths.push_back(directory + "/" + entry->d_name);
    }
    closedir(dir);
    std::sort(handle->paths.begin(), handle->paths.end());
    if (!FillFindData(handle, data)) { delete handle; return INVALID_HANDLE_VALUE; }
    return handle;
}

BOOL FindNextFileA(HANDLE raw, WIN32_FIND_DATAA *data) { return FillFindData(static_cast<FindHandle *>(raw), data); }
BOOL FindClose(HANDLE raw)
{
    if (raw == NULL || raw == INVALID_HANDLE_VALUE)
        return FALSE;
    LinuxHandle *handle = static_cast<LinuxHandle *>(raw);
    if (handle->kind != HANDLE_FIND)
        return FALSE;
    delete static_cast<FindHandle *>(handle);
    return TRUE;
}
void Sleep(DWORD milliseconds) { usleep(static_cast<useconds_t>(milliseconds) * 1000); }

DWORD timeGetTime(void)
{
    struct timeval value; gettimeofday(&value, NULL);
    return static_cast<DWORD>(value.tv_sec * 1000ULL + value.tv_usec / 1000);
}

BOOL QueryPerformanceFrequency(LARGE_INTEGER *value) { value->QuadPart = 1000000; return TRUE; }
BOOL QueryPerformanceCounter(LARGE_INTEGER *value)
{
    struct timeval time; gettimeofday(&time, NULL);
    value->QuadPart = time.tv_sec * 1000000LL + time.tv_usec; return TRUE;
}
DWORD GetCurrentThreadId(void) { return CurrentThreadIdImpl(); }

HANDLE CreateThread(LPVOID, size_t, LPTHREAD_START_ROUTINE start, LPVOID parameter, DWORD, LPDWORD id)
{
    ThreadHandle *handle = new ThreadHandle(); handle->start = start; handle->parameter = parameter;
    if (pthread_create(&handle->thread, NULL, ThreadTrampoline, handle) != 0) { delete handle; return NULL; }
    while (handle->id == 0) sched_yield();
    if (id != NULL) *id = handle->id;
    return handle;
}

BOOL PostThreadMessageA(DWORD id, UINT message, WPARAM wparam, LPARAM lparam)
{
    MSG value; memset(&value, 0, sizeof(value)); value.message = message; value.wParam = wparam; value.lParam = lparam;
    pthread_mutex_lock(&g_messageMutex); g_threadMessages[id].push_back(value); pthread_mutex_unlock(&g_messageMutex);
    return TRUE;
}

DWORD WaitForSingleObject(HANDLE raw, DWORD timeout)
{
    // A null wait in SoundPlayer::JoinThread means the second worker was not
    // launched; report WAIT_FAILED instead of dereferencing a non-handle.
    if (raw == NULL || raw == INVALID_HANDLE_VALUE) return static_cast<DWORD>(-1);
    LinuxHandle *base = static_cast<LinuxHandle *>(raw);
    DWORD start = timeGetTime();
    for (;;)
    {
        if (base->kind == HANDLE_THREAD && static_cast<ThreadHandle *>(base)->finished) return WAIT_OBJECT_0;
        if (base->kind == HANDLE_EVENT)
        {
            EventHandle *event = static_cast<EventHandle *>(base);
            pthread_mutex_lock(&event->mutex);
            if (event->signaled)
            {
                if (!event->manual) event->signaled = false;
                pthread_mutex_unlock(&event->mutex); return WAIT_OBJECT_0;
            }
            pthread_mutex_unlock(&event->mutex);
        }
        if (timeout != INFINITE && timeGetTime() - start >= timeout) return WAIT_TIMEOUT;
        usleep(1000);
    }
}

DWORD MsgWaitForMultipleObjects(DWORD count, const HANDLE *handles, BOOL, DWORD timeout, DWORD)
{
    DWORD start = timeGetTime();
    for (;;)
    {
        for (DWORD i = 0; i < count; ++i) if (WaitForSingleObject(handles[i], 0) == WAIT_OBJECT_0) return i;
        pthread_mutex_lock(&g_messageMutex);
        bool hasMessages = !g_threadMessages[CurrentThreadIdImpl()].empty();
        pthread_mutex_unlock(&g_messageMutex);
        if (hasMessages) return count;
        if (timeout != INFINITE && timeGetTime() - start >= timeout) return WAIT_TIMEOUT;
        usleep(1000);
    }
}

HANDLE CreateEventA(LPVOID, BOOL manual, BOOL initial, LPCSTR) { return new EventHandle(manual != FALSE, initial != FALSE); }
BOOL SetEvent(HANDLE raw)
{
    EventHandle *event = static_cast<EventHandle *>(raw); pthread_mutex_lock(&event->mutex);
    event->signaled = true; pthread_cond_broadcast(&event->condition); pthread_mutex_unlock(&event->mutex); return TRUE;
}
UINT_PTR SetTimer(HWND, UINT_PTR id, UINT, void *) { return id != 0 ? id : 1; }
BOOL KillTimer(HWND, UINT_PTR) { return TRUE; }
HANDLE CreateMutexA(LPVOID, BOOL, LPCSTR) { g_lastError = 0; return new MutexHandle(); }
DWORD GetLastError(void) { return g_lastError; }
void InitializeCriticalSection(CRITICAL_SECTION *value) { pthread_mutex_init(&value->mutex, NULL); }
void DeleteCriticalSection(CRITICAL_SECTION *value) { pthread_mutex_destroy(&value->mutex); }
void EnterCriticalSection(CRITICAL_SECTION *value) { pthread_mutex_lock(&value->mutex); }
void LeaveCriticalSection(CRITICAL_SECTION *value) { pthread_mutex_unlock(&value->mutex); }

BOOL PeekMessageA(MSG *message, HWND, UINT, UINT, UINT)
{
    pthread_mutex_lock(&g_messageMutex);
    std::vector<MSG> &queue = g_threadMessages[CurrentThreadIdImpl()];
    if (!queue.empty()) { *message = queue.front(); queue.erase(queue.begin()); pthread_mutex_unlock(&g_messageMutex); return TRUE; }
    pthread_mutex_unlock(&g_messageMutex);
    bool hasMessage; PumpSdlEvents(message, &hasMessage); return hasMessage;
}
BOOL TranslateMessage(const MSG *) { return TRUE; }
LRESULT DispatchMessageA(const MSG *message) { return g_windowProcedure != NULL ? g_windowProcedure(message->hwnd, message->message, message->wParam, message->lParam) : 0; }
LRESULT DefWindowProcA(HWND, UINT, WPARAM, LPARAM) { return 0; }
BOOL RegisterClassA(const WNDCLASSA *value) { g_windowProcedure = value->lpfnWndProc; return TRUE; }

HWND CreateWindowExA(DWORD, LPCSTR, LPCSTR title, DWORD style, int, int, int width, int height, HWND, HANDLE, HINSTANCE, LPVOID)
{
    if (SDL_Init(SDL_INIT_VIDEO) != 0)
    { TH095_ERR("SDL_Init failed: %s", SDL_GetError()); return NULL; }
    SDL_GL_SetAttribute(SDL_GL_DOUBLEBUFFER, 1);
    SDL_GL_SetAttribute(SDL_GL_DEPTH_SIZE, 24);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_ES);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 0);
    Uint32 flags = SDL_WINDOW_OPENGL | SDL_WINDOW_SHOWN | SDL_WINDOW_FULLSCREEN;
    (void)style;
    if (width <= 0) width = 640;
    if (height <= 0) height = 480;
    if (g_window != NULL) SDL_DestroyWindow(g_window);
    g_window = SDL_CreateWindow("Touhou Bunkachou", SDL_WINDOWPOS_CENTERED, SDL_WINDOWPOS_CENTERED,
                                width, height, flags);
    if (g_window == NULL) TH095_ERR("SDL_CreateWindow failed: %s", SDL_GetError());
    return reinterpret_cast<HWND>(g_window);
}

BOOL DestroyWindow(HWND) { if (g_window != NULL) SDL_DestroyWindow(g_window); g_window = NULL; SDL_Quit(); return TRUE; }
BOOL ShowWindow(HWND, int) { return TRUE; }
BOOL MoveWindow(HWND, int, int, int, int, BOOL) { return TRUE; }
int ShowCursor(BOOL show) { return SDL_ShowCursor(show ? SDL_ENABLE : SDL_DISABLE); }
HCURSOR SetCursor(HCURSOR value) { return value; }
HCURSOR LoadCursorA(HINSTANCE, LPCSTR) { return reinterpret_cast<HCURSOR>(1); }
HGDIOBJ GetStockObject(int) { return NULL; }
int GetSystemMetrics(int metric) { return metric == SM_CYCAPTION ? 24 : 4; }
BOOL SystemParametersInfoA(UINT, UINT, PVOID value, UINT) { if (value != NULL) *static_cast<BOOL *>(value) = FALSE; return TRUE; }
HWND GetForegroundWindow(void) { return reinterpret_cast<HWND>(g_window); }
DWORD GetWindowThreadProcessId(HWND, LPDWORD process) { if (process != NULL) *process = getpid(); return GetCurrentThreadId(); }
BOOL AttachThreadInput(DWORD, DWORD, BOOL) { return TRUE; }
HWND SetActiveWindow(HWND window) { if (g_window != NULL) SDL_RaiseWindow(g_window); return window; }
LONG GetWindowLongA(HWND, int) { return 0; }
BOOL WINNLSEnableIME(HWND, BOOL) { return TRUE; }
BOOL GetKeyboardState(BYTE *state) { FillKeyboard(state, false); return TRUE; }
BOOL SetKeyboardState(const BYTE *) { return TRUE; }
int MessageBoxA(HWND, LPCSTR, LPCSTR, UINT) { return 0; }
int MessageBoxW(HWND, LPCWSTR, LPCWSTR, UINT) { return 0; }

DWORD GetModuleFileNameA(HMODULE, LPSTR buffer, DWORD size)
{
    if (buffer == NULL || size == 0) return 0;
    if (!g_dataDirectory.empty())
    {
        // CPbgFile::GetFullFilePath looks for a backslash and then strips the
        // last component; return a Win32-shaped Z: path so that works and
        // CreateFileA can translate it back to the POSIX data directory.
        std::string module = g_dataDirectory + "/th095.exe";
        for (size_t index = 0; index < module.size(); ++index)
            if (module[index] == '/') module[index] = '\\';
        const int count = snprintf(buffer, size, "Z:%s", module.c_str());
        return count > 0 ? static_cast<DWORD>(count) : 0;
    }
    ssize_t count = readlink("/proc/self/exe", buffer, size - 1);
    if (count < 0) return 0;
    buffer[count] = 0;
    return static_cast<DWORD>(count);
}
DWORD GetConsoleTitleA(LPSTR buffer, DWORD size) { if (size) buffer[0] = 0; return 0; }
void GetStartupInfoA(STARTUPINFOA *value) { DWORD size = value->cb; memset(value, 0, size); value->cb = size; }
int MultiByteToWideChar(UINT, DWORD, LPCSTR source, int sourceSize, LPWSTR dest, int destSize)
{
    size_t result = mbstowcs(dest, source, destSize); return result == static_cast<size_t>(-1) ? 0 : static_cast<int>(result + (sourceSize < 0));
}
DWORD FormatMessageA(DWORD flags, LPCVOID, DWORD error, DWORD, LPSTR buffer, DWORD size, va_list *)
{
    const char *message = strerror(error); if (flags & FORMAT_MESSAGE_ALLOCATE_BUFFER) *reinterpret_cast<char **>(buffer) = strdup(message);
    else if (size) { strncpy(buffer, message, size - 1); buffer[size - 1] = 0; } return strlen(message);
}
LPVOID LocalFree(LPVOID value) { free(value); return NULL; }
HGLOBAL GlobalAlloc(UINT, size_t size) { return calloc(1, size); }
HGLOBAL GlobalFree(HGLOBAL value) { free(value); return NULL; }
HMODULE LoadLibraryA(LPCSTR path) { return dlopen(path, RTLD_NOW); }
void *GetProcAddress(HMODULE module, LPCSTR name) { return dlsym(module, name); }
HDC CreateCompatibleDC(HDC) { return new GdiDc(); }
BOOL DeleteDC(HDC value) { delete static_cast<GdiDc *>(value); return TRUE; }
HGDIOBJ SelectObject(HDC dcRaw, HGDIOBJ objectRaw)
{
    if (dcRaw == NULL || objectRaw == NULL) return NULL;
    GdiDc *dc = static_cast<GdiDc *>(dcRaw);
    GdiObject *object = static_cast<GdiObject *>(objectRaw);
    if (object->kind == GdiObject::BITMAP)
    {
        GdiBitmap *old = dc->bitmap;
        dc->bitmap = static_cast<GdiBitmap *>(object);
        return old;
    }
    GdiFont *old = dc->font;
    dc->font = static_cast<GdiFont *>(object);
    return old;
}
BOOL DeleteObject(HGDIOBJ value) { delete static_cast<GdiObject *>(value); return TRUE; }
int SetBkMode(HDC, int mode) { return mode; }
COLORREF SetTextColor(HDC raw, COLORREF color) { GdiDc *dc = static_cast<GdiDc *>(raw); COLORREF old = dc->color; dc->color = color; return old; }
bool EnsureFreeType()
{
    if (g_freetype != NULL) return true;
    if (FT_Init_FreeType(&g_freetype) != 0)
    {
        TH095_ERR("FreeType initialization failed");
        g_freetype = NULL;
        return false;
    }
    return true;
}

void DecodeUtf8(const std::string &text, std::vector<uint32_t> &codepoints)
{
    size_t index = 0;
    while (index < text.size())
    {
        const unsigned char lead = static_cast<unsigned char>(text[index]);
        uint32_t value;
        size_t extra;
        if (lead < 0x80) { value = lead; extra = 0; }
        else if ((lead & 0xe0) == 0xc0) { value = lead & 0x1f; extra = 1; }
        else if ((lead & 0xf0) == 0xe0) { value = lead & 0x0f; extra = 2; }
        else if ((lead & 0xf8) == 0xf0) { value = lead & 0x07; extra = 3; }
        else { ++index; continue; }
        if (index + extra >= text.size()) break;
        bool valid = true;
        for (size_t i = 1; i <= extra; ++i)
        {
            const unsigned char next = static_cast<unsigned char>(text[index + i]);
            if ((next & 0xc0) != 0x80) { valid = false; break; }
            value = (value << 6) | (next & 0x3f);
        }
        if (valid) codepoints.push_back(value);
        index += extra + 1;
    }
}

HFONT CreateFontA(int height, int, int, int, int weight, DWORD, DWORD, DWORD, DWORD, DWORD, DWORD, DWORD, DWORD, LPCSTR)
{
    const char *path = ResolveJapaneseFont();
    if (path == NULL || !EnsureFreeType()) return new GdiFont();
    FT_Face face = NULL;
    if (FT_New_Face(g_freetype, path, 0, &face) != 0)
    {
        TH095_ERR("unable to load Japanese font %s", path);
        return new GdiFont();
    }
    int pixelHeight = height < 0 ? -height : height;
    if (pixelHeight <= 0) pixelHeight = 16;
    if (FT_Set_Pixel_Sizes(face, 0, static_cast<FT_UInt>(pixelHeight)) != 0)
    {
        FT_Done_Face(face);
        return new GdiFont();
    }
    return new GdiFont(face, pixelHeight, weight >= FW_SEMIBOLD);
}
HBITMAP CreateDIBSection(HDC, const void *infoRaw, UINT, VOID **pixels, HANDLE, DWORD)
{
    const BITMAPINFO *info = static_cast<const BITMAPINFO *>(infoRaw); GdiBitmap *bitmap = new GdiBitmap(info->bmiHeader.biWidth, info->bmiHeader.biHeight, info->bmiHeader.biBitCount);
    *pixels = bitmap->pixels.empty() ? NULL : &bitmap->pixels[0]; return bitmap;
}
BOOL TextOutA(HDC dcRaw, int x, int y, LPCSTR text, int length)
{
    if (dcRaw == NULL || text == NULL || length <= 0) return FALSE;
    GdiDc *dc = static_cast<GdiDc *>(dcRaw);
    if (dc->bitmap == NULL || dc->font == NULL || dc->font->face == NULL) return FALSE;

    std::string utf8 = ConvertTextToUtf8(text, static_cast<size_t>(length));
    std::vector<uint32_t> codepoints;
    DecodeUtf8(utf8, codepoints);

    FT_Face face = dc->font->face;
    const int baseline = y + static_cast<int>((face->size->metrics.ascender + 63) >> 6);
    int penX = x;
    for (size_t index = 0; index < codepoints.size(); ++index)
    {
        const uint32_t code = codepoints[index];
        if (code == '\r') continue;
        if (code == '\n') { penX = x; continue; }
        if (FT_Load_Char(face, code, FT_LOAD_RENDER | FT_LOAD_TARGET_LIGHT) != 0) continue;
        FT_GlyphSlot slot = face->glyph;
        if (dc->font->bold && slot->format == FT_GLYPH_FORMAT_BITMAP)
            FT_GlyphSlot_Embolden(slot);
        const FT_Bitmap &bitmap = slot->bitmap;
        const int left = penX + slot->bitmap_left;
        const int top = baseline - slot->bitmap_top;
        for (unsigned int row = 0; row < bitmap.rows; ++row)
        {
            const unsigned char *source = bitmap.buffer + row * bitmap.pitch;
            for (unsigned int column = 0; column < bitmap.width; ++column)
                PutGdiTextPixel(dc->bitmap, left + static_cast<int>(column),
                                top + static_cast<int>(row), dc->color, source[column]);
        }
        penX += static_cast<int>(slot->advance.x >> 6);
    }
    return TRUE;
}
HRESULT CoInitialize(LPVOID) { return S_OK; }
void CoUninitialize(void) {}
HRESULT CoCreateInstance(REFGUID, LPVOID, DWORD, REFIID, LPVOID *) { return E_NOTIMPL; }
} // extern C

extern const GUID CLSID_ShellLink = {0};
extern const GUID IID_IShellLink = {1};
extern const GUID IID_IPersistFile = {2};
const GUID GUID_NULL = {0};
const GUID IID_IDirectSoundNotify = {3};
const GUID IID_IDirectInput8A = {4};
const GUID GUID_SysKeyboard = {5};
const GUID DIPROP_RANGE = {6};
const DIDATAFORMAT c_dfDIKeyboard = {sizeof(DIDATAFORMAT)};
const DIDATAFORMAT c_dfDIJoystick = {sizeof(DIDATAFORMAT)};

MMRESULT timeGetDevCaps(TIMECAPS *caps, UINT) { caps->wPeriodMin = 1; caps->wPeriodMax = 1000; return 0; }
MMRESULT timeBeginPeriod(UINT) { return 0; }
MMRESULT timeEndPeriod(UINT) { return 0; }
UINT timeSetEvent(UINT, UINT, LPTIMECALLBACK, DWORD_PTR, UINT) { static UINT id = 1; return id++; }
MMRESULT timeKillEvent(UINT) { return 0; }
MMRESULT midiOutOpen(HMIDIOUT *handle, UINT, DWORD_PTR, DWORD_PTR, DWORD) { *handle = reinterpret_cast<HMIDIOUT>(1); return 0; }
MMRESULT midiOutClose(HMIDIOUT) { return 0; }
MMRESULT midiOutReset(HMIDIOUT) { return 0; }
MMRESULT midiOutPrepareHeader(HMIDIOUT, LPMIDIHDR, UINT) { return 0; }
MMRESULT midiOutUnprepareHeader(HMIDIOUT, LPMIDIHDR, UINT) { return 0; }
MMRESULT midiOutLongMsg(HMIDIOUT, LPMIDIHDR header, UINT) { header->dwFlags |= 1; return 0; }
MMRESULT midiOutShortMsg(HMIDIOUT, DWORD) { return 0; }
MMRESULT joyGetPosEx(UINT, JOYINFOEX *) { return 1; }
MMRESULT joyGetDevCapsA(UINT_PTR, JOYCAPSA *caps, UINT) { memset(caps, 0, sizeof(*caps)); caps->wXmax = caps->wYmax = 65535; return 1; }

class LinuxInputDevice : public IDirectInputDevice8A
{
  public:
    explicit LinuxInputDevice(bool keyboard_) : refs(1), keyboard(keyboard_) {}
    ULONG Release() { if (--refs == 0) { delete this; return 0; } return refs; }
    HRESULT GetCapabilities(DIDEVCAPS *caps) { caps->dwAxes = keyboard ? 0 : 2; caps->dwButtons = keyboard ? 0 : 32; return S_OK; }
    HRESULT EnumObjects(LPDIENUMDEVICEOBJECTSCALLBACKA, LPVOID, DWORD) { return S_OK; }
    HRESULT GetDeviceState(DWORD size, LPVOID data)
    {
        if (keyboard && size >= 256) FillKeyboard(static_cast<BYTE *>(data), true);
        else memset(data, 0, size); return S_OK;
    }
    HRESULT SetDataFormat(const DIDATAFORMAT *) { return S_OK; }
    HRESULT SetCooperativeLevel(HWND, DWORD) { return S_OK; }
    HRESULT SetProperty(REFGUID, const DIPROPHEADER *) { return S_OK; }
    HRESULT Acquire() { return S_OK; }
    HRESULT Unacquire() { return S_OK; }
    HRESULT Poll() { return S_OK; }
  private:
    ULONG refs; bool keyboard;
};

class LinuxDirectInput : public IDirectInput8A
{
  public:
    LinuxDirectInput() : refs(1) {}
    ULONG Release() { if (--refs == 0) { delete this; return 0; } return refs; }
    HRESULT CreateDevice(REFGUID guid, IDirectInputDevice8A **device, LPVOID)
    { *device = new LinuxInputDevice(guid.Data1 == GUID_SysKeyboard.Data1); return S_OK; }
    HRESULT EnumDevices(DWORD, LPDIENUMDEVICESCALLBACKA, LPVOID, DWORD) { return S_OK; }
  private: ULONG refs;
};

HRESULT DirectInput8Create(HINSTANCE, DWORD, REFIID, LPVOID *out, LPVOID) { *out = new LinuxDirectInput(); return S_OK; }

class LinuxSoundBuffer;

SDL_AudioDeviceID g_audioDevice;
std::vector<LinuxSoundBuffer *> g_soundBuffers;

void LockAudio()
{
    if (g_audioDevice != 0) SDL_LockAudioDevice(g_audioDevice);
}

void UnlockAudio()
{
    if (g_audioDevice != 0) SDL_UnlockAudioDevice(g_audioDevice);
}

class LinuxSoundNotify : public IDirectSoundNotify
{
  public:
    explicit LinuxSoundNotify(LinuxSoundBuffer *buffer_) : refs(1), buffer(buffer_) {}
    ULONG Release() { if (--refs == 0) { delete this; return 0; } return refs; }
    HRESULT SetNotificationPositions(DWORD count, const DSBPOSITIONNOTIFY *positions);
  private: ULONG refs; LinuxSoundBuffer *buffer;
};

class LinuxSoundBuffer : public IDirectSoundBuffer
{
  public:
    explicit LinuxSoundBuffer(const DSBUFFERDESC *desc)
        : refs(1), playing(false), looping(false), position(0), cursorFrame(0.0), volume(0), pan(0),
          hasFormat(false), locked(false)
    {
        memset(&format, 0, sizeof(format));
        if (desc != NULL)
        {
            bytes.resize(desc->dwBufferBytes);
            if (desc->lpwfxFormat != NULL) { format = *desc->lpwfxFormat; hasFormat = true; }
        }
        LockAudio(); g_soundBuffers.push_back(this); UnlockAudio();
    }
    LinuxSoundBuffer(const LinuxSoundBuffer &other)
        : refs(1), bytes(other.bytes), playing(false), looping(false), position(0), cursorFrame(0.0),
          volume(other.volume), pan(other.pan), format(other.format), hasFormat(other.hasFormat), locked(false)
    { LockAudio(); g_soundBuffers.push_back(this); UnlockAudio(); }
    ~LinuxSoundBuffer()
    {
        LockAudio();
        for (std::vector<LinuxSoundBuffer *>::iterator it = g_soundBuffers.begin(); it != g_soundBuffers.end(); ++it)
            if (*it == this) { g_soundBuffers.erase(it); break; }
        UnlockAudio();
    }
    ULONG Release() { if (--refs == 0) { delete this; return 0; } return refs; }
    HRESULT QueryInterface(REFIID, void **out) { *out = new LinuxSoundNotify(this); return S_OK; }
    HRESULT GetCurrentPosition(LPDWORD play, LPDWORD write)
    {
        LockAudio();
        if (play) *play = position;
        if (write) *write = position;
        UnlockAudio();
        return S_OK;
    }
    HRESULT GetStatus(LPDWORD status)
    { LockAudio(); *status = playing ? DSBSTATUS_PLAYING : 0; UnlockAudio(); return S_OK; }
    HRESULT Initialize(void *, const DSBUFFERDESC *) { return S_OK; }
    HRESULT Lock(DWORD offset, DWORD length, LPVOID *first, LPDWORD firstSize, LPVOID *second, LPDWORD secondSize, DWORD)
    {
        LockAudio(); locked = true;
        if (bytes.empty()) bytes.resize(length ? length : 1); offset %= bytes.size(); if (length == 0 || length > bytes.size()) length = bytes.size();
        DWORD contiguous = static_cast<DWORD>(bytes.size() - offset); if (contiguous > length) contiguous = length;
        *first = &bytes[offset]; *firstSize = contiguous; if (second) *second = length > contiguous ? &bytes[0] : NULL; if (secondSize) *secondSize = length - contiguous; return S_OK;
    }
    HRESULT Play(DWORD, DWORD, DWORD flags)
    { LockAudio(); playing = true; looping = (flags & DSBPLAY_LOOPING) != 0; UnlockAudio(); return S_OK; }
    HRESULT SetCurrentPosition(DWORD value)
    {
        LockAudio();
        position = bytes.empty() ? 0 : value % bytes.size();
        cursorFrame = FrameBytes() != 0 ? static_cast<double>(position / FrameBytes()) : 0.0;
        UnlockAudio();
        return S_OK;
    }
    HRESULT SetFormat(const WAVEFORMATEX *value)
    { if (value != NULL) { LockAudio(); format = *value; hasFormat = true; UnlockAudio(); } return S_OK; }
    HRESULT SetVolume(LONG value) { LockAudio(); volume = value; UnlockAudio(); return S_OK; }
    HRESULT SetPan(LONG value) { LockAudio(); pan = value; UnlockAudio(); return S_OK; }
    HRESULT Stop() { LockAudio(); playing = false; UnlockAudio(); return S_OK; }
    HRESULT Unlock(LPVOID, DWORD, LPVOID, DWORD)
    { if (locked) { locked = false; UnlockAudio(); } return S_OK; }
    HRESULT Restore() { return S_OK; }
    void SetNotifications(DWORD count, const DSBPOSITIONNOTIFY *positions)
    {
        LockAudio();
        if (count == 0)
            notifications.clear();
        else
            notifications.assign(positions, positions + count);
        UnlockAudio();
    }
    void Mix(Sint16 *output, int outputFrames)
    {
        const DWORD frameBytes = FrameBytes();
        if (!playing || !hasFormat || bytes.empty() || frameBytes == 0 || format.wFormatTag != WAVE_FORMAT_PCM)
            return;
        const DWORD sourceFrames = static_cast<DWORD>(bytes.size() / frameBytes);
        if (sourceFrames == 0) return;
        const double step = static_cast<double>(format.nSamplesPerSec) / 44100.0;
        const float gain = volume <= DSBVOLUME_MIN ? 0.0f : powf(10.0f, static_cast<float>(volume) / 2000.0f);
        const float panValue = pan < -10000 ? -1.0f : pan > 10000 ? 1.0f : static_cast<float>(pan) / 10000.0f;
        const float leftGain = gain * (panValue > 0.0f ? 1.0f - panValue : 1.0f);
        const float rightGain = gain * (panValue < 0.0f ? 1.0f + panValue : 1.0f);
        const DWORD oldPosition = position;
        bool wrapped = false;

        for (int frame = 0; frame < outputFrames && playing; ++frame)
        {
            DWORD sourceFrame = static_cast<DWORD>(cursorFrame);
            if (sourceFrame >= sourceFrames)
            {
                if (!looping) { playing = false; break; }
                cursorFrame -= sourceFrames; sourceFrame = static_cast<DWORD>(cursorFrame); wrapped = true;
            }
            const BYTE *source = &bytes[sourceFrame * frameBytes];
            int left, right;
            if (format.wBitsPerSample == 8)
            {
                left = (static_cast<int>(source[0]) - 128) << 8;
                right = format.nChannels > 1 ? (static_cast<int>(source[1]) - 128) << 8 : left;
            }
            else if (format.wBitsPerSample == 16)
            {
                INT16 leftSample, rightSample;
                memcpy(&leftSample, source, sizeof(leftSample));
                if (format.nChannels > 1) memcpy(&rightSample, source + sizeof(INT16), sizeof(rightSample));
                else rightSample = leftSample;
                left = leftSample; right = rightSample;
            }
            else
                break;

            int mixedLeft = output[frame * 2] + static_cast<int>(left * leftGain);
            int mixedRight = output[frame * 2 + 1] + static_cast<int>(right * rightGain);
            if (mixedLeft < -32768) mixedLeft = -32768; else if (mixedLeft > 32767) mixedLeft = 32767;
            if (mixedRight < -32768) mixedRight = -32768; else if (mixedRight > 32767) mixedRight = 32767;
            output[frame * 2] = static_cast<Sint16>(mixedLeft);
            output[frame * 2 + 1] = static_cast<Sint16>(mixedRight);
            cursorFrame += step;
        }

        if (cursorFrame >= sourceFrames)
        {
            if (looping) { cursorFrame = fmod(cursorFrame, static_cast<double>(sourceFrames)); wrapped = true; }
            else { cursorFrame = sourceFrames; playing = false; }
        }
        position = static_cast<DWORD>(cursorFrame) * frameBytes;
        for (size_t index = 0; index < notifications.size(); ++index)
        {
            const DWORD offset = notifications[index].dwOffset;
            if ((!wrapped && oldPosition <= offset && position > offset) ||
                (wrapped && (offset >= oldPosition || offset < position)))
                SetEvent(notifications[index].hEventNotify);
        }
    }
  private:
    DWORD FrameBytes() const
    { return hasFormat && format.nBlockAlign != 0 ? format.nBlockAlign : 0; }
    ULONG refs;
    std::vector<BYTE> bytes;
    bool playing, looping;
    DWORD position;
    double cursorFrame;
    LONG volume, pan;
    WAVEFORMATEX format;
    bool hasFormat, locked;
    std::vector<DSBPOSITIONNOTIFY> notifications;
};

HRESULT LinuxSoundNotify::SetNotificationPositions(DWORD count, const DSBPOSITIONNOTIFY *positions)
{ if (buffer == NULL || (count != 0 && positions == NULL)) return E_INVALIDARG; buffer->SetNotifications(count, positions); return S_OK; }

void AudioCallback(void *, Uint8 *stream, int length)
{
    memset(stream, 0, length);
    Sint16 *output = reinterpret_cast<Sint16 *>(stream);
    const int frames = length / (sizeof(Sint16) * 2);
    for (size_t index = 0; index < g_soundBuffers.size(); ++index)
        g_soundBuffers[index]->Mix(output, frames);
}

void EnsureAudio()
{
    if (g_audioDevice != 0) return;
    if (SDL_InitSubSystem(SDL_INIT_AUDIO) != 0)
    { return; }
    SDL_AudioSpec requested, obtained;
    memset(&requested, 0, sizeof(requested));
    requested.freq = 44100; requested.format = AUDIO_S16SYS; requested.channels = 2;
    requested.samples = 1024; requested.callback = AudioCallback;
    g_audioDevice = SDL_OpenAudioDevice(NULL, 0, &requested, &obtained, 0);
    if (g_audioDevice == 0)
    { return; }
    SDL_PauseAudioDevice(g_audioDevice, 0);
}

void ShutdownAudio()
{
    if (g_audioDevice == 0) return;
    SDL_CloseAudioDevice(g_audioDevice); g_audioDevice = 0;
}

class LinuxDirectSound : public IDirectSound8
{
  public:
    LinuxDirectSound() : refs(1) { EnsureAudio(); }
    ~LinuxDirectSound() { ShutdownAudio(); }
    ULONG Release() { if (--refs == 0) { delete this; return 0; } return refs; }
    HRESULT CreateSoundBuffer(const DSBUFFERDESC *desc, IDirectSoundBuffer **out, LPVOID) { *out = new LinuxSoundBuffer(desc); return S_OK; }
    HRESULT DuplicateSoundBuffer(IDirectSoundBuffer *source, IDirectSoundBuffer **out) { *out = new LinuxSoundBuffer(*static_cast<LinuxSoundBuffer *>(source)); return S_OK; }
    HRESULT SetCooperativeLevel(HWND, DWORD) { return S_OK; }
  private: ULONG refs;
};

HRESULT DirectSoundCreate8(const GUID *, LPDIRECTSOUND8 *out, LPVOID) { *out = new LinuxDirectSound(); return S_OK; }
