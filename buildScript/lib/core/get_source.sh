#!/bin/bash
set -e

source "buildScript/lib/core/get_source_env.sh"

patches=("$PWD"/buildScript/lib/core/patches/*.patch)

checkout_source() {
  local directory="$1" repository="$2" commit="$3"
  if [ ! -e "$directory" ]; then
    git init --initial-branch=main "$directory"
  fi
  if [ ! -e "$directory/.git" ]; then
    echo "Expected a Git checkout at $PWD/$directory" >&2
    exit 1
  fi
  if ! git -C "$directory" cat-file -e "$commit^{commit}" 2>/dev/null; then
    git -C "$directory" fetch --depth 1 "$repository" "$commit"
  fi
  if [ "$(git -C "$directory" rev-parse --verify HEAD 2>/dev/null)" != "$commit" ]; then
    git -C "$directory" checkout --detach "$commit"
  fi
}

pushd ..
checkout_source sing-box-extended "$SING_BOX_REPO" "$COMMIT_SING_BOX"
pushd sing-box-extended

# An existing checkout can already have an earlier subset of the patches.
missing_patches=()
for patch in "${patches[@]}"; do
  if git apply --check "$patch" 2>/dev/null; then
    missing_patches+=("$patch")
  elif ! git apply --reverse --check "$patch" 2>/dev/null; then
    git apply --check --verbose "$patch"
    exit 1
  fi
done
if ((${#missing_patches[@]})); then
  git apply "${missing_patches[@]}"
fi
popd

checkout_source libneko https://github.com/MatsuriDayo/libneko.git "$COMMIT_LIBNEKO"
popd
