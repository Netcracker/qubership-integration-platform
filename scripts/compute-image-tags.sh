#!/usr/bin/env bash
#
# Compute the docker image tags for a module release and append them to
# $GITHUB_OUTPUT as a comma-separated `list`.
#
# Usage: GITHUB_OUTPUT=out REF_NAME=release/0.5 VERSION=0.5.7 \
#          scripts/compute-image-tags.sh
#
# Every release gets a version tag. The moving tag is latest on main and
# the branch name with slashes replaced by hyphens on release branches.

set -euo pipefail

: "${VERSION:?VERSION env var required}" "${REF_NAME:?REF_NAME env var required}" "${GITHUB_OUTPUT:?GITHUB_OUTPUT env var required}"

if [ "$REF_NAME" = "main" ]; then
    moving_tag="latest"
else
    moving_tag="${REF_NAME//\//-}"
fi

tags="$VERSION,$moving_tag"
echo "list=$tags" >> "$GITHUB_OUTPUT"
echo "Image tags for $REF_NAME: $tags"
