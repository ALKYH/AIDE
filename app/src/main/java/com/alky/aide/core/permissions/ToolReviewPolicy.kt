package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject

internal enum class ExecutionAccess(val label:String,val summary:String){
    Restricted("限制访问","非敏感读取和已核验的只读查询直接执行，修改、构建及其他命令需要授权。"),
    Auto("自动审批","本机逐条检查。可按文件授权修改、按对话授权轻量构建。其他不确定的命令逐次询问。"),
    Full("完全访问","当前会话内已启用的工具免审批。明确禁止的操作仍会被拦截。")
}

// Match the complete input, never a prefix or the first command of a pipeline.
private val queryCommand=Regex("""(?:pwd|whoami|id|uname(?: -[asrm])?|ls(?: -[alh]{1,3})?|git --version|date|df(?: -h)?|du -sh \.)""")
internal fun reviewedQuery(command:String):Boolean =
    command.length<=128 && queryCommand.matches(command.trim(' '))

internal enum class ReviewMode(val label:String,val help:String){
    Standard("敏感操作审批","非敏感读取免确认。搜索和差异审查会跳过敏感及禁用路径。敏感文件和设备共享仍须逐次审批。"),
    Strict("逐次审批","每次调用都需要确认。需要自动连续操作的手机任务将被阻止。"),
    ReadOnly("只读","只允许检查项目和对话交互。关闭写入、构建、终端执行及设备访问。")
}

internal enum class ToolRule(val label:String){
    Default("跟随规则集"), Ask("每次询问"), Block("禁止")
}

internal enum class ReviewEffect { Allow, Ask, Block }
internal data class ReviewResult(val effect:ReviewEffect,val reason:String,val canRemember:Boolean=false)

internal data class ReviewTool(
    val id:String,val title:String,val group:String,val risk:String?=null,val readOnly:Boolean=risk==null
)

// Keep this list explicit. A newly added executor must get a policy before it can run.
internal val reviewTools=listOf(
    ReviewTool("list_root","浏览 Root 目录","项目读取"),
    ReviewTool("list_files","列出文件","项目读取"),
    ReviewTool("read_file","读取文件","项目读取"),
    ReviewTool(previewFileTool,"预览项目文件","项目读取"),
    ReviewTool("read_lines","按行读取","项目读取"),
    ReviewTool("search_source","搜索源码","项目读取","仅检索非敏感且未被禁止的文件，并将匹配行返回给助手。",true),
    ReviewTool("git_status","检查 Git 状态","项目读取"),
    ReviewTool("git_diff","读取 Git 差异","项目读取"),
    ReviewTool("git_review","审查项目差异","项目读取","仅发送选定范围内非敏感且未被禁止的文件差异。",true),
    ReviewTool("list_artifacts","列出产物","项目读取"),
    ReviewTool(createFlowTool,"创建工作流","对话","保存到当前对话，不立即执行或开启定时。"),
    ReviewTool(publishSchemeTool,"发布工具链方案","构建与安装","保存到当前项目并选用。发布时不会执行命令，请核对后续运行的步骤。"),
    ReviewTool("inspect_release","检查发布配置","项目读取"),
    ReviewTool("read_test_results","读取测试结果","项目读取"),
    ReviewTool("write_file","写入文件","文件修改","会创建或覆盖项目文件，请核对变更。"),
    ReviewTool("replace_at","替换源码","文件修改","会修改指定位置的代码，请核对变更。"),
    ReviewTool(listPythonTools,"查看 Python 工具","脚本与终端"),
    ReviewTool(registerPythonTool,"维护 Python 工具","脚本与终端","注册或更新前会试运行代码。保存的工具可以在当前项目的后续对话中使用。"),
    ReviewTool(callPythonTool,"调用 Python 工具","脚本与终端","会执行下面的代码。项目文件的读取和回写沿用当前权限。"),
    ReviewTool("run_python","运行 Python","脚本与终端","在隔离解释器中执行代码，可读取附件副本并按权限更新工作区文件。"),
    ReviewTool(inspectApkTool,"分析 APK","项目读取","APK 的清单、签名摘要、类名、资源信息将提供给助手。",true),
    ReviewTool("inspect_asset","检查文档或媒体","项目读取","会把文件内容预览或媒体信息提供给助手。",true),
    ReviewTool("create_document","创建文档","文件修改","会在项目内新建文档。"),
    ReviewTool("transform_media","处理图片和视频","文件修改","读取指定项目文件并另存处理结果。"),
    ReviewTool(termuxPackagesTool,"管理 Termux 工具","脚本与终端","会在外部 Termux 里检查或安装开发工具。"),
    ReviewTool("terminal_command","运行终端命令","脚本与终端","命令可能读写文件、访问网络或执行其他程序，请检查完整命令及运行环境。"),
    ReviewTool("build_apk","构建 APK","构建与安装","会构建并签名项目。"),
    ReviewTool("gradle_build","构建 Gradle 项目","构建与安装","会运行构建脚本，可能下载依赖并签名。"),
    ReviewTool("run_project_tests","执行测试","构建与安装","会执行项目的构建脚本和测试代码。"),
    ReviewTool("install_apk","安装应用","构建与安装","会请求在本机安装 APK，可能覆盖已有版本。"),
    ReviewTool("create_run_kotlin","创建并运行 Kotlin 应用","构建与安装","会读取项目，创建或复用入口，执行构建并按当前设置安装。"),
    ReviewTool("sandbox_build","构建沙箱","调试沙箱","会执行项目的构建脚本并生成调试 APK。"),
    ReviewTool("sandbox_open","打开沙箱","调试沙箱","将启动调试应用。"),
    ReviewTool("sandbox_close","关闭沙箱","调试沙箱","将关闭调试会话并撤销临时权限。"),
    ReviewTool("sandbox_inspect","读取界面控件","调试沙箱","会向助手提供控件及可见文本。"),
    ReviewTool("sandbox_frame","获取画面","调试沙箱","会向助手提供当前窗口的图像。"),
    ReviewTool("sandbox_tap","点击","调试沙箱","会点击指定位置。"),
    ReviewTool("sandbox_swipe","滑动","调试沙箱","会在指定位置滑动。"),
    ReviewTool("sandbox_back","返回","调试沙箱","会离开当前页面。"),
    ReviewTool("sandbox_type","输入文字","调试沙箱","会向当前焦点控件输入文字。"),
    ReviewTool("operate_phone","操作手机","手机操作","助手将按设置读取前台控件或画面，并在授权范围内操作手机。"),
    ReviewTool("skydive_open_app","切换应用","手机操作","下一个前台应用的画面也会进入共享范围。"),
    ReviewTool(readSkillTool,"读取技能",skillsPage),
    ReviewTool(manageSkillTool,"维护技能",skillsPage,"技能会跨项目使用。请核对修改内容和适用范围。"),
    ReviewTool(memoryTool,"整理记忆",memoryPage,"会修改跨对话使用的持久记忆，请确认内容。"),
    ReviewTool("checkpoint_goal","保存目标进度","对话交互","仅更新当前对话的目标进度与状态。"),
    ReviewTool("ask_user","交互式提问","对话交互"),
    ReviewTool("update_plan","更新任务清单","对话交互")
).associateBy {it.id}

private val reviewAliases=mapOf(
    "aide_ask_user" to "ask_user","request_user_input" to "ask_user","aide_update_plan" to "update_plan",
    "skydive_observe" to "sandbox_frame","skydive_tap" to "sandbox_tap","skydive_swipe" to "sandbox_swipe",
    "skydive_type" to "sandbox_type","skydive_back" to "sandbox_back",
    "shell" to "terminal_command","exec_command" to "terminal_command","run_command" to "terminal_command"
)
internal fun reviewTool(name:String)=reviewTools[reviewAliases[name] ?: name]

private val credentialNames=setOf(
    "local.properties","gradle.properties","keystore.properties","key.properties","secrets.properties","signing.properties",
    "google-services.json","credentials.json","id_rsa","id_ed25519","id_ecdsa",".netrc",".npmrc",".git-credentials",".pypirc",".dockerconfigjson","auth.json","service-account.json","secrets.json","credentials","id_dsa"
)
private val credentialDirectories=setOf(".ssh",".aws",".gnupg",".kube",".azure",".docker","gcloud")
private val credentialExtensions=setOf("jks","keystore","pem","key","p12","pfx","kdbx")
private val fileOps=setOf(previewFileTool,"read_file","read_lines","git_diff","write_file","replace_at")

internal fun protectedPath(path:String)=path.lowercase().split('/').any {part->
    part in credentialNames || part==".env" || part.startsWith(".env.") ||
        part in credentialDirectories || part.substringAfterLast('.',"") in credentialExtensions
}
private fun block(reason:String)=ReviewResult(ReviewEffect.Block,reason)
private fun ask(reason:String)=ReviewResult(ReviewEffect.Ask,reason)

internal data class ToolReviewPolicy(
    val mode:ReviewMode=ReviewMode.Standard,
    val tools:Map<String,ToolRule> = emptyMap(),
    val blockedPaths:List<String> = emptyList(),
    val blockedCommands:List<String> = emptyList(),
    val blockCredentials:Boolean=false,
    val invalid:Boolean=false
){
    private fun rule(id:String)=tools[id] ?: ToolRule.Default

    // Applied to actual paths from the workspace or both sides of a Git entry,
    // never to a caller-supplied list of purportedly safe files.
    fun allowsBulkRead(path:String):Boolean = !invalid && path.length in 1..512 &&
        path.none {it.isISOControl() || it=='\\'} &&
        path.split('/').none {it.isBlank() || it=="." || it==".." || it.equals(".git",true)} &&
        blockedPaths.none {path.contains(it,true)} && !protectedPath(path)

    fun evaluate(name:String,args:JSONObject,deviceSession:Boolean=false,
                 access:ExecutionAccess=ExecutionAccess.Restricted,rootVerified:Boolean=false,automaticMemory:Boolean=false):ReviewResult {
        val baseline=inspect(name,args,deviceSession)
        if(baseline.effect==ReviewEffect.Block)return baseline
        val id=reviewTool(name)?.id ?: return block("未登记的工具。")
        if(id=="list_root"){
            if(access!=ExecutionAccess.Full || !rootVerified || mode!=ReviewMode.Standard)
                return block("需要完全访问和已验证的 Root 授权。")
            val path=args.opt("path") as? String ?: return block("缺少目录路径。")
            if(runCatching {ProjectCommands.directoryArgs(path)}.isFailure ||
                blockedPaths.any {path.contains(it,true)} || blockCredentials && protectedPath(path))
                return block("目录无效或已受保护。")
        }
        if(automaticMemory && id==memoryTool && mode==ReviewMode.Standard && !deviceSession &&
            rule(id)==ToolRule.Default && args.optString("action") in setOf("remember","update"))
            return ReviewResult(ReviewEffect.Allow,"已开启自动整理，本轮用户明确表达了长期偏好。")
        if(mode!=ReviewMode.Standard || deviceSession || access==ExecutionAccess.Restricted)return baseline
        if(access==ExecutionAccess.Full)return ReviewResult(ReviewEffect.Allow,"完全访问 · 跳过本次审批")
        if(baseline.effect!=ReviewEffect.Ask)return baseline
        if(id==createFlowTool && rule(id)==ToolRule.Default)
            return ReviewResult(ReviewEffect.Allow,"只保存新的工作流，不执行或开启定时。")
        // Sensitive names and explicit Ask rules are never reusable.
        if(id=="create_document" && baseline.canRemember && rule(id)==ToolRule.Default)
            return ReviewResult(ReviewEffect.Allow,"只在工作区新建文档，禁止覆盖文件。")
        if(baseline.canRemember && id in setOf("inspect_asset","transform_media",inspectApkTool,
                "write_file","replace_at","build_apk"))return baseline
        if(rule(id)==ToolRule.Default && id in setOf("checkpoint_goal","sandbox_close"))
            return ReviewResult(ReviewEffect.Allow,"仅更新本地任务状态或结束调试。")
        return ask("自动审批无法确定本次操作的影响，请核对后决定。\n"+baseline.reason)
    }

    private fun inspect(name:String,args:JSONObject,deviceSession:Boolean):ReviewResult {
        if(invalid)return block("安全规则无效，请在设置中恢复默认规则。")
        val tool=reviewTool(name) ?: return block("未登记的工具。")
        val id=tool.id
        val linked=when(id){
            inspectApkTool -> setOf("read_file","list_artifacts")
            previewFileTool,"inspect_asset","search_source","read_lines","git_diff" -> setOf("read_file")
            "create_document" -> setOf("write_file")
            "transform_media" -> setOf("read_file","write_file")
            in pythonActions -> setOf(pythonTool)
            termuxPackagesTool -> setOf("terminal_command")
            "list_root" -> setOf("list_files")
            "git_review" -> setOf("git_diff","read_file")
            "create_run_kotlin" -> kotlinRunTools
            "sandbox_build" -> setOf("gradle_build")
            "skydive_open_app" -> setOf("operate_phone")
            else -> emptySet()
        }
        // Every phone-use action returns a fresh frame, even when the caller requested only input.
        if(name.startsWith("skydive_") && rule("sandbox_frame")==ToolRule.Block)
            return block("已禁止获取操作后的画面。")
        if(rule(id)==ToolRule.Block || linked.any {rule(it)==ToolRule.Block})
            return block("此工具或所需的关联工具已被禁止。")
        if(mode==ReviewMode.ReadOnly && !tool.readOnly)return block("当前规则集只允许读取和对话交互。")
        if(deviceSession){
            if(rule("operate_phone")==ToolRule.Block)return block("手机操作已禁止。")
            if(mode==ReviewMode.Strict || rule(id)==ToolRule.Ask || rule("sandbox_frame")==ToolRule.Ask)
                return block("此操作要求逐次审批，无法在悬浮窗中自动执行。")
        }
        if(id=="operate_phone" && mode==ReviewMode.Strict)return block("逐次审批模式已停用自动手机操作。")
        if(id in fileOps || id in WorkspaceAssets.tools || id==inspectApkTool && args.opt("path")!=""){
            val fields=if(id=="transform_media")listOf("path","output") else listOf("path")
            var sensitive=false
            for(field in fields){
                val raw=args.opt(field) as? String ?: return block("缺少文件路径。")
                val path=if(id==inspectApkTool)apkAttachmentName(raw) ?: raw else raw
                if(path.length !in 1..512 || path.any {it.isISOControl() || it=='\\'} ||
                    path.split('/').any {it.isBlank() || it=="." || it==".." || it.equals(".git",true)})
                    return block("路径超出项目允许的范围。")
                if(blockedPaths.any {raw.contains(it,true)})return block("路径匹配禁止规则。")
                if(protectedPath(path)){
                    if(blockCredentials)return block("已禁止访问敏感文件。")
                    sensitive=true
                }
            }
            if(sensitive)return ask("目标可能包含密钥或本机配置，内容可能被更改或发往模型服务。")
        }
        if((blockedPaths.isNotEmpty() || blockCredentials) && id=="create_run_kotlin")
            return block("此操作涉及多个文件，无法排除受保护路径。")
        val script=id==pythonTool || id==callPythonTool || id==registerPythonTool && args.optString("action")!="delete"
        val manual=rule(id)==ToolRule.Ask || linked.any {rule(it)==ToolRule.Ask}
        val packages=if(id==termuxPackagesTool)runCatching {TermuxPackages.parse(args)}.getOrNull() else null
        if(id=="terminal_command" || script || id==termuxPackagesTool){
            val command=if(id==termuxPackagesTool)packages?.script
            else if(script)args.opt("code") else args.opt("command") ?: args.opt("cmd")
            if(command !is String || command.isBlank() || '\u0000' in command)return block("没有有效的命令或代码。")
            if(blockedCommands.isNotEmpty()){
                val text=normalizeCommand(command)
                if(blockedCommands.any {text.contains(normalizeCommand(it),true)})return block("命令或代码匹配禁止规则。")
            }
            if(!manual && mode==ReviewMode.Standard && !deviceSession){
                if(packages?.install==false)return ReviewResult(ReviewEffect.Allow,"仅检查已登记的 Termux 工具及版本。")
                if(id=="terminal_command" && args.length()==1 && reviewedQuery(command) &&
                    blockedPaths.isEmpty() && !blockCredentials)
                    return ReviewResult(ReviewEffect.Allow,"已核对完整命令，属于只读查询。")
            }
        }
        if(tool.readOnly && !manual && mode!=ReviewMode.Strict)
            return ReviewResult(ReviewEffect.Allow,"非敏感读取或对话交互。")
        if(tool.risk!=null){
            val reusable=mode!=ReviewMode.Strict && !manual && id !in knowledgeTools && id !in pythonActions && id!=termuxPackagesTool && id!=publishSchemeTool && id!=createFlowTool && id!="operate_phone" && !name.startsWith("skydive_")
            return ReviewResult(ReviewEffect.Ask,tool.risk,reusable)
        }
        if(manual)return ask("单项规则要求每次调用都审批。")
        if(mode==ReviewMode.Strict)return ask("逐次审批规则要求确认本次调用。")
        return ReviewResult(ReviewEffect.Allow,"符合当前规则集。")
    }

    fun encode():String=JSONObject()
        .put("mode",mode.name)
        .put("tools",JSONObject().apply {tools.forEach {(k,v)->put(k,v.name)}})
        .put("paths",JSONArray(blockedPaths))
        .put("commands",JSONArray(blockedCommands))
        .put("credentials",blockCredentials).toString()

    companion object {
        const val key="toolReview.rules.v1"
        const val limit=32
        private val space=Regex("\\s+")
        private fun normalizeCommand(command:String)=command.filterNot {it=='\'' || it=='"' || it=='\\'}.replace(space," ")
        fun decode(raw:String):ToolReviewPolicy {
            if(raw.isEmpty())return ToolReviewPolicy()
            return runCatching {
                val json=JSONObject(raw)
                val entries=json.getJSONObject("tools")
                fun terms(key:String)=json.getJSONArray(key).let {array->
                    require(array.length()<=limit)
                    List(array.length()){array.getString(it).also {term->require(term.isNotBlank() && term.length<=120)}}
                }
                ToolReviewPolicy(
                    ReviewMode.valueOf(json.getString("mode")),
                    entries.keys().asSequence().associateWith {id->
                        require(id in reviewTools)
                        ToolRule.valueOf(entries.getString(id))
                    },
                    terms("paths"),terms("commands"),json.getBoolean("credentials")
                )
            }.getOrElse {ToolReviewPolicy(invalid=true)}
        }
    }
}
