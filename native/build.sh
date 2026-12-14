#!/usr/bin/env bash
set -euo pipefail
export PATH="$PATH:$HOME/.cargo/bin"
out="$1"
shift
bin=$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)
for abi in "$@"; do
  case "$abi" in
    arm64-v8a) target=aarch64-linux-android ;;
    x86_64) target=x86_64-linux-android ;;
    *) echo "Unknown ABI $abi" >&2; exit 1 ;;
  esac
  name=${target//-/_}
  upper=$(echo "$name" | tr '[:lower:]' '[:upper:]')
  cc="$bin/${target}26-clang"
  export "CC_$name=$cc" "AR_$name=$bin/llvm-ar"
  export "CARGO_TARGET_${upper}_LINKER=$cc"
  export "CARGO_TARGET_${upper}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384"
  cargo build --locked --workspace --release --target "$target"
  mkdir -p "$out/$abi"
  cp "target/$target/release/"{libdusk_mobile,libtext_stats}.so "$out/$abi/"
done
