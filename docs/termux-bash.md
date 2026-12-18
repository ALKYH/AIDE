# 内置 Termux Bash

在「设置 → 开发环境 → Termux」中部署运行库，或在右上角「工具详情与终端 → 终端命令 → 管理环境」按需下载。支持 ARM64 与 x86_64。下载约 32 MiB，校验后保留约 2 MiB 的动态库。离线部署需要同一版本、同一架构的原版 ZIP，可从 [Termux bootstrap](https://github.com/termux/termux-packages/releases/tag/bootstrap-2026.12.13-r1%2Bapt.android-7) 获取。

Bash 在当前项目目录启动，使用 AIDE 的应用权限，主目录保存在 AIDE 的私有目录中。只执行自己检查过的命令。每次执行启动独立进程，不读取启动脚本。可以使用 Bash 内建命令、管道和 Android 提供的系统命令。单次执行限制 90 秒，最多显示前 64 KiB 的合并输出。完整包管理、JDK 和 Gradle 工具链仍由单独授权的 Termux 应用提供。

## 发布与源码

GNU Bash 5.3.20 Copyright (C) 1987–2025 Free Software Foundation, Inc. GNU Bash is free software under the GNU General Public License version 3 or later and comes without warranty. See [COPYING](../app/src/main/assets/third-party/bash/COPYING).

AIDE launches the unmodified Termux Bash executable in its own process. It is packaged as libaidebash.so for Android APK installation. The on-demand archive is fetched directly from the Termux project or a download mirror with identical SHA-256. AIDE extracts only libreadline, libncursesw, libiconv and libandroid-support. The catalog records the hashes of the archive, executable and libraries.

The accompanying AIDE-Termux-Bash-5.3.20-sources.zip contains the GNU Bash 5.3 tarball, GNU patches 001–020 and the Termux packaging tree at [1e6ed3cb](https://github.com/termux/termux-packages/tree/1e6ed3cb18671944a9fc546e1f0febb84a0a848f), including the Android-specific patches and build scripts. Unpack termux-packages.tar.gz and follow its build instructions. The package recipe is packages/bash/build.sh. Build with ./build-package.sh -a aarch64 bash or ./build-package.sh -a x86_64 bash. GNU upstream source and patch checksums are listed in the recipe.

To reproduce APK staging, run `python native/termux_runtime.py app/build/generated/termux-jni`. The Gradle preBuild task normally does this automatically. For offline builds, prefill the aide-termux subdirectory of GRADLE_USER_HOME with the two official archives named by their SHA-256 values followed by .zip. To prepare the matching source asset for a release, run `python native/termux_sources.py build/termux-sources` and distribute the resulting source ZIP alongside the APK.
