// Direct3D 8 -> OpenGL ES 3 backend for the TH095 Android port.
//
// This is a GLES3 rewrite of the TH08 Linux compatibility device. The game's
// vertices arrive already transformed to screen pixels, so the fixed-function
// matrix stack is unnecessary: one shader converts pixels to NDC and applies
// the D3D texture-stage combine, alpha test and linear vertex fog.
#include "d3d8_internal.hpp"

#include <SDL.h>
#include <GLES3/gl3.h>
#include <android/log.h>

#include <math.h>
#include <new>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <vector>

namespace
{
UINT BytesPerPixel(D3DFORMAT format)
{
    switch (format)
    {
    case D3DFMT_R8G8B8: return 3;
    case D3DFMT_R5G6B5:
    case D3DFMT_X1R5G5B5:
    case D3DFMT_A1R5G5B5:
    case D3DFMT_A4R4G4B4: return 2;
    default: return 4;
    }
}

void DecodePixel(const BYTE *source, D3DFORMAT format, BYTE *rgba)
{
    WORD pixel;
    switch (format)
    {
    case D3DFMT_R8G8B8:
        rgba[0] = source[2]; rgba[1] = source[1]; rgba[2] = source[0]; rgba[3] = 255; break;
    case D3DFMT_R5G6B5:
        memcpy(&pixel, source, sizeof(pixel));
        rgba[0] = static_cast<BYTE>(((pixel >> 11) & 31) * 255 / 31);
        rgba[1] = static_cast<BYTE>(((pixel >> 5) & 63) * 255 / 63);
        rgba[2] = static_cast<BYTE>((pixel & 31) * 255 / 31); rgba[3] = 255; break;
    case D3DFMT_X1R5G5B5:
    case D3DFMT_A1R5G5B5:
        memcpy(&pixel, source, sizeof(pixel));
        rgba[0] = static_cast<BYTE>(((pixel >> 10) & 31) * 255 / 31);
        rgba[1] = static_cast<BYTE>(((pixel >> 5) & 31) * 255 / 31);
        rgba[2] = static_cast<BYTE>((pixel & 31) * 255 / 31);
        rgba[3] = format == D3DFMT_A1R5G5B5 && !(pixel & 0x8000) ? 0 : 255; break;
    case D3DFMT_A4R4G4B4:
        memcpy(&pixel, source, sizeof(pixel));
        rgba[0] = static_cast<BYTE>(((pixel >> 8) & 15) * 17);
        rgba[1] = static_cast<BYTE>(((pixel >> 4) & 15) * 17);
        rgba[2] = static_cast<BYTE>((pixel & 15) * 17);
        rgba[3] = static_cast<BYTE>(((pixel >> 12) & 15) * 17); break;
    default:
        rgba[0] = source[2]; rgba[1] = source[1]; rgba[2] = source[0];
        rgba[3] = format == D3DFMT_X8R8G8B8 ? 255 : source[3]; break;
    }
}

void EncodePixel(BYTE *destination, D3DFORMAT format, const BYTE *rgba)
{
    WORD pixel;
    switch (format)
    {
    case D3DFMT_R8G8B8:
        destination[0] = rgba[2]; destination[1] = rgba[1]; destination[2] = rgba[0]; break;
    case D3DFMT_R5G6B5:
        pixel = static_cast<WORD>(((rgba[0] * 31 / 255) << 11) |
                                  ((rgba[1] * 63 / 255) << 5) | (rgba[2] * 31 / 255));
        memcpy(destination, &pixel, sizeof(pixel)); break;
    case D3DFMT_X1R5G5B5:
    case D3DFMT_A1R5G5B5:
        pixel = static_cast<WORD>(((format == D3DFMT_X1R5G5B5 || rgba[3] >= 128) ? 0x8000 : 0) |
                                  ((rgba[0] * 31 / 255) << 10) |
                                  ((rgba[1] * 31 / 255) << 5) | (rgba[2] * 31 / 255));
        memcpy(destination, &pixel, sizeof(pixel)); break;
    case D3DFMT_A4R4G4B4:
        pixel = static_cast<WORD>(((rgba[3] >> 4) << 12) | ((rgba[0] >> 4) << 8) |
                                  ((rgba[1] >> 4) << 4) | (rgba[2] >> 4));
        memcpy(destination, &pixel, sizeof(pixel)); break;
    default:
        destination[0] = rgba[2]; destination[1] = rgba[1]; destination[2] = rgba[0];
        destination[3] = format == D3DFMT_X8R8G8B8 ? 255 : rgba[3]; break;
    }
}

struct SpriteVertex
{
    float x, y, z;
    float u, v;
    BYTE red, green, blue, alpha;
    float fog;
};

void Identity(D3DMATRIX *matrix)
{
    memset(matrix, 0, sizeof(*matrix));
    matrix->_11 = matrix->_22 = matrix->_33 = matrix->_44 = 1.0f;
}

const char *kVertexShader =
    "#version 300 es\n"
    "in vec3 aPosition;\n"
    "in vec2 aTexCoord;\n"
    "in vec4 aColor;\n"
    "in float aFog;\n"
    "uniform vec2 uViewport;\n"
    "out vec2 vTexCoord;\n"
    "out vec4 vColor;\n"
    "out float vFog;\n"
    "void main()\n"
    "{\n"
    "    vec2 ndc = vec2(aPosition.x / uViewport.x * 2.0 - 1.0,\n"
    "                    1.0 - aPosition.y / uViewport.y * 2.0);\n"
    "    gl_Position = vec4(ndc, 1.0 - 2.0 * aPosition.z, 1.0);\n"
    "    vTexCoord = aTexCoord;\n"
    "    vColor = aColor;\n"
    "    vFog = aFog;\n"
    "}\n";

const char *kFragmentShader =
    "#version 300 es\n"
    "precision mediump float;\n"
    "in vec2 vTexCoord;\n"
    "in vec4 vColor;\n"
    "in float vFog;\n"
    "uniform sampler2D uTexture;\n"
    "uniform int uUseTexture;\n"
    "uniform int uColorOp;\n"
    "uniform int uColorArg1;\n"
    "uniform int uColorArg2;\n"
    "uniform int uAlphaOp;\n"
    "uniform int uAlphaArg1;\n"
    "uniform int uAlphaArg2;\n"
    "uniform vec4 uFactor;\n"
    "uniform int uAlphaTest;\n"
    "uniform float uAlphaReference;\n"
    "uniform int uFogEnabled;\n"
    "uniform vec4 uFogColor;\n"
    "uniform float uFogStart;\n"
    "uniform float uFogEnd;\n"
    "out vec4 oColor;\n"
    "vec4 Source(int arg, vec4 texel, vec4 diffuse)\n"
    "{\n"
    "    if (arg == 2) return texel;\n"
    "    if (arg == 3) return uFactor;\n"
    "    return diffuse;\n"
    "}\n"
    "void main()\n"
    "{\n"
    "    vec4 texel = uUseTexture != 0 ? texture(uTexture, vTexCoord) : vec4(1.0);\n"
    "    vec4 first = Source(uColorArg1, texel, vColor);\n"
    "    vec4 second = Source(uColorArg2, texel, vColor);\n"
    "    vec3 rgb;\n"
    "    if (uColorOp == 1) rgb = vColor.rgb;\n"
    "    else if (uColorOp == 2) rgb = first.rgb;\n"
    "    else rgb = first.rgb * second.rgb;\n"
    "    vec4 alphaFirst = Source(uAlphaArg1, texel, vColor);\n"
    "    vec4 alphaSecond = Source(uAlphaArg2, texel, vColor);\n"
    "    float alpha;\n"
    "    if (uAlphaOp == 1) alpha = vColor.a;\n"
    "    else if (uAlphaOp == 2) alpha = alphaFirst.a;\n"
    "    else alpha = alphaFirst.a * alphaSecond.a;\n"
    "    if (uAlphaTest != 0 && alpha < uAlphaReference) discard;\n"
    "    if (uFogEnabled != 0)\n"
    "    {\n"
    "        float factor = clamp((uFogEnd - vFog) / max(uFogEnd - uFogStart, 1.0e-6), 0.0, 1.0);\n"
    "        rgb = mix(uFogColor.rgb, rgb, factor);\n"
    "    }\n"
    "    oColor = vec4(rgb, alpha);\n"
    "}\n";

GLuint CompileShader(GLenum type, const char *source)
{
    GLuint shader = glCreateShader(type);
    if (shader == 0) return 0;
    glShaderSource(shader, 1, &source, NULL);
    glCompileShader(shader);
    GLint status = GL_FALSE;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &status);
    if (status != GL_TRUE)
    {
        char log[1024];
        glGetShaderInfoLog(shader, sizeof(log), NULL, log);
        __android_log_print(ANDROID_LOG_ERROR, "th095", "shader: %s", log);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

struct SpriteRenderer
{
    SpriteRenderer() : program(0), vertexBuffer(0), vertexArray(0), ready(false) {}

    bool Initialize()
    {
        GLuint vertex = CompileShader(GL_VERTEX_SHADER, kVertexShader);
        GLuint fragment = CompileShader(GL_FRAGMENT_SHADER, kFragmentShader);
        if (vertex == 0 || fragment == 0) { glDeleteShader(vertex); glDeleteShader(fragment); return false; }
        program = glCreateProgram();
        glAttachShader(program, vertex);
        glAttachShader(program, fragment);
        glBindAttribLocation(program, 0, "aPosition");
        glBindAttribLocation(program, 1, "aTexCoord");
        glBindAttribLocation(program, 2, "aColor");
        glBindAttribLocation(program, 3, "aFog");
        glLinkProgram(program);
        glDeleteShader(vertex);
        glDeleteShader(fragment);
        GLint status = GL_FALSE;
        glGetProgramiv(program, GL_LINK_STATUS, &status);
        if (status != GL_TRUE)
        {
            char log[1024];
            glGetProgramInfoLog(program, sizeof(log), NULL, log);
            __android_log_print(ANDROID_LOG_ERROR, "th095", "link: %s", log);
            glDeleteProgram(program); program = 0; return false;
        }

        uViewport = glGetUniformLocation(program, "uViewport");
        uTexture = glGetUniformLocation(program, "uTexture");
        uUseTexture = glGetUniformLocation(program, "uUseTexture");
        uColorOp = glGetUniformLocation(program, "uColorOp");
        uColorArg1 = glGetUniformLocation(program, "uColorArg1");
        uColorArg2 = glGetUniformLocation(program, "uColorArg2");
        uAlphaOp = glGetUniformLocation(program, "uAlphaOp");
        uAlphaArg1 = glGetUniformLocation(program, "uAlphaArg1");
        uAlphaArg2 = glGetUniformLocation(program, "uAlphaArg2");
        uFactor = glGetUniformLocation(program, "uFactor");
        uAlphaTest = glGetUniformLocation(program, "uAlphaTest");
        uAlphaReference = glGetUniformLocation(program, "uAlphaReference");
        uFogEnabled = glGetUniformLocation(program, "uFogEnabled");
        uFogColor = glGetUniformLocation(program, "uFogColor");
        uFogStart = glGetUniformLocation(program, "uFogStart");
        uFogEnd = glGetUniformLocation(program, "uFogEnd");

        glGenVertexArrays(1, &vertexArray);
        glGenBuffers(1, &vertexBuffer);
        glBindVertexArray(vertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, vertexBuffer);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(SpriteVertex),
                              reinterpret_cast<const void *>(0));
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, sizeof(SpriteVertex),
                              reinterpret_cast<const void *>(12));
        glEnableVertexAttribArray(2);
        glVertexAttribPointer(2, 4, GL_UNSIGNED_BYTE, GL_TRUE, sizeof(SpriteVertex),
                              reinterpret_cast<const void *>(20));
        glEnableVertexAttribArray(3);
        glVertexAttribPointer(3, 1, GL_FLOAT, GL_FALSE, sizeof(SpriteVertex),
                              reinterpret_cast<const void *>(24));
        glBindVertexArray(0);
        glUseProgram(program);
        glUniform1i(uTexture, 0);
        ready = true;
        return true;
    }

    void Begin(float width, float height)
    {
        glUseProgram(program);
        glUniform2f(uViewport, width, height);
        glUniform1i(uTexture, 0);
        glBindVertexArray(vertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, vertexBuffer);
    }

    void Upload(const SpriteVertex *vertices, UINT count)
    {
        glBufferData(GL_ARRAY_BUFFER, static_cast<GLsizeiptr>(count * sizeof(SpriteVertex)),
                     vertices, GL_STREAM_DRAW);
    }

    void Draw(GLenum mode, UINT count)
    {
        glDrawArrays(mode, 0, static_cast<GLsizei>(count));
        glBindVertexArray(0);
    }

    void Blit(GLuint texture, float x, float y, float width, float height,
              float uLeft, float vTop, float uRight, float vBottom)
    {
        SpriteVertex quad[4] = {
            {x, y, 0.5f, uLeft, vTop, 255, 255, 255, 255, 0.0f},
            {x + width, y, 0.5f, uRight, vTop, 255, 255, 255, 255, 0.0f},
            {x, y + height, 0.5f, uLeft, vBottom, 255, 255, 255, 255, 0.0f},
            {x + width, y + height, 0.5f, uRight, vBottom, 255, 255, 255, 255, 0.0f}
        };
        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_CULL_FACE);
        glDepthMask(GL_FALSE);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glUniform1i(uUseTexture, 1);
        glUniform1i(uColorOp, 2);
        glUniform1i(uColorArg1, 2);
        glUniform1i(uColorArg2, 0);
        glUniform1i(uAlphaOp, 2);
        glUniform1i(uAlphaArg1, 2);
        glUniform1i(uAlphaArg2, 0);
        glUniform1i(uAlphaTest, 0);
        glUniform1i(uFogEnabled, 0);
        glBindVertexArray(vertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, vertexBuffer);
        Upload(quad, 4);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glBindVertexArray(0);
        glDepthMask(GL_TRUE);
    }

    void Circle(float centerX, float centerY, float radius, GLubyte red, GLubyte green,
                GLubyte blue, GLubyte alpha)
    {
        const int segments = 28;
        std::vector<SpriteVertex> vertices(segments + 2);
        SpriteVertex &center = vertices[0];
        center.x = centerX; center.y = centerY; center.z = 0.5f;
        center.u = center.v = 0.0f;
        center.red = red; center.green = green; center.blue = blue; center.alpha = alpha;
        center.fog = 0.0f;
        for (int index = 0; index <= segments; ++index)
        {
            const float angle = 6.28318530718f * index / segments;
            SpriteVertex &vertex = vertices[index + 1];
            vertex.x = centerX + cosf(angle) * radius;
            vertex.y = centerY + sinf(angle) * radius;
            vertex.z = 0.5f;
            vertex.u = vertex.v = 0.0f;
            vertex.red = red; vertex.green = green; vertex.blue = blue; vertex.alpha = alpha;
            vertex.fog = 0.0f;
        }
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_CULL_FACE);
        glDepthMask(GL_FALSE);
        glUniform1i(uUseTexture, 0);
        glUniform1i(uColorOp, 1);
        glUniform1i(uAlphaOp, 1);
        glUniform1i(uAlphaTest, 0);
        glUniform1i(uFogEnabled, 0);
        glBindVertexArray(vertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, vertexBuffer);
        Upload(&vertices[0], segments + 2);
        glDrawArrays(GL_TRIANGLE_FAN, 0, segments + 2);
        glBindVertexArray(0);
        glDepthMask(GL_TRUE);
    }

    GLuint program, vertexBuffer, vertexArray;
    GLint uViewport, uTexture, uUseTexture, uColorOp, uColorArg1, uColorArg2;
    GLint uAlphaOp, uAlphaArg1, uAlphaArg2, uFactor, uAlphaTest, uAlphaReference;
    GLint uFogEnabled, uFogColor, uFogStart, uFogEnd;
    bool ready;
};
SpriteRenderer g_renderer;
GLuint g_currentTexture = 0;
GLuint g_renderFramebuffer = 0;

extern "C" void th095_android_touch_visual(float *values);

class LinuxTexture;

class LinuxSurface : public IDirect3DSurface8
{
  public:
    LinuxSurface(UINT width_, UINT height_, D3DFORMAT format_, bool backbuffer_, LinuxTexture *owner_)
        : refs(1), width(width_), height(height_), format(format_), backbuffer(backbuffer_), owner(owner_),
          dirty(!backbuffer_)
    {
        pitch = width * BytesPerPixel(format);
        pixels.resize(pitch * height);
    }
    ULONG AddRef() { return ++refs; }
    ULONG Release() { ULONG value = --refs; if (value == 0) delete this; return value; }
    HRESULT GetDesc(D3DSURFACE_DESC *description)
    {
        if (description == NULL) return E_INVALIDARG;
        memset(description, 0, sizeof(*description));
        description->Format = format; description->Type = D3DRTYPE_SURFACE;
        description->Pool = backbuffer ? D3DPOOL_DEFAULT : D3DPOOL_SYSTEMMEM;
        description->Size = static_cast<UINT>(pixels.size());
        description->Width = width; description->Height = height; return S_OK;
    }
    HRESULT LockRect(D3DLOCKED_RECT *locked, const RECT *rect, DWORD flags)
    {
        if (locked == NULL) return E_INVALIDARG;
        if (backbuffer)
        {
            // TH095's screenshot path locks the backbuffer with zero flags to
            // read existing pixels; publish CPU writes first, then capture.
            FlushBackbuffer();
            ReadBackbuffer();
            if (!(flags & D3DLOCK_READONLY)) lockedPixels = pixels;
        }
        UINT left = rect != NULL && rect->left > 0 ? static_cast<UINT>(rect->left) : 0;
        UINT top = rect != NULL && rect->top > 0 ? static_cast<UINT>(rect->top) : 0;
        if (left >= width || top >= height) return E_INVALIDARG;
        locked->Pitch = pitch;
        locked->pBits = &pixels[top * pitch + left * BytesPerPixel(format)]; return S_OK;
    }
    HRESULT UnlockRect()
    {
        if (!backbuffer)
        {
            dirty = true;
        }
        else if (!lockedPixels.empty())
        {
            if (pixels != lockedPixels)
            {
                dirty = true;
                FlushBackbuffer();
            }
            lockedPixels.clear();
        }
        return S_OK;
    }
    HRESULT GetDC(HDC *dc)
    { if (dc == NULL) return E_INVALIDARG; *dc = CreateCompatibleDC(NULL); return *dc ? S_OK : E_FAIL; }
    HRESULT ReleaseDC(HDC dc) { return DeleteDC(dc) ? S_OK : E_FAIL; }
    void ReadBackbuffer()
    {
        if (!backbuffer || width == 0 || height == 0) return;
        std::vector<BYTE> rgba(width * height * 4);
        glBindFramebuffer(GL_FRAMEBUFFER, g_renderFramebuffer);
        glPixelStorei(GL_PACK_ALIGNMENT, 1);
        glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, &rgba[0]);
        const UINT bytes = BytesPerPixel(format);
        for (UINT y = 0; y < height; ++y)
            for (UINT x = 0; x < width; ++x)
                EncodePixel(&pixels[y * pitch + x * bytes], format,
                            &rgba[((height - 1 - y) * width + x) * 4]);
        dirty = false;
    }
    void FlushBackbuffer()
    {
        if (!backbuffer || !dirty || width == 0 || height == 0) return;
        std::vector<BYTE> rgba(width * height * 4);
        const UINT bytes = BytesPerPixel(format);
        for (UINT y = 0; y < height; ++y)
            for (UINT x = 0; x < width; ++x)
                DecodePixel(&pixels[y * pitch + x * bytes], format, &rgba[(y * width + x) * 4]);

        GLuint name = 0;
        glGenTextures(1, &name);
        glBindTexture(GL_TEXTURE_2D, name);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, &rgba[0]);
        g_renderer.Begin(static_cast<float>(width), static_cast<float>(height));
        g_renderer.Blit(name, 0, 0, static_cast<float>(width), static_cast<float>(height),
                        0.0f, 0.0f, 1.0f, 1.0f);
        glDeleteTextures(1, &name);
        dirty = false;
    }
    ULONG refs;
    UINT width, height, pitch;
    D3DFORMAT format;
    bool backbuffer;
    LinuxTexture *owner;
    bool dirty;
    std::vector<BYTE> pixels;
    std::vector<BYTE> lockedPixels;
};

class LinuxTexture : public IDirect3DTexture8
{
  public:
    LinuxTexture(UINT width, UINT height, D3DFORMAT format)
        : refs(1), priority(0), glName(0), uploaded(false)
    { surface = new LinuxSurface(width, height, format, false, this); }
    ~LinuxTexture()
    {
        surface->owner = NULL; surface->Release();
        if (glName != 0) glDeleteTextures(1, &glName);
    }
    ULONG AddRef() { return ++refs; }
    ULONG Release() { ULONG value = --refs; if (value == 0) delete this; return value; }
    DWORD SetPriority(DWORD value) { DWORD old = priority; priority = value; return old; }
    void PreLoad() { Upload(); }
    HRESULT GetLevelDesc(UINT level, D3DSURFACE_DESC *description)
    { return level == 0 ? surface->GetDesc(description) : E_INVALIDARG; }
    HRESULT GetSurfaceLevel(UINT level, IDirect3DSurface8 **result)
    {
        if (level != 0 || result == NULL) return E_INVALIDARG;
        surface->AddRef(); *result = surface; return S_OK;
    }
    HRESULT LockRect(UINT level, D3DLOCKED_RECT *locked, const RECT *rect, DWORD flags)
    { return level == 0 ? surface->LockRect(locked, rect, flags) : E_INVALIDARG; }
    HRESULT UnlockRect(UINT level)
    { if (level != 0) return E_INVALIDARG; uploaded = false; return surface->UnlockRect(); }
    void Upload()
    {
        if (uploaded && !surface->dirty) return;
        if (glName == 0) glGenTextures(1, &glName);
        glBindTexture(GL_TEXTURE_2D, glName);
        std::vector<BYTE> rgba(surface->width * surface->height * 4);
        UINT bytes = BytesPerPixel(surface->format);
        for (UINT y = 0; y < surface->height; ++y)
            for (UINT x = 0; x < surface->width; ++x)
                DecodePixel(&surface->pixels[y * surface->pitch + x * bytes], surface->format,
                            &rgba[(y * surface->width + x) * 4]);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, surface->width, surface->height, 0,
                     GL_RGBA, GL_UNSIGNED_BYTE, rgba.empty() ? NULL : &rgba[0]);
        uploaded = true; surface->dirty = false;
    }
    ULONG refs;
    DWORD priority;
    GLuint glName;
    bool uploaded;
    LinuxSurface *surface;
};

class LinuxVertexBuffer : public IDirect3DVertexBuffer8
{
  public:
    explicit LinuxVertexBuffer(UINT size) : refs(1), bytes(size) {}
    ULONG AddRef() { return ++refs; }
    ULONG Release() { ULONG value = --refs; if (value == 0) delete this; return value; }
    HRESULT Lock(UINT offset, UINT size, BYTE **data, DWORD)
    {
        if (data == NULL || offset > bytes.size()) return E_INVALIDARG;
        if (size == 0) size = static_cast<UINT>(bytes.size() - offset);
        if (offset + size > bytes.size()) return E_INVALIDARG;
        *data = bytes.empty() ? NULL : &bytes[offset]; return S_OK;
    }
    HRESULT Unlock() { return S_OK; }
    ULONG refs;
    std::vector<BYTE> bytes;
};

GLuint PrimitiveMode(D3DPRIMITIVETYPE type)
{
    switch (type)
    {
    case D3DPT_POINTLIST: return GL_POINTS;
    case D3DPT_LINELIST: return GL_LINES;
    case D3DPT_LINESTRIP: return GL_LINE_STRIP;
    case D3DPT_TRIANGLESTRIP: return GL_TRIANGLE_STRIP;
    case D3DPT_TRIANGLEFAN: return GL_TRIANGLE_FAN;
    default: return GL_TRIANGLES;
    }
}

UINT VertexCount(D3DPRIMITIVETYPE type, UINT primitiveCount)
{
    if (type == D3DPT_POINTLIST) return primitiveCount;
    if (type == D3DPT_LINELIST) return primitiveCount * 2;
    if (type == D3DPT_LINESTRIP) return primitiveCount + 1;
    if (type == D3DPT_TRIANGLELIST) return primitiveCount * 3;
    return primitiveCount + 2;
}

GLenum CompareFunction(DWORD function)
{
    switch (function)
    {
    case D3DCMP_NEVER: return GL_NEVER;
    case D3DCMP_LESS: return GL_LESS;
    case D3DCMP_EQUAL: return GL_EQUAL;
    case D3DCMP_LESSEQUAL: return GL_LEQUAL;
    case D3DCMP_GREATER: return GL_GREATER;
    case D3DCMP_NOTEQUAL: return GL_NOTEQUAL;
    case D3DCMP_GREATEREQUAL: return GL_GEQUAL;
    default: return GL_ALWAYS;
    }
}

GLenum BlendFunction(DWORD function)
{
    switch (function)
    {
    case D3DBLEND_ZERO: return GL_ZERO;
    case D3DBLEND_ONE: return GL_ONE;
    case D3DBLEND_SRCCOLOR: return GL_SRC_COLOR;
    case D3DBLEND_INVSRCCOLOR: return GL_ONE_MINUS_SRC_COLOR;
    case D3DBLEND_SRCALPHA: return GL_SRC_ALPHA;
    case D3DBLEND_INVSRCALPHA: return GL_ONE_MINUS_SRC_ALPHA;
    case D3DBLEND_DESTALPHA: return GL_DST_ALPHA;
    case D3DBLEND_INVDESTALPHA: return GL_ONE_MINUS_DST_ALPHA;
    case D3DBLEND_DESTCOLOR: return GL_DST_COLOR;
    case D3DBLEND_INVDESTCOLOR: return GL_ONE_MINUS_DST_COLOR;
    case D3DBLEND_SRCALPHASAT: return GL_SRC_ALPHA_SATURATE;
    default: return GL_ONE;
    }
}

bool TextureOperationUsesTexture(DWORD operation, DWORD argument1, DWORD argument2)
{
    if (operation == D3DTOP_DISABLE) return false;
    if (operation == D3DTOP_SELECTARG1)
        return (argument1 & D3DTA_SELECTMASK) == D3DTA_TEXTURE;
    return (argument1 & D3DTA_SELECTMASK) == D3DTA_TEXTURE ||
           (argument2 & D3DTA_SELECTMASK) == D3DTA_TEXTURE;
}

class LinuxDevice : public IDirect3DDevice8
{
  public:
    LinuxDevice(SDL_Window *window_, const D3DPRESENT_PARAMETERS &parameters)
        : refs(1), window(window_), context(NULL), backbuffer(NULL), texture(NULL), vertexBuffer(NULL),
          fvf(0), streamStride(0), renderFramebuffer(0), renderColorTexture(0), renderDepthBuffer(0),
          framebufferReady(false), presentCount(0)
    {
        memset(renderStates, 0, sizeof(renderStates)); memset(textureStates, 0, sizeof(textureStates));
        Identity(&world); Identity(&view); Identity(&projection); Identity(&textureTransform);
        context = SDL_GL_CreateContext(window);
        if (context == NULL)
        {
            __android_log_print(ANDROID_LOG_ERROR, "th095", "SDL_GL_CreateContext failed: %s",
                                SDL_GetError());
            return;
        }
        SDL_GL_MakeCurrent(window, context);
        __android_log_print(ANDROID_LOG_INFO, "th095", "GL_VERSION %s / %s",
                            glGetString(GL_VERSION), glGetString(GL_RENDERER));
        if (!g_renderer.Initialize())
        {
            __android_log_print(ANDROID_LOG_ERROR, "th095", "GLES3 renderer initialization failed");
            return;
        }
        SDL_GL_SetSwapInterval(parameters.FullScreen_PresentationInterval == D3DPRESENT_INTERVAL_IMMEDIATE ? 0 : 1);
        framebufferReady = ResetInternal(parameters);
        renderStates[D3DRS_TEXTUREFACTOR] = 0xffffffffu;
        renderStates[D3DRS_SRCBLEND] = D3DBLEND_SRCALPHA;
        renderStates[D3DRS_DESTBLEND] = D3DBLEND_INVSRCALPHA;
        renderStates[D3DRS_ZWRITEENABLE] = TRUE;
        renderStates[D3DRS_ZFUNC] = D3DCMP_LESSEQUAL; renderStates[D3DRS_ALPHAFUNC] = D3DCMP_ALWAYS;
        textureStates[D3DTSS_COLOROP] = D3DTOP_MODULATE;
        textureStates[D3DTSS_COLORARG1] = D3DTA_TEXTURE; textureStates[D3DTSS_COLORARG2] = D3DTA_DIFFUSE;
        textureStates[D3DTSS_ALPHAOP] = D3DTOP_MODULATE;
        textureStates[D3DTSS_ALPHAARG1] = D3DTA_TEXTURE; textureStates[D3DTSS_ALPHAARG2] = D3DTA_DIFFUSE;
        textureStates[D3DTSS_ADDRESSU] = D3DTADDRESS_WRAP; textureStates[D3DTSS_ADDRESSV] = D3DTADDRESS_WRAP;
        textureStates[D3DTSS_MINFILTER] = D3DTEXF_POINT; textureStates[D3DTSS_MAGFILTER] = D3DTEXF_POINT;
        glDisable(GL_CULL_FACE);
    }
    ~LinuxDevice()
    {
        if (context != NULL) SDL_GL_MakeCurrent(window, context);
        if (texture != NULL) texture->Release();
        if (vertexBuffer != NULL) vertexBuffer->Release();
        if (backbuffer != NULL) backbuffer->Release();
        DestroyRenderTarget();
        if (context != NULL) SDL_GL_DeleteContext(context);
    }
    bool Ready() const { return context != NULL && backbuffer != NULL && framebufferReady && g_renderer.ready; }
    ULONG AddRef() { return ++refs; }
    ULONG Release() { ULONG value = --refs; if (value == 0) delete this; return value; }
    HRESULT TestCooperativeLevel() { return S_OK; }
    HRESULT Reset(D3DPRESENT_PARAMETERS *parameters)
    {
        if (parameters == NULL) return E_INVALIDARG;
        framebufferReady = ResetInternal(*parameters);
        return framebufferReady ? S_OK : E_FAIL;
    }
    HRESULT Present(const RECT *, const RECT *, HWND, const RGNDATA *)
    {
        backbuffer->FlushBackbuffer();
        presentCount++;

        int drawableWidth = 0, drawableHeight = 0;
        SDL_GL_GetDrawableSize(window, &drawableWidth, &drawableHeight);
        if (drawableWidth <= 0 || drawableHeight <= 0) { drawableWidth = 640; drawableHeight = 480; }
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, drawableWidth, drawableHeight);
        glDisable(GL_SCISSOR_TEST);
        glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);
        const float scale = fminf(static_cast<float>(drawableWidth) / 640.0f,
                                  static_cast<float>(drawableHeight) / 480.0f);
        const float width = 640.0f * scale;
        const float height = 480.0f * scale;
        const float left = (drawableWidth - width) * 0.5f;
        const float top = (drawableHeight - height) * 0.5f;
        g_renderer.Begin(static_cast<float>(drawableWidth), static_cast<float>(drawableHeight));
        g_renderer.Blit(renderColorTexture, left, top, width, height, 0.0f, 1.0f, 1.0f, 0.0f);

        // Minimal touch overlay. The zones match android_compat.cpp's hit
        // testing; drawing them here avoids a second Java view hierarchy.
        float touch[8];
        th095_android_touch_visual(touch);
        const float side = fminf(static_cast<float>(drawableWidth),
                                 static_cast<float>(drawableHeight));
        g_renderer.Circle(0.18f * drawableWidth, 0.78f * drawableHeight, 0.11f * side,
                          255, 255, 255, touch[2] > 0.5f ? 55 : 30);
        if (touch[2] > 0.5f)
            g_renderer.Circle(touch[0] * drawableWidth, touch[1] * drawableHeight,
                              0.04f * side, 255, 255, 255, 150);
        g_renderer.Circle(0.86f * drawableWidth, 0.80f * drawableHeight, 0.085f * side,
                          255, 90, 90, touch[3] > 0.5f ? 130 : 55);
        g_renderer.Circle(0.68f * drawableWidth, 0.88f * drawableHeight, 0.07f * side,
                          90, 160, 255, touch[4] > 0.5f ? 130 : 55);
        g_renderer.Circle(0.94f * drawableWidth, 0.07f * drawableHeight, 0.05f * side,
                          255, 255, 255, touch[5] > 0.5f ? 130 : 45);
        g_renderer.Circle(0.50f * drawableWidth, 0.93f * drawableHeight, 0.055f * side,
                          90, 255, 170, touch[6] > 0.5f ? 130 : 45);
        SDL_GL_SwapWindow(window);

        glBindFramebuffer(GL_FRAMEBUFFER, renderFramebuffer);
        glViewport(0, 0, backbuffer->width, backbuffer->height);
        return S_OK;
    }
    HRESULT GetBackBuffer(UINT index, D3DBACKBUFFER_TYPE, IDirect3DSurface8 **result)
    {
        if (index != 0 || result == NULL || backbuffer == NULL) return E_INVALIDARG;
        backbuffer->AddRef(); *result = backbuffer; return S_OK;
    }
    HRESULT CreateTexture(UINT width, UINT height, UINT, DWORD, D3DFORMAT format, D3DPOOL,
                          IDirect3DTexture8 **result)
    {
        if (result == NULL || width == 0 || height == 0) return E_INVALIDARG;
        if (format == D3DFMT_UNKNOWN) format = D3DFMT_A8R8G8B8;
        *result = new(std::nothrow) LinuxTexture(width, height, format);
        return *result != NULL ? S_OK : E_OUTOFMEMORY;
    }
    HRESULT CreateVertexBuffer(UINT size, DWORD, DWORD, D3DPOOL, IDirect3DVertexBuffer8 **result)
    {
        if (result == NULL) return E_INVALIDARG;
        *result = new(std::nothrow) LinuxVertexBuffer(size); return *result != NULL ? S_OK : E_OUTOFMEMORY;
    }
    HRESULT CreateRenderTarget(UINT width, UINT height, D3DFORMAT format, D3DMULTISAMPLE_TYPE, BOOL,
                               IDirect3DSurface8 **result)
    { return CreateSurface(width, height, format, result); }
    HRESULT CreateImageSurface(UINT width, UINT height, D3DFORMAT format, IDirect3DSurface8 **result)
    { return CreateSurface(width, height, format, result); }
    HRESULT CopyRects(IDirect3DSurface8 *sourceRaw, const RECT *sourceRects, UINT count,
                      IDirect3DSurface8 *destinationRaw, const POINT *destinationPoints)
    {
        LinuxSurfaceAccess source, destination;
        if (!th08_linux_surface_access(sourceRaw, &source, true) ||
            !th08_linux_surface_access(destinationRaw, &destination, false)) return E_INVALIDARG;
        if (source.format != destination.format) return E_NOTIMPL;
        if (count == 0) count = 1;
        UINT bytes = BytesPerPixel(source.format);
        for (UINT index = 0; index < count; ++index)
        {
            RECT rect;
            if (sourceRects != NULL) rect = sourceRects[index];
            else { rect.left = 0; rect.top = 0; rect.right = source.width; rect.bottom = source.height; }
            POINT point; point.x = destinationPoints != NULL ? destinationPoints[index].x : 0;
            point.y = destinationPoints != NULL ? destinationPoints[index].y : 0;
            UINT copyWidth = rect.right > rect.left ? rect.right - rect.left : 0;
            UINT copyHeight = rect.bottom > rect.top ? rect.bottom - rect.top : 0;
            if (point.x < 0 || point.y < 0 || rect.left < 0 || rect.top < 0) continue;
            if (static_cast<UINT>(point.x) + copyWidth > destination.width) copyWidth = destination.width - point.x;
            if (static_cast<UINT>(point.y) + copyHeight > destination.height) copyHeight = destination.height - point.y;
            for (UINT y = 0; y < copyHeight; ++y)
                memcpy(destination.pixels + (point.y + y) * destination.pitch + point.x * bytes,
                       source.pixels + (rect.top + y) * source.pitch + rect.left * bytes, copyWidth * bytes);
        }
        th08_linux_surface_changed(destinationRaw); return S_OK;
    }
    HRESULT BeginScene() { return S_OK; }
    HRESULT EndScene() { return S_OK; }
    HRESULT Clear(DWORD, const D3DRECT *, DWORD flags, D3DCOLOR color, float depth, DWORD)
    {
        GLbitfield mask = 0;
        if (flags & D3DCLEAR_TARGET)
        {
            glClearColor(((color >> 16) & 255) / 255.0f, ((color >> 8) & 255) / 255.0f,
                         (color & 255) / 255.0f, ((color >> 24) & 255) / 255.0f);
            mask |= GL_COLOR_BUFFER_BIT;
        }
        if (flags & D3DCLEAR_ZBUFFER) { glClearDepthf(depth); mask |= GL_DEPTH_BUFFER_BIT; }
        if (flags & D3DCLEAR_STENCIL) mask |= GL_STENCIL_BUFFER_BIT;
        const int targetWidth = backbuffer != NULL ? backbuffer->width : viewport.Width;
        const int targetHeight = backbuffer != NULL ? backbuffer->height : viewport.Height;
        const int left = static_cast<int>(viewport.X);
        const int bottom = targetHeight - static_cast<int>(viewport.Y + viewport.Height);
        const int width = static_cast<int>(viewport.Width);
        const int height = static_cast<int>(viewport.Height);
        glViewport(0, 0, targetWidth, targetHeight);
        glEnable(GL_SCISSOR_TEST);
        glScissor(left, bottom, width, height);
        if (flags & D3DCLEAR_ZBUFFER) glDepthMask(GL_TRUE);
        glClear(mask);
        if (flags & D3DCLEAR_ZBUFFER)
            glDepthMask(renderStates[D3DRS_ZWRITEENABLE] ? GL_TRUE : GL_FALSE);
        glDisable(GL_SCISSOR_TEST);
        return S_OK;
    }
    HRESULT SetTransform(D3DTRANSFORMSTATETYPE state, const D3DMATRIX *matrix)
    {
        if (matrix == NULL) return E_INVALIDARG;
        if (state == D3DTS_WORLD) world = *matrix;
        else if (state == D3DTS_VIEW) view = *matrix;
        else if (state == D3DTS_PROJECTION) projection = *matrix;
        else if (state == D3DTS_TEXTURE0) textureTransform = *matrix;
        return S_OK;
    }
    HRESULT SetViewport(const D3DVIEWPORT8 *value)
    { if (value == NULL) return E_INVALIDARG; viewport = *value; return S_OK; }
    HRESULT GetViewport(D3DVIEWPORT8 *value)
    { if (value == NULL) return E_INVALIDARG; *value = viewport; return S_OK; }
    HRESULT SetRenderState(D3DRENDERSTATETYPE state, DWORD value)
    { if (static_cast<UINT>(state) < 256) renderStates[state] = value; return S_OK; }
    HRESULT SetTexture(DWORD stage, IDirect3DTexture8 *value)
    {
        if (stage != 0) return S_OK;
        LinuxTexture *next = static_cast<LinuxTexture *>(value);
        if (next != NULL) next->AddRef();
        if (texture != NULL) texture->Release(); texture = next; return S_OK;
    }
    HRESULT SetTextureStageState(DWORD stage, D3DTEXTURESTAGESTATETYPE state, DWORD value)
    { if (stage == 0 && static_cast<UINT>(state) < 32) textureStates[state] = value; return S_OK; }
    HRESULT SetVertexShader(DWORD value) { fvf = value; return S_OK; }
    HRESULT SetStreamSource(UINT stream, IDirect3DVertexBuffer8 *value, UINT stride)
    {
        if (stream != 0) return E_INVALIDARG;
        LinuxVertexBuffer *next = static_cast<LinuxVertexBuffer *>(value);
        if (next != NULL) next->AddRef();
        if (vertexBuffer != NULL) vertexBuffer->Release();
        vertexBuffer = next; streamStride = stride; return S_OK;
    }
    HRESULT DrawPrimitive(D3DPRIMITIVETYPE type, UINT startVertex, UINT primitiveCount)
    {
        if (vertexBuffer == NULL || streamStride == 0) return E_FAIL;
        UINT offset = startVertex * streamStride, count = VertexCount(type, primitiveCount);
        if (offset + count * streamStride > vertexBuffer->bytes.size()) return E_INVALIDARG;
        return Draw(type, primitiveCount, &vertexBuffer->bytes[offset], streamStride);
    }
    HRESULT DrawPrimitiveUP(D3DPRIMITIVETYPE type, UINT primitiveCount, const void *vertices, UINT stride)
    { return vertices != NULL ? Draw(type, primitiveCount, static_cast<const BYTE *>(vertices), stride) : E_INVALIDARG; }
    HRESULT GetDeviceCaps(D3DCAPS8 *caps)
    {
        if (caps == NULL) return E_INVALIDARG;
        memset(caps, 0, sizeof(*caps)); caps->DeviceType = D3DDEVTYPE_HAL;
        caps->Caps2 = D3DCAPS2_CANRENDERWINDOWED;
        caps->PresentationIntervals = D3DPRESENT_INTERVAL_ONE | D3DPRESENT_INTERVAL_IMMEDIATE;
        caps->DevCaps = D3DDEVCAPS_HWTRANSFORMANDLIGHT | D3DDEVCAPS_HWRASTERIZATION |
                        D3DDEVCAPS_TEXTURESYSTEMMEMORY | D3DDEVCAPS_TEXTUREVIDEOMEMORY |
                        D3DDEVCAPS_TLVERTEXSYSTEMMEMORY | D3DDEVCAPS_TLVERTEXVIDEOMEMORY;
        caps->MaxTextureWidth = caps->MaxTextureHeight = 4096;
        caps->MaxTextureBlendStages = 1; caps->MaxSimultaneousTextures = 1;
        caps->MaxPrimitiveCount = 0x100000; caps->MaxStreams = 1; caps->MaxStreamStride = 256;
        caps->TextureOpCaps = D3DTEXOPCAPS_ADD | D3DTEXOPCAPS_MODULATE | D3DTEXOPCAPS_SELECTARG1;
        return S_OK;
    }
    HRESULT ResourceManagerDiscardBytes(DWORD) { return S_OK; }

  private:
    HRESULT CreateSurface(UINT width, UINT height, D3DFORMAT format, IDirect3DSurface8 **result)
    {
        if (result == NULL || width == 0 || height == 0) return E_INVALIDARG;
        if (format == D3DFMT_UNKNOWN) format = D3DFMT_A8R8G8B8;
        *result = new(std::nothrow) LinuxSurface(width, height, format, false, NULL);
        return *result != NULL ? S_OK : E_OUTOFMEMORY;
    }
    void DestroyRenderTarget()
    {
        if (renderDepthBuffer != 0) glDeleteRenderbuffers(1, &renderDepthBuffer);
        if (renderFramebuffer != 0) glDeleteFramebuffers(1, &renderFramebuffer);
        if (renderColorTexture != 0) glDeleteTextures(1, &renderColorTexture);
        renderDepthBuffer = renderFramebuffer = renderColorTexture = 0;
        g_renderFramebuffer = 0;
    }
    bool CreateRenderTarget(UINT width, UINT height)
    {
        glGenTextures(1, &renderColorTexture);
        glBindTexture(GL_TEXTURE_2D, renderColorTexture);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);

        glGenRenderbuffers(1, &renderDepthBuffer);
        glBindRenderbuffer(GL_RENDERBUFFER, renderDepthBuffer);
        glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, width, height);

        glGenFramebuffers(1, &renderFramebuffer);
        glBindFramebuffer(GL_FRAMEBUFFER, renderFramebuffer);
        g_renderFramebuffer = renderFramebuffer;
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, renderColorTexture, 0);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, renderDepthBuffer);
        GLenum status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        if (status != GL_FRAMEBUFFER_COMPLETE)
        {
            __android_log_print(ANDROID_LOG_ERROR, "th095", "framebuffer incomplete: 0x%04x", status);
            DestroyRenderTarget();
            return false;
        }
        return true;
    }
    bool ResetInternal(const D3DPRESENT_PARAMETERS &parameters)
    {
        UINT width = parameters.BackBufferWidth != 0 ? parameters.BackBufferWidth : 640;
        UINT height = parameters.BackBufferHeight != 0 ? parameters.BackBufferHeight : 480;
        D3DFORMAT format = parameters.BackBufferFormat;
        if (format == D3DFMT_UNKNOWN) format = D3DFMT_X8R8G8B8;
        DestroyRenderTarget();
        if (backbuffer != NULL) backbuffer->Release();
        backbuffer = new LinuxSurface(width, height, format, true, NULL);
        if (backbuffer == NULL || !CreateRenderTarget(width, height)) return false;
        viewport.X = viewport.Y = 0; viewport.Width = width; viewport.Height = height;
        viewport.MinZ = 0.0f; viewport.MaxZ = 1.0f;
        glBindFramebuffer(GL_FRAMEBUFFER, renderFramebuffer);
        glViewport(0, 0, width, height);
        glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
        glClearDepthf(1.0f);
        glDepthMask(GL_TRUE);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        return true;
    }
    void TransformPosition(const float *position, bool transformed, float *xOut, float *yOut,
                           float *zOut, float *fogCoordinateOut)
    {
        if (transformed)
        {
            *xOut = position[0] + 0.5f; *yOut = position[1] + 0.5f; *zOut = position[2];
            *fogCoordinateOut = 0.0f;
            return;
        }
        float vector[4] = {position[0], position[1], position[2], 1.0f};
        const D3DMATRIX *matrices[3] = {&world, &view, &projection};
        for (int index = 0; index < 3; ++index)
        {
            const D3DMATRIX &m = *matrices[index]; float next[4];
            next[0] = vector[0] * m._11 + vector[1] * m._21 + vector[2] * m._31 + vector[3] * m._41;
            next[1] = vector[0] * m._12 + vector[1] * m._22 + vector[2] * m._32 + vector[3] * m._42;
            next[2] = vector[0] * m._13 + vector[1] * m._23 + vector[2] * m._33 + vector[3] * m._43;
            next[3] = vector[0] * m._14 + vector[1] * m._24 + vector[2] * m._34 + vector[3] * m._44;
            memcpy(vector, next, sizeof(vector));
            if (index == 1) *fogCoordinateOut = fabsf(vector[2]);
        }
        float reciprocal = fabsf(vector[3]) > 1.0e-8f ? 1.0f / vector[3] : 1.0f;
        *xOut = viewport.X + (vector[0] * reciprocal + 1.0f) * viewport.Width * 0.5f;
        *yOut = viewport.Y + (1.0f - vector[1] * reciprocal) * viewport.Height * 0.5f;
        *zOut = viewport.MinZ + vector[2] * reciprocal * (viewport.MaxZ - viewport.MinZ);
    }
    void PrepareState()
    {
        const UINT width = backbuffer != NULL ? backbuffer->width : viewport.Width;
        const UINT height = backbuffer != NULL ? backbuffer->height : viewport.Height;
        glEnable(GL_SCISSOR_TEST);
        glScissor(static_cast<int>(viewport.X),
                  static_cast<int>(height) - static_cast<int>(viewport.Y + viewport.Height),
                  static_cast<int>(viewport.Width), static_cast<int>(viewport.Height));
        g_renderer.Begin(static_cast<float>(width), static_cast<float>(height));
        if (renderStates[D3DRS_ALPHABLENDENABLE])
        {
            glEnable(GL_BLEND);
            glBlendFunc(BlendFunction(renderStates[D3DRS_SRCBLEND]),
                        BlendFunction(renderStates[D3DRS_DESTBLEND]));
        }
        else glDisable(GL_BLEND);
        if (renderStates[D3DRS_ZENABLE])
        {
            glEnable(GL_DEPTH_TEST);
            glDepthFunc(CompareFunction(renderStates[D3DRS_ZFUNC]));
        }
        else glDisable(GL_DEPTH_TEST);
        glDepthMask(renderStates[D3DRS_ZWRITEENABLE] ? GL_TRUE : GL_FALSE);
        glDisable(GL_CULL_FACE);

        const bool colorUsesTexture = TextureOperationUsesTexture(
            textureStates[D3DTSS_COLOROP], textureStates[D3DTSS_COLORARG1],
            textureStates[D3DTSS_COLORARG2]);
        const bool alphaUsesTexture = TextureOperationUsesTexture(
            textureStates[D3DTSS_ALPHAOP], textureStates[D3DTSS_ALPHAARG1],
            textureStates[D3DTSS_ALPHAARG2]);
        const bool useTexture = texture != NULL && (colorUsesTexture || alphaUsesTexture);
        if (useTexture)
        {
            texture->Upload();
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, texture->glName);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER,
                            textureStates[D3DTSS_MINFILTER] == D3DTEXF_LINEAR ? GL_LINEAR : GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER,
                            textureStates[D3DTSS_MAGFILTER] == D3DTEXF_LINEAR ? GL_LINEAR : GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S,
                            textureStates[D3DTSS_ADDRESSU] == D3DTADDRESS_CLAMP ? GL_CLAMP_TO_EDGE : GL_REPEAT);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T,
                            textureStates[D3DTSS_ADDRESSV] == D3DTADDRESS_CLAMP ? GL_CLAMP_TO_EDGE : GL_REPEAT);
        }
        glUniform1i(g_renderer.uUseTexture, useTexture ? 1 : 0);
        glUniform1i(g_renderer.uColorOp, static_cast<GLint>(textureStates[D3DTSS_COLOROP]));
        glUniform1i(g_renderer.uColorArg1, static_cast<GLint>(textureStates[D3DTSS_COLORARG1] & D3DTA_SELECTMASK));
        glUniform1i(g_renderer.uColorArg2, static_cast<GLint>(textureStates[D3DTSS_COLORARG2] & D3DTA_SELECTMASK));
        glUniform1i(g_renderer.uAlphaOp, static_cast<GLint>(textureStates[D3DTSS_ALPHAOP]));
        glUniform1i(g_renderer.uAlphaArg1, static_cast<GLint>(textureStates[D3DTSS_ALPHAARG1] & D3DTA_SELECTMASK));
        glUniform1i(g_renderer.uAlphaArg2, static_cast<GLint>(textureStates[D3DTSS_ALPHAARG2] & D3DTA_SELECTMASK));
        const DWORD factor = renderStates[D3DRS_TEXTUREFACTOR];
        glUniform4f(g_renderer.uFactor, ((factor >> 16) & 255) / 255.0f,
                    ((factor >> 8) & 255) / 255.0f, (factor & 255) / 255.0f,
                    ((factor >> 24) & 255) / 255.0f);
        const bool alphaTest = renderStates[D3DRS_ALPHATESTENABLE] != 0;
        glUniform1i(g_renderer.uAlphaTest, alphaTest ? 1 : 0);
        glUniform1f(g_renderer.uAlphaReference, (renderStates[D3DRS_ALPHAREF] & 255) / 255.0f);
        if (renderStates[D3DRS_FOGENABLE] && renderStates[D3DRS_FOGVERTEXMODE] == D3DFOG_LINEAR)
        {
            const DWORD color = renderStates[D3DRS_FOGCOLOR];
            GLfloat start = 0.0f, end = 1.0f;
            memcpy(&start, &renderStates[D3DRS_FOGSTART], sizeof(start));
            memcpy(&end, &renderStates[D3DRS_FOGEND], sizeof(end));
            glUniform1i(g_renderer.uFogEnabled, 1);
            glUniform4f(g_renderer.uFogColor, ((color >> 16) & 255) / 255.0f,
                        ((color >> 8) & 255) / 255.0f, (color & 255) / 255.0f, 1.0f);
            glUniform1f(g_renderer.uFogStart, start);
            glUniform1f(g_renderer.uFogEnd, end);
        }
        else glUniform1i(g_renderer.uFogEnabled, 0);
    }
    HRESULT Draw(D3DPRIMITIVETYPE type, UINT primitiveCount, const BYTE *data, UINT stride)
    {
        UINT count = VertexCount(type, primitiveCount);
        bool transformed = (fvf & D3DFVF_POSITION_MASK) == D3DFVF_XYZRHW;
        UINT offset = transformed ? 16 : 12;
        if (fvf & D3DFVF_NORMAL) offset += 12;
        if (fvf & D3DFVF_PSIZE) offset += 4;
        bool hasDiffuse = (fvf & D3DFVF_DIFFUSE) != 0; UINT colorOffset = offset;
        if (hasDiffuse) offset += 4;
        if (fvf & D3DFVF_SPECULAR) offset += 4;
        bool hasTexture = (fvf & D3DFVF_TEXCOUNT_MASK) != 0; UINT textureOffset = offset;
        PrepareState();
        std::vector<SpriteVertex> vertices(count);
        for (UINT index = 0; index < count; ++index)
        {
            const BYTE *vertex = data + index * stride; float x, y, z, fogCoordinate;
            TransformPosition(reinterpret_cast<const float *>(vertex), transformed, &x, &y, &z,
                              &fogCoordinate);
            D3DCOLOR color = hasDiffuse ? *reinterpret_cast<const D3DCOLOR *>(vertex + colorOffset) : 0xffffffffu;
            SpriteVertex &out = vertices[index];
            out.x = x; out.y = y; out.z = z;
            out.red = (color >> 16) & 255; out.green = (color >> 8) & 255;
            out.blue = color & 255; out.alpha = (color >> 24) & 255;
            out.fog = fogCoordinate;
            out.u = 0.0f; out.v = 0.0f;
            if (hasTexture)
            {
                const float *uv = reinterpret_cast<const float *>(vertex + textureOffset);
                float u = uv[0], v = uv[1];
                if (!transformed)
                {
                    u = uv[0] * textureTransform._11 + uv[1] * textureTransform._21 + textureTransform._31;
                    v = uv[0] * textureTransform._12 + uv[1] * textureTransform._22 + textureTransform._32;
                }
                out.u = u; out.v = v;
            }
        }
        g_renderer.Upload(vertices.empty() ? NULL : &vertices[0], count);
        g_renderer.Draw(PrimitiveMode(type), count);
        return S_OK;
    }
    ULONG refs;
    SDL_Window *window;
    SDL_GLContext context;
    LinuxSurface *backbuffer;
    LinuxTexture *texture;
    LinuxVertexBuffer *vertexBuffer;
    DWORD fvf;
    UINT streamStride;
    GLuint renderFramebuffer, renderColorTexture, renderDepthBuffer;
    bool framebufferReady;
    unsigned long presentCount;
    DWORD renderStates[256], textureStates[32];
    D3DMATRIX world, view, projection, textureTransform;
    D3DVIEWPORT8 viewport;
};

class LinuxDirect3D : public IDirect3D8
{
  public:
    LinuxDirect3D() : refs(1) {}
    ULONG AddRef() { return ++refs; }
    ULONG Release() { ULONG value = --refs; if (value == 0) delete this; return value; }
    HRESULT GetAdapterDisplayMode(UINT, D3DDISPLAYMODE *mode)
    {
        if (mode == NULL) return E_INVALIDARG;
        mode->Width = 640; mode->Height = 480; mode->RefreshRate = 60; mode->Format = D3DFMT_X8R8G8B8;
        return S_OK;
    }
    HRESULT CheckDeviceFormat(UINT, D3DDEVTYPE, D3DFORMAT, DWORD, D3DRESOURCETYPE, D3DFORMAT) { return S_OK; }
    HRESULT CreateDevice(UINT, D3DDEVTYPE, HWND window, DWORD, D3DPRESENT_PARAMETERS *parameters,
                         IDirect3DDevice8 **result)
    {
        if (window == NULL || parameters == NULL || result == NULL) return E_INVALIDARG;
        LinuxDevice *device = new(std::nothrow) LinuxDevice(reinterpret_cast<SDL_Window *>(window), *parameters);
        if (device == NULL) return E_OUTOFMEMORY;
        if (!device->Ready()) { delete device; *result = NULL; return E_FAIL; }
        *result = device; return S_OK;
    }
  private: ULONG refs;
};
} // namespace

bool th08_linux_surface_access(IDirect3DSurface8 *surfaceRaw, LinuxSurfaceAccess *access, bool readBackbuffer)
{
    if (surfaceRaw == NULL || access == NULL) return false;
    LinuxSurface *surface = static_cast<LinuxSurface *>(surfaceRaw);
    if (surface->backbuffer || readBackbuffer) surface->ReadBackbuffer();
    access->pixels = surface->pixels.empty() ? NULL : &surface->pixels[0];
    access->width = surface->width; access->height = surface->height;
    access->pitch = surface->pitch; access->format = surface->format; return true;
}

void th08_linux_surface_changed(IDirect3DSurface8 *surfaceRaw)
{
    if (surfaceRaw == NULL) return;
    LinuxSurface *surface = static_cast<LinuxSurface *>(surfaceRaw);
    surface->dirty = true;
    if (surface->owner != NULL) surface->owner->uploaded = false;
    surface->FlushBackbuffer();
}

extern "C" IDirect3D8 *Direct3DCreate8(UINT sdkVersion)
{
    (void)sdkVersion;
    return new LinuxDirect3D();
}
