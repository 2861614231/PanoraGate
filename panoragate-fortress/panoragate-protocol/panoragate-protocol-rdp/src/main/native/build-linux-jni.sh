#!/usr/bin/env bash
set -euo pipefail

target_arch="${1:-$(uname -m)}"
case "${target_arch}" in
    x86_64|amd64)
        resource_arch=x86_64
        expected_machine=X86-64
        release_flags='-O2 -DNDEBUG -march=x86-64 -mtune=generic'
        ;;
    aarch64|arm64)
        resource_arch=aarch64
        expected_machine=AArch64
        release_flags='-O2 -DNDEBUG -march=armv8-a'
        ;;
    *) echo "Unsupported target architecture: ${target_arch}" >&2; exit 2 ;;
esac

: "${JAVA_HOME:?Set JAVA_HOME to a JDK 21 installation}"
: "${FREERDP_PREFIX:?Set FREERDP_PREFIX to a target-architecture FreeRDP 3 installation}"

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
module_dir="$(cd "${script_dir}/../../.." && pwd)"
build_dir="${BUILD_DIR:-${module_dir}/target/native-rdp-linux-${resource_arch}}"
FREERDP_PREFIX="$(cd "${FREERDP_PREFIX}" && pwd)"

cmake_args=(
    -S "${script_dir}"
    -B "${build_dir}"
    -G Ninja
    "-DCMAKE_PREFIX_PATH=${FREERDP_PREFIX}"
    "-DWinPR_DIR=${FREERDP_PREFIX}/lib/cmake/WinPR3"
    "-DFreeRDP_DIR=${FREERDP_PREFIX}/lib/cmake/FreeRDP3"
    "-DFreeRDP-Client_DIR=${FREERDP_PREFIX}/lib/cmake/FreeRDP-Client3"
    "-DJNI_INCLUDE_DIR=${JAVA_HOME}/include"
    "-DJNI_PLATFORM_INCLUDE_DIR=${JAVA_HOME}/include/linux"
    -DCMAKE_BUILD_TYPE=Release
    -DSMART_RDP_BUILD_TESTS=ON
    "-DCMAKE_CXX_FLAGS_RELEASE=${release_flags}"
)

cross=0
if [[ "$(uname -m)" != "${resource_arch}" ]]; then
    cross=1
    : "${CMAKE_TOOLCHAIN_FILE:?Set CMAKE_TOOLCHAIN_FILE when cross-compiling}"
fi
if [[ -n "${CMAKE_TOOLCHAIN_FILE:-}" ]]; then
    cmake_args+=("-DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}")
fi
if [[ "${cross}" == 1 && "${resource_arch}" == aarch64 && -n "${AARCH64_LIBRARY_DIR:-}" ]]; then
    # Some FreeRDP installations find ZLIB as a transitive dependency.
    cmake_args+=("-DZLIB_LIBRARY=${AARCH64_LIBRARY_DIR}/libz.so" "-DZLIB_INCLUDE_DIR=${AARCH64_INCLUDE_DIR:-/usr/include}")
fi
runner=()
if [[ "${cross}" == 1 && -n "${RDP_CROSS_EMULATOR:-}" ]]; then
    runner=("${RDP_CROSS_EMULATOR}")
fi
cmake_args+=("-DCMAKE_CROSSCOMPILING_EMULATOR=${runner[*]}")

cmake "${cmake_args[@]}"
cmake --build "${build_dir}" --parallel "${BUILD_JOBS:-4}"

library="${build_dir}/libsmart-rdp-jni.so"
replay="${build_dir}/panoragate-rdp-replay"
for output in "${library}" "${replay}"; do
    machine="$(LC_ALL=C readelf -h "${output}" | awk '/Machine:/ { print $NF }')"
    if [[ "${machine}" != "${expected_machine}" ]]; then
        echo "Built ${machine}, expected ${expected_machine}: ${output}" >&2
        exit 3
    fi
done

if [[ "${cross}" == 0 || ${#runner[@]} -gt 0 ]]; then
    LD_LIBRARY_PATH="${FREERDP_PREFIX}/lib${LD_LIBRARY_PATH:+:${LD_LIBRARY_PATH}}" ctest --test-dir "${build_dir}" --output-on-failure
    LD_LIBRARY_PATH="${FREERDP_PREFIX}/lib${LD_LIBRARY_PATH:+:${LD_LIBRARY_PATH}}" "${runner[@]}" "${replay}" --features | grep -Fx SMRP_STREAM_REPLAY_V1
elif [[ "${UPDATE_BUNDLED:-0}" == 1 ]]; then
    echo 'Set RDP_CROSS_EMULATOR to verify the cross-built binaries before updating the bundle' >&2
    exit 4
else
    echo 'Cross-compiled only; set RDP_CROSS_EMULATOR to run the native tests.'
fi

if [[ "${UPDATE_BUNDLED:-0}" == 1 ]]; then
    native="${module_dir}/src/main/resources/native"
    shared="${native}/linux-${resource_arch}"
    bundle="${native}/rdp-replay/linux-${resource_arch}"
    # Resolve and hash the exact packaged dependencies, not those from the build SDK.
    checksums=$(
        while IFS= read -r name; do
            name="${name%$'\r'}"
            if [[ "${name}" == panoragate-rdp-replay ]]; then source_file="${replay}"; else source_file="${shared}/${name}"; fi
            hash=$(sha256sum "${source_file}") || exit 1
            printf '%s  %s\n' "${hash%% *}" "${name}"
        done < "${bundle}/runtime-files.list"
    )
    cp "${library}" "${shared}/libsmart-rdp-jni.so"
    cp "${replay}" "${bundle}/panoragate-rdp-replay"
    printf '%s\n' "${checksums}" > "${bundle}/runtime-files.sha256.new"
    mv "${bundle}/runtime-files.sha256.new" "${bundle}/runtime-files.sha256"
fi
printf 'Built and staged for linux-%s: %s, %s\n' "${resource_arch}" "${library}" "${replay}"
