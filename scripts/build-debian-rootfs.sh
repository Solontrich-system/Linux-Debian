#!/usr/bin/env bash
set -Eeuo pipefail

# Build a minimal Debian 13 (trixie) ARM64 rootfs on a Linux build machine.
# The output is a gzip-compressed tar archive for the Android app importer.
# A netinst ISO is installer media, not an installed root filesystem.

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="${ROOT}/dist"
OUT_FILE="${OUT_DIR}/debian-trixie-arm64-rootfs.tar.gz"
SUITE="trixie"
MIRROR="https://deb.debian.org/debian"
fail() {
  printf 'ERROR: %s\n' "$*" >&2
  exit 1
}

command -v mmdebstrap >/dev/null 2>&1 || fail "Install mmdebstrap on a Debian or Ubuntu Linux build machine."
command -v tar >/dev/null 2>&1 || fail "tar is required."
command -v gzip >/dev/null 2>&1 || fail "gzip is required."
command -v sha256sum >/dev/null 2>&1 || fail "sha256sum is required."

if [[ "$(id -u)" -ne 0 ]]; then
  if command -v sudo >/dev/null 2>&1; then
    printf 'Re-running with sudo.\n'
    exec sudo -E bash "$0" "$@"
  fi
  fail "Run as root or install sudo."
fi

WORK="$(mktemp -d "${TMPDIR:-/tmp}/debian-arm64-rootfs.XXXXXX")"
ROOTFS="${WORK}/rootfs"
cleanup() {
  rm -rf "${WORK}"
}
trap cleanup EXIT

mkdir -p "$OUT_DIR"
mkdir -p "$ROOTFS"

printf 'Building Debian %s ARM64 minimal rootfs.\n' "$SUITE"
printf 'Package signatures remain verified by APT.\n'
printf 'Build host: %s\n' "$(uname -m)"

# mmdebstrap uses Debian's signed repository metadata and package hashes.
# qemu-user-static and binfmt support are required on non-ARM64 hosts
# whenever package maintainer scripts need to execute ARM64 binaries.
if [[ "$(uname -m)" != "aarch64" && "$(uname -m)" != "arm64" ]]; then
  if ! command -v qemu-aarch64-static >/dev/null 2>&1; then
    fail "Cross-building requires qemu-user-static."
  fi
  if [[ ! -e /proc/sys/fs/binfmt_misc/qemu-aarch64 ]]; then
    fail "Register QEMU ARM64 binfmt support before cross-building."
  fi
fi

mmdebstrap \
  --architectures=arm64 \
  --variant=minbase \
  --components=main \
  --include=apt,apt-transport-https,bash,ca-certificates,coreutils,debian-archive-keyring,findutils,gawk,grep,gzip,hostname,iproute2,iputils-ping,libgcc-s1,libstdc++6,libz1,locales,procps,sed,tar,tzdata,util-linux \
  --aptopt='Acquire::Check-Valid-Until "true";' \
  "$SUITE" "$ROOTFS" "$MIRROR"

[[ -x "${ROOTFS}/bin/sh" ]] || fail "Rootfs is missing /bin/sh."
[[ -d "${ROOTFS}/etc" && -d "${ROOTFS}/usr" ]] || fail "Rootfs is missing required directories."
[[ -f "${ROOTFS}/etc/os-release" ]] || fail "Rootfs is missing /etc/os-release."
grep -q '^ID=debian' "${ROOTFS}/etc/os-release" || fail "Generated rootfs is not Debian."
grep -q '^VERSION_CODENAME=trixie' "${ROOTFS}/etc/os-release" || fail "Generated rootfs is not Debian trixie."

# Remove machine-specific identifiers and transient package-manager state.
rm -f "${ROOTFS}/etc/machine-id"
rm -f "${ROOTFS}/var/lib/dbus/machine-id"
rm -rf "${ROOTFS}/var/cache/apt/archives/"*
rm -rf "${ROOTFS}/var/lib/apt/lists/"*

TMP_ARCHIVE="${OUT_FILE}.tmp"
tar --numeric-owner --xattrs --acls -C "$ROOTFS" -czf "$TMP_ARCHIVE" .
mv "$TMP_ARCHIVE" "$OUT_FILE"
(
  cd "$OUT_DIR"
  sha256sum "$(basename "$OUT_FILE")" > "$(basename "$OUT_FILE").sha256"
)

printf '\nRootfs archive created:\n%s\n' "$OUT_FILE"
printf 'Archive size: '
du -h "$OUT_FILE" | awk '{print $1}'
printf 'SHA-256: '
cut -d ' ' -f1 "${OUT_FILE}.sha256"
printf '\nCopy the archive to your Android device, then import it in Linux Sandbox.\n'
