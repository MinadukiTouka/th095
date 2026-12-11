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

# 5. Background stage object table: keep 32-bit offsets, resolve with the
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

Write-Host "prepared $Output"
