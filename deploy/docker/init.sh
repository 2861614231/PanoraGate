#!/bin/sh
# Run as the host deployment administrator, on the rootful Docker daemon's Linux host.
set -eu
umask 077
repo=$(CDPATH='' cd -- "$(dirname -- "$0")/../.." && pwd -P)
root=${PANORAGATE_DEPLOY_ROOT:-/opt/panoragate}
case "$root" in
  /*) ;;
  *) printf '%s\n' 'PANORAGATE_DEPLOY_ROOT must be an absolute host path.' >&2; exit 1 ;;
esac
if [ -L "$root" ]; then
  printf '%s\n' 'Deployment directory must not be a symbolic link.' >&2; exit 1
fi
# Canonicalize before creating anything; the source checkout must never contain deployment secrets.
root=$(realpath -m -- "$root")
case "$root/" in
  "$repo/"*) printf '%s\n' 'Choose a deployment directory outside the source checkout.' >&2; exit 1 ;;
esac
if [ "$root" = / ]; then
  printf '%s\n' 'Choose a dedicated deployment directory, not the filesystem root.' >&2; exit 1
fi
case "$repo/" in
  "$root/"*) printf '%s\n' 'Do not use a parent of the source checkout as the deployment directory.' >&2; exit 1 ;;
esac
if [ ! -d "$root" ]; then mkdir -p -- "$root"; fi
export PANORAGATE_DEPLOY_ROOT="$root"
cd "$repo"
docker compose --profile init run --build --rm --no-deps init-secrets
