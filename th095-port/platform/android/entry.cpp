#include <SDL.h>
#include <windows.h>
#include <android/log.h>

#include <sys/stat.h>
#include <unistd.h>

#include <cstdio>
#include <cstring>
#include <string>

extern "C" void th095_android_set_data_directory(const char *path);
int WINAPI WinMain(HINSTANCE, HINSTANCE, LPTSTR, int);

namespace
{
std::string EnsureDataDirectory()
{
    const char *external = SDL_AndroidGetExternalStoragePath();
    if (external == NULL || external[0] == '\0')
    {
        external = SDL_AndroidGetInternalStoragePath();
        if (external == NULL) return std::string();
    }
    std::string path(external);
    path += "/th095";
    mkdir(path.c_str(), 0770);
    return path;
}
}

int main(int, char **)
{
    // The game's own loop owns the native thread; SDL must not block it when
    // Android pauses the activity.
    SDL_SetHint(SDL_HINT_ANDROID_BLOCK_ON_PAUSE, "0");
    SDL_SetHint(SDL_HINT_ANDROID_TRAP_BACK_BUTTON, "1");

    const std::string dataDirectory = EnsureDataDirectory();
    if (dataDirectory.empty())
    {
        __android_log_print(ANDROID_LOG_ERROR, "th095", "no writable data directory");
        return 1;
    }
    if (chdir(dataDirectory.c_str()) != 0)
    {
        __android_log_print(ANDROID_LOG_ERROR, "th095", "chdir(%s) failed", dataDirectory.c_str());
        return 1;
    }
    th095_android_set_data_directory(dataDirectory.c_str());
    __android_log_print(ANDROID_LOG_INFO, "th095", "data directory %s", dataDirectory.c_str());

    // The retail game expects these beside the executable and does not create
    // all of them itself.
    mkdir("bestshot", 0770);
    mkdir("snapshot", 0770);
    mkdir("replay", 0770);

    FILE *probe = fopen("th095.dat", "rb");
    if (probe == NULL)
        __android_log_print(ANDROID_LOG_ERROR, "th095",
                            "th095.dat not found in %s; copy the original 1.02a data here",
                            dataDirectory.c_str());
    else
        fclose(probe);

    return WinMain(0, 0, NULL, 0);
}
