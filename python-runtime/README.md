# AIDE CPython 组件

独立的 Android APK，支持 arm64-v8a 与 x86_64，最低 API 29。AIDE 与组件需使用同一证书签名。没有启动图标。应用内可从系统文件选择器安装组件，也可以使用 Android 安装器直接安装。在「设置 → Python 沙箱」运行自检。

## 构建与分发

需要 JDK 25、Python 3.11+、SDK 37.2、NDK 28.2.13676358。设置 ANDROID_HOME，或为这个独立项目配置 local.properties。可通过 ANDROID_NDK_HOME 指定兼容的 NDK。从仓库根目录执行下列命令。

~~~shell
./gradlew -p python-runtime -PpythonAbi=arm64-v8a assembleRelease
./gradlew -p python-runtime -PpythonAbi=x86_64 assembleRelease
~~~

构建脚本从 Maven Central 获取 Chaquopy Android 目标文件，从 PyPI 获取 pyfakefs。首次构建下载后校验 SHA-256，缓存位于 python-runtime/build/downloads。输出在 python-runtime/build/outputs/apk/release。两次构建之间先取出对应架构的 APK。调试时用 assembleDebug，主应用也应为同一调试签名。

分发时使用主应用发布密钥签名，按架构命名为 AIDE-Python-arm64-v8a.apk 或 AIDE-Python-x86_64.apk。应用下载入口对应 ALKYH/AIDE 的 GitHub Release 标签 python-3.13.16-2，原站失败时尝试镜像。请先将 AIDE 升级到 3.2.0，再更新组件。AIDE 3.2.0 也能继续使用原有的 3.13.16-1。发布前可直接使用「从本地安装组件」。宿主检查签名证书、包名、版本和 ABI，仍需系统确认安装。未随主应用自动发布。

## 运行与扩展边界

- 每次请求使用单独的 Android isolatedProcess，签名级权限保护绑定。私有 socket 传输有长度上限的请求和回执。JNI 从已安装的 APK 导入标准库，装载已签名的原生模块。运行进程没有宿主的存储、Root 或网络权限。超时或取消时断开服务，独立看门狗最长 35 秒。工作线程限制新建进程、线程、外部连接和执行程序。额外虚拟地址空间预算基础为 192 MiB，每个经校验的 wheel 增加 16 MiB，最多 288 MiB。此上限不预分配内存。
- pyfakefs 为常用 Python 文件 API 提供内存目录。安全隔离依靠 Android UID，文件模拟仅为兼容层。原生扩展直接调用系统文件 API 时无法使用该虚拟目录，例如 SQLite 请用内存数据库。禁止依赖 shell、pip、任意本机 wheel、子进程或多线程。无需把主项目目录暴露给解释器。
- 共享扩展来自 app/src/main/assets/python/wheels.json 的固定版本与哈希。只向隔离进程提供通过校验并已开启的包。自定义工具的入口是 def run(args)，输入一个字典并返回可 JSON 序列化的值。测试无项目环境变量，不保存文件。每个项目最多 32 个工具。注册接口 aide_register_python_tool 支持 create、update、delete，aide_list_python_tools 和 aide_call_python_tool 负责发现与执行。
- 存储在主应用中，按项目隔离。试运行失败、审批后源码变化或工具已停用时不会覆盖新版。停用工具不会撤销独立的 run_python 权限，需在 Python 沙箱中单独关闭。
- 在干净的测试模拟器上运行 CPythonTest。额外传 -e wheelTest online 可联网验证三个共享扩展并在结束时移除测试包。KnowledgeUiTest#pythonRegistrationAndSettings 配合 -e pythonProbe yes 验证对话、审批和设置界面。
