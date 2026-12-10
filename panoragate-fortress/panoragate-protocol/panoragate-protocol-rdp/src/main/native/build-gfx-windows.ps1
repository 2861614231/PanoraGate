#requires -Version 5.1
<#
.SYNOPSIS
Build the FreeRDP graphics JNI bridge and run its native callback tests.
.DESCRIPTION
Supply FreeRdpSource and LibreSslPrefix to build the GFX-enabled dependency from
source, or supply FreeRdpPrefix to reuse an already installed dependency. All
build output stays inside BuildDirectory. UpdateBundled copies tested runtime
DLLs into this module's Windows resources after the tests have passed.
#>
param(
    [Parameter(Mandatory=$true)][string]$ToolchainRoot,
    [string]$JdkHome=$env:JAVA_HOME,
    [string]$FreeRdpSource,
    [string]$LibreSslPrefix,
    [string]$FreeRdpPrefix,
    [string]$CMake='cmake',
    [string]$Ninja='ninja',
    [string]$BuildDirectory=(Join-Path $PSScriptRoot '../../../target/native-gfx-windows'),
    [switch]$UpdateBundled
)
$ErrorActionPreference='Stop'
if (!$JdkHome -or !(Test-Path -LiteralPath (Join-Path $JdkHome 'include/jni.h'))) {
    throw 'Set JdkHome or JAVA_HOME to a JDK installation'
}
$taskCompiler=Join-Path $ToolchainRoot 'bin/gcc.exe'
$taskCxx=Join-Path $ToolchainRoot 'bin/g++.exe'
if (!(Test-Path -LiteralPath $taskCompiler) -or !(Test-Path -LiteralPath $taskCxx)) {
    throw 'ToolchainRoot must contain bin/gcc.exe and bin/g++.exe (MinGW x86_64)'
}
$BuildDirectory=[IO.Path]::GetFullPath($BuildDirectory)
New-Item -ItemType Directory -Path $BuildDirectory -Force | Out-Null
$taskPreviousJava=$env:JAVA_HOME
$taskPreviousPath=$env:PATH
try {
    $env:JAVA_HOME=$JdkHome
    $env:PATH=(Join-Path $ToolchainRoot 'bin')+';'+$env:PATH
    if (!$FreeRdpPrefix) {
        if (!$FreeRdpSource -or !(Test-Path -LiteralPath (Join-Path $FreeRdpSource 'channels/rdpgfx/client/rdpgfx_main.c'))) {
            throw 'Provide FreeRdpSource for FreeRDP 3.x, or an existing FreeRdpPrefix'
        }
        if (!$LibreSslPrefix -or !(Test-Path -LiteralPath (Join-Path $LibreSslPrefix 'lib/cmake/LibreSSL/LibreSSLConfig.cmake'))) {
            throw 'LibreSslPrefix must contain an installed LibreSSL CMake package'
        }
        $taskFreeRdpBuild=Join-Path $BuildDirectory 'freerdp-build'
        $FreeRdpPrefix=Join-Path $BuildDirectory 'freerdp-dist'
        $taskArguments=@('-S',$FreeRdpSource,'-B',$taskFreeRdpBuild,'-G','Ninja',
            "-DCMAKE_MAKE_PROGRAM=$Ninja", "-DCMAKE_C_COMPILER=$taskCompiler",
            "-DCMAKE_CXX_COMPILER=$taskCxx",'-DCMAKE_BUILD_TYPE=Release',
            "-DCMAKE_INSTALL_PREFIX=$FreeRdpPrefix", "-DCMAKE_PREFIX_PATH=$LibreSslPrefix",
            "-DLibreSSL_DIR=$LibreSslPrefix/lib/cmake/LibreSSL",
            "-DZLIB_INCLUDE_DIR=$ToolchainRoot/x86_64-w64-mingw32/include",
            "-DZLIB_LIBRARY=$ToolchainRoot/x86_64-w64-mingw32/lib/libz.a",
            '-DCMAKE_C_FLAGS=-D__STDC_NO_THREADS__ -D__STDC_NO_ATOMICS__',
            '-DCOMPILE_WARN_OPTS=-w','-DENABLE_WARNING_ERROR=OFF',
            '-DUSE_UNWIND=OFF','-DCMAKE_INTERPROCEDURAL_OPTIMIZATION=OFF',
            '-DBUILD_SHARED_LIBS=ON','-DBUILD_TESTING=OFF','-DWITH_LIBRESSL=ON',
            '-DWITH_NATIVE_SSPI=ON','-DWITH_UNICODE_BUILTIN=ON',
            '-DWITH_CLIENT=OFF','-DWITH_CLIENT_COMMON=ON','-DWITH_CLIENT_CHANNELS=ON',
            '-DWITH_CLIENT_INTERFACE=OFF','-DWITH_SERVER=OFF',
            '-DWITH_SERVER_INTERFACE=ON','-DWITH_SERVER_CHANNELS=OFF',
            '-DWITH_CHANNELS=ON','-DUSE_GIT_FOR_REVISION=OFF',
            '-DWITH_DOCUMENTATION=OFF','-DWITH_MANPAGES=OFF','-DWITH_SAMPLE=OFF')
        # AVC420/Planar stay compressed for the browser and offline recorder.
        # FreeRDP's built-in RemoteFX decoder handles CAVIDEO compatibility;
        # it does not require any of these external video decoder backends.
        foreach($taskFeature in @('FFMPEG','SWSCALE','OPENH264','MEDIA_FOUNDATION',
                'AOM','DAV1D','GFX_AV1','GFX_AZURE','GFX_FRAME_DUMP','JPEG','YUV',
                'LODEPNG','WIN8','CAIRO','OPENCL','OPUS','FAAC','FAAD2','FDK_AAC',
                'LAME','GSM','SOXR','KRB5','AAD','PKCS11','SMARTCARD_PCSC','SMARTCARD_EMULATE',
                'FUSE','SYSTEMD','URIPARSER','CJSON_REQUIRED','JANSSON_REQUIRED',
                'JSONC_REQUIRED','CWALK','TIMEZONE_ICU','THIRD_PARTY','WINMM',
                'WINPR_TOOLS','WINPR_TOOLS_CLI')) {
            $taskArguments+="-DWITH_$taskFeature=OFF"
        }
        foreach($taskChannel in @('RDPGFX','CLIPRDR','DISP','DRDYNVC','DRIVE','RDPDR','RDPSND')) {
            $taskArguments+="-DCHANNEL_$taskChannel=ON"
            $taskArguments+="-DCHANNEL_${taskChannel}_CLIENT=ON"
        }
        foreach($taskChannel in @('AINPUT','AUDIN','ECHO','ENCOMSP','GEOMETRY',
                'GFXREDIR','LOCATION','PARALLEL','PRINTER','RAIL','RDP2TCP',
                'RDPEAR','RDPECAM','RDPEI','RDPEMSC','RDPEWA','REMDESK',
                'SERIAL','SMARTCARD','SSHAGENT','TELEMETRY','TSMF','URBDRC','VIDEO')) {
            $taskArguments+="-DCHANNEL_$taskChannel=OFF"
        }
        & $CMake @taskArguments
        if ($LASTEXITCODE -ne 0) { throw 'FreeRDP configure failed' }
        & $CMake --build $taskFreeRdpBuild --parallel
        if ($LASTEXITCODE -ne 0) { throw 'FreeRDP build failed' }
        & $CMake --install $taskFreeRdpBuild
        if ($LASTEXITCODE -ne 0) { throw 'FreeRDP install failed' }
    }
    $FreeRdpPrefix=[IO.Path]::GetFullPath($FreeRdpPrefix)
    $taskJniBuild=Join-Path $BuildDirectory 'jni'
    $taskArguments=@('-S',$PSScriptRoot,'-B',$taskJniBuild,'-G','Ninja',
        "-DCMAKE_MAKE_PROGRAM=$Ninja", "-DCMAKE_CXX_COMPILER=$taskCxx",
        '-DCMAKE_BUILD_TYPE=Release', "-DCMAKE_PREFIX_PATH=$FreeRdpPrefix",
        "-DWinPR_DIR=$FreeRdpPrefix/lib/cmake/WinPR3",
        "-DFreeRDP_DIR=$FreeRdpPrefix/lib/cmake/FreeRDP3",
        "-DFreeRDP-Client_DIR=$FreeRdpPrefix/lib/cmake/FreeRDP-Client3",
        '-DSMART_RDP_BUILD_TESTS=ON')
    & $CMake @taskArguments
    if ($LASTEXITCODE -ne 0) { throw 'JNI configure failed' }
    & $CMake --build $taskJniBuild --parallel
    if ($LASTEXITCODE -ne 0) { throw 'JNI build failed' }

    $taskRuntimeNames=@('libcrypto-57.dll','libssl-60.dll','libwinpthread-1.dll',
        'libgcc_s_seh-1.dll','libwinpr3.dll','libfreerdp3.dll','libfreerdp-client3.dll')
    foreach($taskName in $taskRuntimeNames) {
        $taskCandidates=@((Join-Path $FreeRdpPrefix "bin/$taskName"),
            (Join-Path $ToolchainRoot "bin/$taskName"))
        if ($LibreSslPrefix) { $taskCandidates+=(Join-Path $LibreSslPrefix "bin/$taskName") }
        $taskDependency=$taskCandidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
        if (!$taskDependency) { throw "Missing runtime $taskName; provide LibreSslPrefix for SSL DLLs" }
        Copy-Item -LiteralPath $taskDependency -Destination $taskJniBuild -Force
    }
    $taskCTest=Join-Path (Split-Path -Parent (Get-Command $CMake).Source) 'ctest.exe'
    & $taskCTest --test-dir $taskJniBuild --output-on-failure
    if ($LASTEXITCODE -ne 0) { throw 'Native graphics callback test failed' }
    $taskReplay = Join-Path $taskJniBuild 'panoragate-rdp-replay.exe'
    $taskFeatures = & $taskReplay --features
    if ($LASTEXITCODE -ne 0 -or $taskFeatures -notcontains 'SMRP_STREAM_REPLAY_V1') { throw 'Offline SMRP replay check failed' }
    if ($UpdateBundled) {
        $taskResources=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../resources/native/windows-x86_64'))
        New-Item -ItemType Directory -Path $taskResources -Force | Out-Null
        foreach($taskName in ($taskRuntimeNames+@('smart-rdp-jni.dll'))) {
            Copy-Item -LiteralPath (Join-Path $taskJniBuild $taskName) -Destination $taskResources -Force
        }
        $taskReplayResources = Join-Path (Split-Path -Parent $taskResources) 'rdp-replay/windows-x86_64'
        Copy-Item -LiteralPath $taskReplay -Destination $taskReplayResources -Force
        $taskHashes = foreach ($taskName in Get-Content -LiteralPath (Join-Path $taskReplayResources 'runtime-files.list')) {
            $taskFile = if ($taskName -eq 'panoragate-rdp-replay.exe') { $taskReplay } else { Join-Path $taskResources $taskName }
            $taskHash = (Get-FileHash -LiteralPath $taskFile -Algorithm SHA256).Hash.ToLowerInvariant()
            "$taskHash  $taskName"
        }
        $taskHashes | Set-Content -LiteralPath (Join-Path $taskReplayResources 'runtime-files.sha256') -Encoding ascii
        Write-Output "Updated bundled Windows JNI and replay runtimes: $taskResources"
    }
    Write-Output "Verified graphics JNI: $taskJniBuild/smart-rdp-jni.dll"
} finally {
    $env:JAVA_HOME=$taskPreviousJava
    $env:PATH=$taskPreviousPath
}
