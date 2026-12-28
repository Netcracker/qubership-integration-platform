#!/usr/bin/env bash
set -euo pipefail

version=$(< "$1")
archive="$RUNNER_TEMP/opencode-linux-x64.tar.gz"
curl --fail --location --silent --show-error --output "$archive" \
    "https://github.com/anomalyco/opencode/releases/download/${version#opencode }/opencode-linux-x64.tar.gz"
printf '%s  %s\n' 528ca8f31e1260ac12e3a1898227637fec5254fd0286f0b56dbe740b8ba87217 "$archive" | sha256sum --check
tar -xzf "$archive" -C "$RUNNER_TEMP" opencode
actual=$("$RUNNER_TEMP/opencode" --version)
echo "$actual"
[[ "$actual" == "$version" ]]
