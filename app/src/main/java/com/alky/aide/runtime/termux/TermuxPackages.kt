package com.alky.aide

import android.content.pm.PackageManager
import android.os.Bundle
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal const val termuxPackagesTool = "termux_packages"

/** Explicit capabilities of the external Termux app. No free-form commands,
 * package sources, install flags or paths come from the model. */
internal object TermuxPackages {
    // Version checks must not run project files or depend on shell aliases.
    private val probes=mapOf(
        "python" to "bin/python -I -S --version",
        "python-pip" to "bin/python -I -m pip --version",
        "ffmpeg" to "bin/ffmpeg -version",
        "openjdk-17" to "lib/jvm/java-17-openjdk/bin/javac -version",
        "openjdk-21" to "lib/jvm/java-21-openjdk/bin/javac -version",
        "aapt2" to "bin/aapt2 version",
        "unzip" to "bin/unzip -v",
        "zip" to "bin/zip -v",
        "tar" to "bin/tar --version",
        "git" to "bin/git --version",
        "curl" to "bin/curl --version",
        "jq" to "bin/jq --version",
        "nodejs" to "bin/node --version",
        "rust" to "bin/rustc --version",
        "clang" to "bin/clang --version",
        "make" to "bin/make --version",
        "cmake" to "bin/cmake --version",
        "ninja" to "bin/ninja --version",
        "ripgrep" to "bin/rg --version",
        "tree" to "bin/tree --version",
        "file" to "bin/file --version"
    )
    val supportedNames:List<String> get()=probes.keys.toList()
    val description="Check installed package versions and executability or install missing tools in the external Termux app. "+
        "operation: check or install. packages: 1-8 names separated by spaces or commas, from "+probes.keys.joinToString()+
        ". Only install dependencies for the user-requested task. No shell commands, URLs or options. This does not change the built-in Bash or Python sandbox."

    class Request internal constructor(val install:Boolean,names:List<String>){
        val packages=names.toList()
        init {
            require(packages.size in 1..8 && packages==packages.distinct() && packages.all {it in probes}){"不支持的软件包"}
        }
        val summary=if(install)
            "在外部 Termux 中检查并安装缺少的软件包，完成后运行版本检查。\n"+packages.joinToString("、")+
                "\n会使用 Termux 已配置的包源和网络，可能安装或更新依赖，不会删除软件包。"
        else "在外部 Termux 读取安装状态并运行版本检查，不安装软件包。\n"+packages.joinToString("、")
        val script=scriptFor(install,packages)
    }

    fun parse(args:JSONObject):Request {
        require(args.keys().asSequence().toSet()==setOf("operation","packages")){"仅支持 operation 和 packages 参数"}
        val install=when(args.opt("operation")){
            "install"->true
            "check"->false
            else->error("operation 必须是 check 或 install")
        }
        val raw=args.opt("packages") as? String ?: error("请提供以空格或逗号分隔的包名")
        require(raw.length in 1..180 && raw.none {it.isISOControl()}){"包名列表无效"}
        val names=raw.trim(' ').split(Regex(""" *, *| +"""))
        require(names.size in 1..8 && names.all {it in probes}){
            "请选择 1 至 8 个受支持的 Termux 软件包，可选 "+probes.keys.joinToString()
        }
        return Request(install,names.distinct())
    }

    private fun scriptFor(install:Boolean,names:List<String>):String {
        val commands=names.joinToString("\n"){name->
            val probe=probes.getValue(name)
            "$name) timeout 12 \"\$PREFIX/${probe.substringBefore(' ')}\" ${probe.substringAfter(' ')} ;;"
        }
        val setup=if(!install)"" else $$"""
            exec 9>>"$HOME/.aide-environment.lock" || exit 10
            flock -xn 9 || exit 11
            missing=()
            for package in "$@"; do
                if ! installed "$package"; then missing+=("$package"); fi
            done
            if (( ${#missing[@]} > 0 )); then
                export DEBIAN_FRONTEND=noninteractive
                apt-get -o Acquire::AllowInsecureRepositories=false update >/dev/null 2>&1 || exit 12
                apt-get install -y --no-remove --no-upgrade -o APT::Get::AllowUnauthenticated=false -o Dpkg::Options::=--force-confold "${missing[@]}" >/dev/null 2>&1 || exit 13
            fi
        """.trimIndent()
        return $$"""
            set -eu
            cd "$HOME"
            export LC_ALL=C
            export PATH="$PREFIX/bin:/system/bin"
            unset PYTHONPATH PYTHONHOME NODE_OPTIONS JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS
            command -v dpkg-query >/dev/null || exit 10
            set -- $${names.joinToString(" ")}
            installed() {
                meta=$(dpkg-query -W -f='${Status}|${Version}' "$1" 2>/dev/null) || return 1
                [[ "$meta" == *" ok installed|"* ]]
            }
            probe() {
                case "$1" in
                    $$commands
                    *) return 1 ;;
                esac
            }
            $$setup
            for package in "$@"; do
                state=missing
                version=-
                if installed "$package"; then
                    version=${meta#*|}
                    if probe "$package" </dev/null >/dev/null 2>&1; then state=ready; else state=broken; fi
                fi
                printf 'AIDE_PACKAGE %s %s %s\n' "$package" "$state" "$version"
            done
        """.trimIndent()
    }

    private val line=Regex("""AIDE_PACKAGE ([a-z0-9-]+) (ready|missing|broken) ([0-9a-zA-Z.:+_~-]{1,80})""")
    // Only return known package names, versions and local messages. Neither
    // package-manager output nor unrelated terminal history reaches the model.
    internal fun report(request:Request,exit:Int?,output:String,error:Boolean=false):ToolResult {
        if(error || exit!=0)return ToolResult.failure(when(exit){
            10->"外部 Termux 环境未初始化或不可写。"
            11->"Termux 正在处理其他环境任务，请等待完成后检查软件包。"
            12->"无法刷新 Termux 包索引，请检查网络、软件源与签名。"
            13->"Termux 安装未成功，请先检查软件包状态和可用空间。"
            else->"未收到成功的 Termux 回执，请检查外部应用授权、命令权限和 Termux 初始化状态。"
        })
        val values=mutableMapOf<String,String>()
        var incomplete=false
        for(row in output.lineSequence()){
            val m=line.matchEntire(row) ?: continue
            val (name,state,version)=m.destructured
            if(name !in request.packages || name in values || (state=="missing")!=(version=="-"))
                return ToolResult.failure("Termux 软件包回执不匹配，请重新检查。")
            if(state!="ready")incomplete=true
            values[name]=when(state){
                "ready"->"$name $version · 已安装，版本命令运行成功"
                "broken"->"$name $version · 已安装，版本命令失败"
                else->"$name · 未安装"
            }
        }
        if(values.size!=request.packages.size)return ToolResult.failure("Termux 软件包回执不完整，请重新检查。")
        val details=request.packages.joinToString("\n"){values.getValue(it)}
        return if(incomplete && request.install)ToolResult.failure("Termux 安装后仍有工具不可用\n"+details)
            else ToolResult.success("Termux 软件包检查完成\n"+details)
    }

    private class Pending(val request:Request,val answer:CompletableDeferred<ToolResult>)
    private val jobs=ConcurrentHashMap<String,Pending>()
    internal fun finish(id:String,result:Bundle?):Boolean {
        val job=jobs.remove(id) ?: return false
        val exit=result?.takeIf {it.containsKey("exitCode")}?.getInt("exitCode")
        job.answer.complete(report(job.request,exit,result?.getString("stdout").orEmpty(),!result?.getString("errmsg").isNullOrBlank()))
        return true
    }
    internal suspend fun await(request:Request,dispatch:(String)->Unit):ToolResult {
        val id=UUID.randomUUID().toString()
        val job=Pending(request,CompletableDeferred())
        jobs[id]=job
        try {
            currentCoroutineContext().ensureActive()
            dispatch(id)
            return withTimeoutOrNull(if(request.install)900_000L else 120_000L){job.answer.await()}
                ?: ToolResult.failure("Termux 回执超时，之前的命令可能仍在执行，请先检查软件包状态。")
        } finally {
            jobs.remove(id)
            job.answer.cancel()
        }
    }
}

// Called only after the same per-turn tool review as other build operations.
internal suspend fun Workspace.runTermuxPackages(request:TermuxPackages.Request):String {
    check(context.checkSelfPermission(termuxPermission)==PackageManager.PERMISSION_GRANTED){"需要允许 AIDE 运行外部 Termux 命令"}
    return TermuxPackages.await(request){id->
        dispatchTermux(id,request.script,false,if(request.install)"安装开发工具" else "检查开发工具",callbackHost="terminal")
    }.requireSuccess()
}
