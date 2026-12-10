#!/usr/bin/env sh
set -eu
task_root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
task_build=${1:-"$task_root/target/native-build"}
case "$(uname -m)" in
  x86_64) task_platform=linux-x86_64 ;;
  aarch64|arm64) task_platform=linux-aarch64 ;;
  *) printf '%s\n' 'Unsupported native architecture' >&2; exit 1 ;;
esac
# JAVA_HOME points at JDK 21. pkg-config must find FFmpeg and zlib development packages.
cmake -S "$task_root/src/main/native" -B "$task_build" -DCMAKE_BUILD_TYPE=Release
cmake --build "$task_build" --parallel
task_resources="$task_root/target/native-resources/native/$task_platform"
mkdir -p "$task_resources"
cp "$task_build/libsmart-vnc-audit.so" "$task_resources/"
printf 'Packaged JNI resource: %s/libsmart-vnc-audit.so\n' "$task_resources"
