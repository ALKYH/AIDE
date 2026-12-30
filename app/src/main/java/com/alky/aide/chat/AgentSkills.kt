package com.alky.aide

const val kotlinRunPrompt = "创建并运行一个 Kotlin 应用"

val toolGroups=linkedMapOf("文件读取" to setOf("list_files","read_file","read_lines","search_source",previewFileTool),"文件修改" to setOf("write_file","replace_at"),
    "文档与媒体" to WorkspaceAssets.tools,
    pythonGroup to (pythonActions + pythonTool),"Git 检查" to setOf("git_status","git_diff"),"产物检查" to setOf("list_artifacts",inspectApkTool),
    "沙箱观察" to setOf("sandbox_inspect","sandbox_frame"),"沙箱交互" to setOf("sandbox_tap","sandbox_type","sandbox_swipe","sandbox_back"),
    "沙箱会话" to setOf("sandbox_open","sandbox_close","sandbox_build"),
    "构建" to setOf(publishSchemeTool,"build_apk","gradle_build","inspect_release","run_project_tests","read_test_results"),"安装" to setOf("install_apk"),"手机操作" to setOf(phoneTool))
data class StudioSkill(val command:String,val name:String,val prompt:String,val icon:String,val tools:Set<String>,val instruction:String,val localAction:String?=null,val custom:Boolean=false)
private val scaffoldTools=setOf("list_files","read_file","write_file","build_apk")
internal const val previewFileTool="preview_file"
internal const val buildShortcut="build_project"
internal fun previewTarget(request:String,current:String):String =
    request.substringAfter(' ',"").trim().ifEmpty {current.takeIf {previewKind(it)!=null} ?: "index.html"}

val studioSkills=listOf(
    StudioSkill("/preview","预览文件","预览当前文件","files",setOf(previewFileTool),"在对话中展示当前项目的网页或布局。",previewFileTool),
    StudioSkill("/build","构建项目","构建当前项目","play",setOf("build_apk","gradle_build"),"检查项目类型并构建。",buildShortcut),
    StudioSkill("/overview","工作区概览",overviewPromptZh,"files",setOf("list_files"),"按实际文件列表简述工作区的内容和文件分布，空目录如实说明。只读。"),
    StudioSkill("/hello","生成进度报告",helloPromptZh,"check",helloTools,"读取 tasks.md 的 Markdown 勾选清单，统计完成数、总数、百分比和未完成事项，写到 report.md 后回读核对。已有文件禁止覆盖，依次尝试 report-2.md 等新文件名。缺少清单就说明原因。"),
    StudioSkill("/sandbox-inspect","观察调试应用","查看沙箱","search",setOf("sandbox_inspect"),"读取当前沙箱的可见控件和位置。"),
    StudioSkill("/sandbox-frame","检查调试画面","沙箱截图","files",setOf("sandbox_frame"),"获取当前沙箱画面。"),
    StudioSkill("/test","项目测试","运行项目测试并读取结果","check",setOf("run_project_tests"),"使用仓库 Gradle Wrapper 运行单元测试，报告实际结果。"),
    StudioSkill("/test-results","上次测试结果","读取上次测试结果","book",setOf("read_test_results"),"读取当前项目已经保存的测试报告。"),
    StudioSkill("/kotlin-run","Kotlin 应用",kotlinRunPrompt,"code",setOf("create_run_kotlin"),"复用已有 Kotlin 入口或创建计数器，构建 Release 并按设备设置安装。","create_run_kotlin"),
    StudioSkill("/counter","原生计数器","创建原生计数器并构建 APK","model",scaffoldTools,"先检查现有文件，再创建原生 Java 计数器并构建。"),
    StudioSkill("/todo","待办清单","创建待办清单并构建 APK","check",scaffoldTools,"检查项目中的网页，生成可添加和勾选事项的清单，再构建 APK。"),
    StudioSkill("/release-check","工具链状态","查看发布配置","release",setOf("inspect_release"),"说明当前工具链与最近的执行结果。没有选择方案时如实说明，不发起构建。"))
