# AIDE CPython 组件

独立安装的 Android 运行组件，包名 `com.alky.aide.python`，当前为 CPython `3.13.16-3`（versionCode 3）。支持 Android 10 及以上的 arm64-v8a 和 x86_64。安装后没有启动图标。AIDE 的内置 MicroPython 可单独使用。

- 想在对话里处理文件，请看[Python 文件访问、示例与限制](../docs/python-files.md)。
- 想准备离线安装包，请先确认主应用和组件使用同一签名证书。主应用发布版、开发者自签版、调试版的组件通常不能混用。

## 安装与更新

1. 在 AIDE「设置 → Python 沙箱 → 扩展管理」检查设备架构和当前组件版本。用「下载并安装 CPython」或「更新至 CPython」在线安装。
2. 离线时把已签名的对应架构 APK 拷到手机，点「从本地安装组件」或「从本地更新组件」。也可用 Android 系统安装器直接安装。按系统要求允许安装并确认。运行无需 Termux、Root 或在线下载解释器。
3. 在「Python 沙箱」把运行引擎设为「自动」或「CPython」，执行自检。选择「MicroPython」时应用会忽略已装组件。需要卸载时从「管理组件」打开系统应用信息。
4. 主应用仍可识别已安装且同签名的 `3.13.16-1` 和 `3.13.16-2`，这两个版本使用旧文件通道。应用内本地导入仅接受当前版本。安装新版组件前先更新主应用。

下载目标为 GitHub 仓库 `ALKYH/AIDE`，标签 `python-3.13.16-3`，文件名为下表中的分发名。下载依次尝试原站和镜像。未安装组件且 v3 获取失败时还会尝试同签名的 v2。升级已有组件只尝试 v3。**构建组件不会自动发布这个标签或附件**。尚未发布时请走本地安装。

应用内安装会检查 APK 签名、与主应用签名证书的一致性、包名、精确版本及设备 ABI，并限制安装文件不超过 16 MiB。启动服务时还会核对签名、版本、隔离进程标记和签名级绑定权限。普通安装包不会改变现有 AIDE 的签名。出现证书不一致时，应获取匹配版本。

## 启动和验证

主应用优先在自己的非导出隔离服务中加载已安装、同签名的 v3 组件。这样在系统限制跨应用绑定时也能使用 CPython，无需授予自启动权限。解释器和标准库仍由组件提供。只有脚本尚未交付且隔离服务启动失败时才可换用另一隔离服务。脚本开始执行后，超时、异常或断开都不会自动重跑。

选择本地助手，在对话中发送 `/python import sys; print(sys.implementation.name, sys.version.split()[0], sum(range(10)))`。使用当前组件时应得到 `cpython 3.13.16 45`。如果得到 `micropython`，请先检查引擎选择与组件安装状态。

## 构建

需要 JDK 25、Python 3.11+、SDK 37.2、NDK 28.2.13676358。设置 `ANDROID_HOME` 或为独立工程配置 `python-runtime/local.properties`。可用 `ANDROID_NDK_HOME` 指定兼容 NDK。以下命令从仓库根目录执行。Windows 可把 `./gradlew` 替换为 `.\gradlew.bat`。

~~~sh
./gradlew -p python-runtime -PpythonAbi=arm64-v8a assembleRelease
# 先复制或签名并保存上一步的 APK，再切换架构
./gradlew -p python-runtime -PpythonAbi=x86_64 assembleRelease
~~~

| `pythonAbi` | `python-runtime/build/outputs/apk/release/` 下的未签名输出 | 签名后的分发名 |
| --- | --- | --- |
| `arm64-v8a` | `AIDE-Python-arm64-v8a-release.apk` | `AIDE-Python-arm64-v8a.apk` |
| `x86_64` | `AIDE-Python-x86_64-release.apk` | `AIDE-Python-x86_64.apk` |

一次只打包一个 ABI，两次构建共用输出目录。首次构建时 [prepare.py](prepare.py) 从 Maven Central 取 Chaquopy 目标文件和标准库，从 PyPI 取 pyfakefs 6.3.2，按固定 SHA-256 验证下载和缓存。离线构建需要预先准备 Gradle 插件与依赖、SDK/NDK 和 `python-runtime/build/downloads` 中相应的归档。`--offline` 仅约束 Gradle；缓存缺失时 Python 脚本仍会尝试下载。`clean` 也会清空本工程的下载缓存。

## 签名和核验

当前 [build.gradle.kts](build.gradle.kts) 没有配置 release 密钥。`assembleRelease` 的产物不能直接安装。用 Android SDK Build Tools 的 `apksigner` 配合**主应用实际使用的应用签名密钥**签发，密钥口令按提示在本机输入。发布前在本地对比两份证书的 SHA-256 摘要。若只有上传密钥而主应用由另一证书签发，两者无法配对。

~~~sh
# 从仓库根目录执行。设置 ABI、KEYSTORE、KEY_ALIAS、AIDE_APK 这四个变量。
ABI=arm64-v8a
src="python-runtime/build/outputs/apk/release/AIDE-Python-$ABI-release.apk"
out="AIDE-Python-$ABI.apk"
zipalign -c -P 16 4 "$src" &&
  apksigner sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" --out "$out" "$src"
apksigner verify --print-certs "$out"
apksigner verify --print-certs "$AIDE_APK"
aapt2 dump badging "$out"
~~~

开发时主应用和组件均使用同一调试证书。以下为已有隔离 x86_64 模拟器的离线安装与回归例子，`SERIAL` 设为该模拟器的 ADB 序列号。模拟器须预先安装本次构建的 AIDE debug 和 androidTest APK。

~~~sh
./gradlew -p python-runtime -PpythonAbi=x86_64 assembleDebug
adb -s "$SERIAL" install -r python-runtime/build/outputs/apk/debug/AIDE-Python-x86_64-debug.apk
adb -s "$SERIAL" shell am instrument -w -e livePython yes \
  -e class com.alky.aide.CPythonTest#verifyInstaller,com.alky.aide.PythonLiveFilesTest \
  com.alky.aide.test/androidx.test.runner.AndroidJUnitRunner
~~~

`verifyInstaller` 验证本地 APK 校验、版本识别和拒绝错误包。`PythonLiveFilesTest` 只在指定的隔离模拟器环境下运行，覆盖工作区读写、3 MiB 二进制文件、附件、动态路径、目录遍历、冲突、审批和撤销。安装器测试不代替用户在系统安装界面中的最终确认。

## 实现边界

- 每次运行使用独立的 Android `isolatedProcess`，使用签名级权限保护服务绑定。JNI 从已安装组件载入标准库和原生模块。Python 进程没有宿主的设备目录授权、Root 或网络权限。文件服务只接受约定的元数据、读取和候选写入请求。
- v3 沿用 Binder 传入的私有套接字，使用负数标识协商文件协议。旧式单次请求仍可使用。宿主和组件分别限制消息长度、超时与资源。双向通道允许等待审批，最长 5 分钟。传统单次请求保留 35 秒看门狗。工作线程限制新建进程、线程及外部连接，另有 CPU 时间限制。新增虚拟地址空间预算为 192 MiB，每个已校验 wheel 另加 16 MiB，最高 288 MiB，不预分配。
- pyfakefs 负责常用 Python 文件 API 的兼容，Android 隔离 UID 和宿主的逐次授权检查构成安全边界。原生扩展直接访问系统文件时不会经过该文件服务。SQLite 请使用内存数据库。
- 支持的共享扩展来自 [wheels.json](../app/src/main/assets/python/wheels.json)。仅载入通过哈希验证并启用的模块。扩展下载需要单独联网或使用已有缓存。没有通用 pip、本机二进制 wheel 安装或 shell 执行能力。
