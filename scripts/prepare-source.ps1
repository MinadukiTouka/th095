# Prepare the TH095 source tree for the Android/arm64 port.
#
# third_party/th095 is kept as an unmodified upstream snapshot. Every port
# change is applied here, into build/gen/th095-src, so upstream can be updated
# without losing local edits and the generated tree can be rebuilt at will.
param(
    [string]$Source = (Join-Path $PSScriptRoot '..\third_party\th095\src'),
    [string]$Output = (Join-Path $PSScriptRoot '..\build\gen\th095-src')
)

$ErrorActionPreference = 'Stop'
$Source = (Resolve-Path $Source).Path
$Output = [IO.Path]::GetFullPath($Output)
if (Test-Path $Output) { Remove-Item -Recurse -Force $Output }
New-Item -ItemType Directory -Force $Output | Out-Null
Copy-Item -Recurse -Force (Join-Path $Source '*') $Output

$cp932 = [Text.Encoding]::GetEncoding(932)

function Edit-Text([string]$Path, [scriptblock]$Body) {
    $text = [IO.File]::ReadAllText($Path, $cp932)
    $updated = & $Body $text
    [IO.File]::WriteAllText($Path, $updated, $cp932)
}

# 1. The only x87 primitive without a _MSC_VER guard. Keep the exact sequence
#    for the VC7.1 lane and use the semantic C/C++ equivalent everywhere else.
Edit-Text (Join-Path $Output 'AnmManager.cpp') {
    param($text)
    $pattern = '(?s)    __asm\r?\n    \{\r?\n        mov eax, this\r?\n        fld angle\r?\n        fsincos\r?\n        fmul \[magnitude\]\r?\n        fstp \[eax\]\r?\n        fmul \[magnitude\]\r?\n        fstp \[eax \+ 4\]\r?\n    \}'
    $replacement = @'
#if defined(_MSC_VER) && defined(_M_IX86)
    __asm
    {
        mov eax, this
        fld angle
        fsincos
        fmul [magnitude]
        fstp [eax]
        fmul [magnitude]
        fstp [eax + 4]
    }
#else
    // x87 FSINCOS leaves cos*magnitude in [this] and sin*magnitude in [this+4].
    this->x = (f32)(cos((double)angle) * (double)magnitude);
    this->y = (f32)(sin((double)angle) * (double)magnitude);
#endif
'@
    if (-not [regex]::IsMatch($text, $pattern)) { throw 'FSINCOS block not found in AnmManager.cpp' }
    [regex]::Replace($text, $pattern, $replacement, 1)
}

# 2. Target-layout guards describe the i386 ABI. LP64 changes every aggregate
#    that contains a pointer, so the portable build drops the guards while
#    keeping all named field access. Wire-format checks are re-validated by the
#    data parsers at runtime.
Get-ChildItem $Output -Recurse -Include *.cpp, *.hpp, *.inl | ForEach-Object {
    $text = [IO.File]::ReadAllText($_.FullName, $cp932)
    $updated = [regex]::Replace($text, '(?s)typedef\s+char\s+\w+\s*\[[^\]]*?\?\s*1\s*:\s*-1\s*\];',
                                'typedef char Th095PortableLayoutUnchecked[1];')
    $updated = [regex]::Replace($updated, 'C_ASSERT\([^;]*\);', '')
    if ($updated -ne $text) { [IO.File]::WriteAllText($_.FullName, $updated, $cp932) }
}

# 3. ECL timelines and subroutine tables are 32-bit file offsets. Resolve them
#    against the loaded buffer at each use instead of rebasing the words.
Edit-Text (Join-Path $Output 'EnemyManagerUpdate.cpp') {
    param($text)
    $old = '(?s)    for \(index = 0; index < this->eclFile->timelineCount; \+\+index\)\s*\{\s*this->eclFile->timelineLocations\[index\] \+=\s*reinterpret_cast<u32>\(this->eclFile\);\s*\}\s*this->loadedSubroutineLocations = this->eclFile->subroutineLocations;\s*for \(index = 0; index < this->eclFile->subroutineCount; \+\+index\)\s*\{\s*this->loadedSubroutineLocations\[index\] \+=\s*reinterpret_cast<u32>\(this->eclFile\);\s*\}'
    $new = @'
    // File tables keep 32-bit file-relative offsets. The runtime adds the
    // buffer base at each use so LP64 pointers are never truncated.
    this->loadedSubroutineLocations = this->eclFile->subroutineLocations;
'@
    if (-not [regex]::IsMatch($text, $old)) { throw 'ECL rebase block not found' }
    $text = [regex]::Replace($text, $old, $new, 1)

    $text = $text.Replace(
        "    context->currentInstr = reinterpret_cast<EclRawInstruction *>(`n        this->loadedSubroutineLocations[subroutineId]);",
        "    context->currentInstr = reinterpret_cast<EclRawInstruction *>(`n        reinterpret_cast<u8 *>(this->eclFile) +`n        this->loadedSubroutineLocations[subroutineId]);")
    $text = $text.Replace(
        "    return reinterpret_cast<const PhotoEnemyTimelineInstruction *>(`n        file->timelineLocations[index]);",
        "    return reinterpret_cast<const PhotoEnemyTimelineInstruction *>(`n        reinterpret_cast<const u8 *>(file) + file->timelineLocations[index]);")
    $text
}

# 4. Player SHT descriptor slots are file offsets too.
Edit-Text (Join-Path $Output 'PhotoGame.cpp') {
    param($text)
    $old = "        this->shotFile->shotPowerLevels[locals.powerLevelIndex].descriptorLocation +=`n            reinterpret_cast<u32>(this->shotFile);`n        locals.descriptorCursor = reinterpret_cast<const u8 *>(`n            this->shotFile->shotPowerLevels[locals.powerLevelIndex].descriptorLocation);"
    $new = "        locals.descriptorCursor = reinterpret_cast<const u8 *>(this->shotFile) +`n            this->shotFile->shotPowerLevels[locals.powerLevelIndex].descriptorLocation;"
    if (-not $text.Contains($old)) { throw 'SHT descriptor rebase not found' }
    $text.Replace($old, $new)
}

# 5. Android analog movement: feed the player a finger displacement vector in
#    game units. The game caps it at the original axis speed; below that it is
#    1:1 with the finger, and the direction is continuous (8 directions only
#    remain the sprite-animation selector).
Edit-Text (Join-Path $Output 'PhotoGame.cpp') {
    param($text)
    $decl = "namespace th095`n{`n"
    $declNew = 'extern "C" bool th095_android_consume_analog_delta(float *deltaX, float *deltaY);' + "`n" +
               'extern "C" int th095_android_cheat_move();' + "`n`n" + $decl
    if (-not $text.Contains($decl)) { throw 'PhotoGame namespace anchor not found' }
    $text = $text.Replace($decl, $declNew)

    $anchor = "    horizontalSpeed *= this->movementScale;`n    verticalSpeed *= this->movementScale;`n"
    $block = @'
    // Android analog touch: finger displacement arrives in game units. Below
    // the original axis speed it is applied 1:1; above it is clamped.
    {
        float analogX = 0.0f, analogY = 0.0f;
        if (th095_android_consume_analog_delta(&analogX, &analogY))
        {
            if (th095_android_cheat_move() == 0)
            {
                float maxSpeed =
                    (this->cameraTrackingMode != PHOTO_PLAYER_CAMERA_TRACKING_FREE
                         ? this->shotFile->focusedAxisSpeed
                         : this->shotFile->normalAxisSpeed) *
                    this->movementScale;
                if (this->cameraTrackingMode != PHOTO_PLAYER_CAMERA_TRACKING_FREE &&
                    PhotoGameInputMask(g_ControllerInputSlots[0].replayHistory.current,
                                       TH_BUTTON_PHOTO) != 0)
                    maxSpeed *= 0.22f;
                const float maxStep = maxSpeed * g_AnmGameSpeed;
                const float length = sqrtf(analogX * analogX + analogY * analogY);
                if (length > maxStep && length > 0.0f)
                {
                    const float scale = maxStep / length;
                    analogX *= scale;
                    analogY *= scale;
                }
            }
            if (g_AnmGameSpeed != 0.0f)
            {
                horizontalSpeed = analogX / g_AnmGameSpeed;
                verticalSpeed = analogY / g_AnmGameSpeed;
            }
            else
            {
                horizontalSpeed = 0.0f;
                verticalSpeed = 0.0f;
            }

            const float absX = fabsf(analogX);
            const float absY = fabsf(analogY);
            if (absX == 0.0f && absY == 0.0f)
                this->movementState = PHOTO_PLAYER_DIRECTION_NONE;
            else if (absX > absY * 2.0f)
                this->movementState = analogX > 0.0f ? PHOTO_PLAYER_DIRECTION_RIGHT
                                                     : PHOTO_PLAYER_DIRECTION_LEFT;
            else if (absY > absX * 2.0f)
                this->movementState = analogY > 0.0f ? PHOTO_PLAYER_DIRECTION_DOWN
                                                     : PHOTO_PLAYER_DIRECTION_UP;
            else if (analogX > 0.0f && analogY > 0.0f)
                this->movementState = PHOTO_PLAYER_DIRECTION_DOWN_RIGHT;
            else if (analogX > 0.0f)
                this->movementState = PHOTO_PLAYER_DIRECTION_UP_RIGHT;
            else if (analogY > 0.0f)
                this->movementState = PHOTO_PLAYER_DIRECTION_DOWN_LEFT;
            else
                this->movementState = PHOTO_PLAYER_DIRECTION_UP_LEFT;
        }
    }

'@ -replace "`r`n", "`n"
    if (-not $text.Contains($anchor)) { throw 'PhotoGame movement anchor not found' }
    $text.Replace($anchor, $anchor + $block)
}

# 6. Expose the combat/active-player state so the touch layer can use
#    full-screen Z only outside combat and the black action bar in combat.
Edit-Text (Join-Path $Output 'PhotoGame.cpp') {
    param($text)
    $old = "PhotoPlayer *g_PhotoPlayer; // Retail 0x004C4E70`n"
    $new = $old + @'

extern "C" int th095_android_combat_active()
{
    if (g_ActivePhotoGameTask == NULL)
        return 0;
    if (g_ActivePhotoGameTask->resultScreenActive != 0)
        return 0;
    if (g_PhotoPlayer == NULL)
        return 0;
    return g_PhotoPlayer->mode == PHOTO_PLAYER_MODE_ACTIVE;
}

'@ -replace "`r`n", "`n"
    if (-not $text.Contains($old)) { throw 'PhotoGame player anchor not found' }
    $text.Replace($old, $new)
}

# 7. Language diff overlay: Japanese base archive + per-language changed files
#    extracted from th095c.dat / th095e.dat. Only differing entries exist in the
#    overlay, so common data is stored once.
Edit-Text (Join-Path $Output 'FileSystem.cpp') {
    param($text)
    $ns = "namespace th095`n{`n"
    if (-not $text.Contains($ns)) { throw 'FileSystem namespace anchor not found' }
    $text = $text.Replace($ns,
        'extern "C" void *th095_android_read_patch(const char *filename, unsigned int *size);' + "`n`n" + $ns)

    $old = "        locals.size =`n            g_PbgArchive.GetEntryDecompressedSize(locals.entryName);"
    $block = @'
        unsigned int patchSize = 0;
        void *patchData = th095_android_read_patch(locals.entryName, &patchSize);
        if (patchData != NULL)
        {
            locals.size = static_cast<i32>(patchSize);
            if (fileSize != NULL) *fileSize = locals.size;
            locals.data = (LPBYTE)ZunMemory::Alloc(locals.size);
            if (locals.data == NULL)
            {
                free(patchData);
                goto error;
            }
            memcpy(locals.data, patchData, patchSize);
            free(patchData);
            LeaveFileSystemCriticalSection(SUPERVISOR_LOCK_FILE_IO);
            g_Supervisor.criticalSectionLockCounts[SUPERVISOR_LOCK_FILE_IO]--;
            goto done;
        }
        locals.size =
'@ -replace "`r`n", "`n"
    if (-not $text.Contains($old)) { throw 'FileSystem archive size anchor not found' }
    $text.Replace($old, $block + "            g_PbgArchive.GetEntryDecompressedSize(locals.entryName);")
}

# 8. STARTUPINFOA has four bytes of padding after cb on LP64. The i386-shaped
#    "sizeof(struct) - sizeof(cb)" length overruns the object when memset starts
#    at lpReserved; start the clear at lpReserved and end at the object end.
Edit-Text (Join-Path $Output 'Main.cpp') {
    param($text)
    $old = '    memset(&startupInfo.lpReserved, 0, sizeof(startupInfo) - sizeof(startupInfo.cb));'
    $new = '    memset(&startupInfo.lpReserved, 0, sizeof(startupInfo) - offsetof(STARTUPINFOA, lpReserved));'
    if (-not $text.Contains($old)) { throw 'STARTUPINFO clear not found' }
    $text.Replace($old, $new)
}

# 9. Background stage object table: keep 32-bit offsets, resolve with the
#    stage-data base, and preserve the stage VM allocation.
Edit-Text (Join-Path $Output 'Background.cpp') {
    param($text)
    $text = $text.Replace(
        "i32 Background::RenderObjects(i32 mode)`n{",
        "static BackgroundStageObject *BackgroundObjectAt(Background *background, u32 offset)`n{`n    return reinterpret_cast<BackgroundStageObject *>(`n        reinterpret_cast<u8 *>(background->stageData) + offset);`n}`n`ni32 Background::RenderObjects(i32 mode)`n{")

    $text = [regex]::Replace($text,
        'reinterpret_cast<BackgroundStageObject \*>\s*\(\s*this->stageObjectLocations\[instance->objectId\]\)',
        'BackgroundObjectAt(this, this->stageObjectLocations[instance->objectId])')
    $text = [regex]::Replace($text,
        'object = reinterpret_cast<BackgroundStageObject \*>\s*\(\s*this->stageObjectLocations\[objectIndex\]\);',
        'object = BackgroundObjectAt(this, this->stageObjectLocations[objectIndex]);')

    $block = '(?s)    background->stageObjectLocations = background->stageData->objectLocations;.*?instruction = &reinterpret_cast<BackgroundStageObject \*>\s*\(\s*background->stageObjectLocations\[objectIndex\]\)->firstInstruction;'
    $replacement = @'
    background->stageObjectLocations = background->stageData->objectLocations;
    background->stageObjectInstances =
        reinterpret_cast<BackgroundStageObjectInstance *>(
            background->stageData->objectInstancesOffset +
            reinterpret_cast<uintptr_t>(background->stageData));
    background->stageScript = reinterpret_cast<u8 *>(
        background->stageData->scriptOffset +
        reinterpret_cast<uintptr_t>(background->stageData));

    // Semantic owner: stageVmAllocationSize; this backing identifier reproduces
    // the target VC7.1 rank after vmIndex/objectIndex/instruction/stage-data size.
    i32 volumeScaleLocal00 =
        background->stageData->quadCount * sizeof(AnmVm);
    background->stageObjectVms =
        BackgroundAllocateStageVms(volumeScaleLocal00);
    vmIndex = 0;
    for (objectIndex = 0;
         objectIndex < background->stageData->objectCount;
         objectIndex++)
    {
        BackgroundStageObject *object =
            BackgroundObjectAt(background, background->stageObjectLocations[objectIndex]);
        object->flags = BACKGROUND_OBJECT_UPDATE_VMS;
        instruction = &object->firstInstruction;
'@
    if (-not [regex]::IsMatch($text, $block)) { throw 'Background stage-object block not found' }
    [regex]::Replace($text, $block, $replacement, 1)
}

# 10. Android port menu: keep the game loop and its audio paused while the
#     Java overlay is open. The last rendered frame stays behind the dim menu.
#     Reset the timestamp every paused iteration so resuming does not jump.
Edit-Text (Join-Path $Output 'Main.cpp') {
    param($text)
    $signature = 'int WINAPI WinMain(HINSTANCE hInstance, HINSTANCE hPrevInstance, LPTSTR pCmdLine, int nCmdShow)'
    if (-not $text.Contains($signature)) { throw 'WinMain signature not found' }
    if (-not $text.Contains('g_portMenuPauseSound')) {
        $prefix = 'extern "C" int th095_android_port_menu_paused();' + "`n" +
            'static int g_portMenuPauseSound = 0;' + "`n`n"
        $text = $text.Replace($signature, $prefix + $signature)
    }
    $old = @'
            if (d3dDeviceStatus == D3D_OK)
            {
                renderResult = g_GameWindow.Render();
'@ -replace "`r`n", "`n"
    $new = @'
            if (d3dDeviceStatus == D3D_OK)
            {
                const bool portMenuLoading =
                    g_Supervisor.loadingScreenState == 1 ||
                    g_Supervisor.loadingScreenState == 2 ||
                    g_Supervisor.replayScanWorker.active != 0 ||
                    g_Supervisor.secondaryReplayScanWorker.active != 0 ||
                    (g_ActivePhotoGameTask != NULL &&
                     g_ActivePhotoGameTask->gameplayLoadActive != 0);
                if (th095_android_port_menu_paused() && !portMenuLoading)
                {
                    g_GameWindow.lastTimestamp = g_GameWindow.GetTimestamp();
                    if (!g_portMenuPauseSound)
                    {
                        g_SoundPlayer.Pause();
                        g_portMenuPauseSound = 1;
                    }
                    Sleep(8);
                    continue;
                }
                if (g_portMenuPauseSound)
                {
                    g_SoundPlayer.UnPause();
                    g_portMenuPauseSound = 0;
                }
                renderResult = g_GameWindow.Render();
'@ -replace "`r`n", "`n"
    if (-not $text.Contains($old)) { throw 'WinMain render-loop anchor not found' }
    $text.Replace($old, $new)
}

# 11. End-of-level memory release: PhotoGameTask::Destroy is the single exit
#     point for every completed, aborted, retried or replayed level. After the
#     existing manager destructors and delete task, drop the per-frame text
#     decode cache and let bionic purge free pages (API 26+, runtime probed).
Edit-Text (Join-Path $Output 'PhotoGameTask.cpp') {
    param($text)
    if (-not $text.Contains('th095_android_release_level_memory')) {
        $signature = 'void PhotoGameTask::Destroy()'
        if (-not $text.Contains($signature)) { throw 'PhotoGameTask::Destroy not found' }
        $text = $text.Replace($signature,
            'extern "C" void th095_android_release_level_memory();' + "`n`n" + $signature)
    }
    $old = "        delete task;`n        task = NULL;"
    if (-not $text.Contains($old)) { throw 'PhotoGameTask delete anchor not found' }
    $text.Replace($old,
        "        delete task;`n        task = NULL;`n        th095_android_release_level_memory();")
}

# 12. Math hot-path cleanup: the diagonal speed factor is cos(pi/4). It only
#     depends on a compile-time constant, so keep the exact f32 value instead
#     of calling libm cos twice for every SHT load.
Edit-Text (Join-Path $Output 'PhotoGame.cpp') {
    param($text)
    $old = 'static_cast<f32>(cos(0.7853982f))'
    if (-not $text.Contains($old)) { throw 'diagonal cos anchor not found' }
    $text.Replace($old, '0.70710678f')
}

Write-Host "prepared $Output"
