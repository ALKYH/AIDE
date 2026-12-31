package com.alky.aide

import org.json.JSONObject

internal val workspaceActions=sharedInspectionTools + WorkspaceAssets.tools + pythonActions +
    setOf(pythonTool,termuxPackagesTool,"write_file","replace_at")

/** A per-turn workspace. Both hosts supply live reviews and their own storage grants.
 * The editor hooks are deliberately absent in detached workflows. */
internal class WorkspaceActions(
    private val ws:Workspace,
    private val files:FileToolSession,
    private val sampleOnly:Boolean,
    private val local:Boolean,
    private val policy:()->ToolReviewPolicy,
    private val flush:()->Unit={},
    private val changed:(String,String)->Unit={_,_->}
) {
    suspend fun execute(name:String,args:JSONObject,author:DeviceAuthor,
                        python:()->PythonWorkspace,review:suspend (JSONObject,String)->Unit):String {
        return when(name){
            "write_file","replace_at"->files.edit(name,args,author,sampleOnly,flush,changed){details->
                review(args,details)
                true
            }
            in pythonActions->AgentPython(ws.context,ws.projectId).dispatch(name,args,python()){preview->
                review(preview,"")
                true
            }
            pythonTool->{
                review(args,"")
                python().run(AgentPython(ws.context,ws.projectId),args.getString("code"))
            }
            termuxPackagesTool->{
                val request=TermuxPackages.parse(args)
                review(args,request.summary)
                check(ws.context.getSharedPreferences("studio",0).getString("execution.packages","off")=="on"){
                    "外部 Termux 工具管理已关闭"
                }
                ws.runTermuxPackages(request)
            }
            in sharedInspectionTools,in WorkspaceAssets.tools->{
                review(args,"")
                files.runApproved(name,args,author,local,policy)
            }
            else->error("不支持的工作区工具")
        }
    }
}
