param(
    [Parameter(Mandatory=$true)][string]$ToolchainRoot,
    [Parameter(Mandatory=$true)][string]$FfmpegInclude,
    [Parameter(Mandatory=$true)][string]$FfmpegLibraryDirectory,
    [string]$JdkHome=$env:JAVA_HOME,
    [string]$Cmake='cmake',
    [string]$Ninja='ninja',
    [string]$BuildDirectory=(Join-Path $PSScriptRoot 'target/native-build')
)
$ErrorActionPreference='Stop'
if (!$JdkHome -or !(Test-Path -LiteralPath (Join-Path $JdkHome 'include/jni.h'))) { throw 'Set JdkHome or JAVA_HOME to a JDK 21 installation' }
$env:JAVA_HOME=$JdkHome
$env:PATH=(Join-Path $ToolchainRoot 'bin')+';'+$env:PATH
$taskCompiler=Join-Path $ToolchainRoot 'bin/gcc.exe'
$taskArguments=@('-S', (Join-Path $PSScriptRoot 'src/main/native'), '-B', $BuildDirectory,
    '-G','Ninja', "-DCMAKE_MAKE_PROGRAM=$Ninja", "-DCMAKE_C_COMPILER=$taskCompiler",
    "-DFFMPEG_INCLUDE=$FfmpegInclude", "-DZLIB_INCLUDE_DIR=$ToolchainRoot/x86_64-w64-mingw32/include",
    "-DZLIB_LIBRARY=$ToolchainRoot/x86_64-w64-mingw32/lib/libz.a")
foreach($taskComponent in @('avcodec','avformat','avutil','swscale')) {
    $taskCandidates=@("$FfmpegLibraryDirectory/lib$taskComponent.dll.a", "$FfmpegLibraryDirectory/$taskComponent.lib")
    $taskLibrary=$taskCandidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
    if (!$taskLibrary) { $taskLibrary=Get-ChildItem -LiteralPath $FfmpegLibraryDirectory -Filter "$taskComponent-*.dll" | Select-Object -First 1 -ExpandProperty FullName }
    if (!$taskLibrary) { throw "Missing FFmpeg library: $taskComponent" }
    $taskArguments+="-DFFMPEG_$taskComponent=$taskLibrary"
}
& $Cmake @taskArguments
if ($LASTEXITCODE -ne 0) { throw 'CMake configure failed' }
& $Cmake --build $BuildDirectory --config Release
if ($LASTEXITCODE -ne 0) { throw 'Native build failed' }
$taskResources=Join-Path $PSScriptRoot 'target/native-resources/native/windows-x86_64'
New-Item -ItemType Directory -Path $taskResources -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $BuildDirectory 'smart-vnc-audit.dll') -Destination $taskResources -Force
Write-Output "Packaged JNI resource: $taskResources/smart-vnc-audit.dll"
