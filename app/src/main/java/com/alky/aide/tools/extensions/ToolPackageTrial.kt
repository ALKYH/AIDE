package com.alky.aide

import android.content.Context
import org.json.JSONObject

/** Review and commit are distinct UI actions. The ticket binds the exact tested
 * bytes and input fixtures to this project and revision. It is never persisted. */
internal class ToolPackageTrial private constructor(
    private val engine:AgentPython,private val gate:ToolReviewGate,
    private val previous:ToolVersions?,private val item:PythonToolPackage,
    private val registering:Boolean,val output:String
) {
    private fun checkPolicy() {
        val id=if(registering)registerPythonTool else callPythonTool
        engine.checkActionAllowed(id)
        for(input in listOf(item.action.sample)+item.fixtures.values){
            val review=JSONObject().put("code",item.action.program(input)).put("name",item.action.name)
                .put("description",item.action.description)
            if(registering)review.put("action",if(previous==null)"create" else "update")
            check(gate.permitted(id,review) && gate.permitted(pythonTool,review)){"调用已被审批规则禁止"}
        }
    }

    suspend fun commit(){
        check(registering){"试用不会修改工具"}
        engine.storage {
            checkPolicy()
            it.installPackage(previous,item)
        }
    }

    companion object {
        suspend fun approved(context:Context,project:String,gate:ToolReviewGate,
            previous:ToolVersions?,item:PythonToolPackage,registering:Boolean):ToolPackageTrial {
            val engine=AgentPython(context,project)
            val review=ToolPackageTrial(engine,gate,previous,item,registering,"")
            val name=item.action.name
            if(registering)check(previous==null || item.newerThan(previous.current)){"版本必须高于现有工具"}
            else check(previous!=null && previous.current.action.copy(sample=item.action.sample)==item.action &&
                previous.current.permissions==item.permissions && item.fixtures.isEmpty()){"工具已变更"}
            engine.storage {files->
                check(files.versions().find {it.current.action.name==name}==previous){"工具已变更，请重新审阅"}
                review.checkPolicy()
            }
            return RuntimeRegistry.manual(context,project,pythonTool,"工具包隔离试运行"){
                val samples=mapOf("sample" to item.action.sample)+item.fixtures
                val results=mutableListOf<String>()
                for((test,input) in samples){
                    review.checkPolicy()
                    val result=engine.run(item.action.program(input),dryRun=true,isolated=true)
                    results.add("$test\n"+result.take(2048)+if(result.length>2048)"\n…（已截断）" else "")
                }
                ToolPackageTrial(engine,gate,previous,item,registering,results.joinToString("\n\n"))
            }
        }
    }
}
