#!/usr/bin/env bash
# Run under MSYS2. OpenSSL's generated Unix makefiles need POSIX paths.
set -eu
src=$(cygpath -u "$1")
out=$(cygpath -u "$2")
llvm=$(cygpath -u "$3")
target=$4
case "$target" in
  aarch64-linux-android) config=linux-aarch64 ;;
  x86_64-linux-android) config=linux-x86_64 ;;
  *) exit 2 ;;
esac
export PATH="$llvm:/usr/bin:$PATH"
export CC="clang --target=${target}29"
export AR=llvm-ar RANLIB=llvm-ranlib
mkdir -p "$out/obj"
cd "$out/obj"
perl "$src/Configure" "$config" no-shared no-module no-tests no-apps no-docs \
    no-ui-console no-engine no-async no-comp no-zlib --prefix="$out/install" --libdir=lib -fPIC
make -j"${CARGO_BUILD_JOBS:-2}" build_libs
make install_dev
