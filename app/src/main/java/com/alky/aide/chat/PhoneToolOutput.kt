package com.alky.aide

import org.json.JSONObject

internal const val phonePreparing="正在准备手机操作"

// The task may include dictated text or a pasted instruction. Only keep a launcher label.
internal fun phoneToolArguments(args:JSONObject):String {
    val app=(args.opt("app") as? String)?.trim().orEmpty()
    return if(app.length in 1..128 && app.none {it.isISOControl()} && !SkyVisual.blocked(app))"应用 · $app" else ""
}

/** Separate transport markers from what is shown, without modifying the model's receipt. */
internal fun JSONObject.phoneOutput(raw:String):String {
    val body=raw.trim().removePrefix("助手 · ")
    val value=if(body.startsWith("Skydive · "))"phone-use · "+body.removePrefix("Skydive · ") else body
    ResearchFiles.id(value)?.let {put("noteId",it)}
    return ResearchFiles.display(value).removePrefix("phone-use · ").trim()
}

// A small tail of device phases, never screenshots, raw UI trees or input fields.
internal fun JSONObject.appendPhoneProgress(value:String):Boolean {
    if(optString("name")!=phoneTool || optString("state")!="running")return false
    val status=value.trim().take(300).replace('\n',' ').replace('\r',' ')
    if(status.isBlank() || status==optString("detail"))return false
    val tail=optString("progress").lines().takeLast(11).filter(String::isNotBlank)
    put("progress",(tail+status).joinToString("\n"))
    put("detail",status)
    return true
}

internal fun String.legacyPhoneReply()=startsWith("phone-use · ") || startsWith("Skydive · ")

internal enum class PhoneTurnKind { None, DeviceOnly, Mixed }

// A service-owned call has no workspace snapshot. A mixed turn can still
// contain ordinary file edits which must retain their review and undo affordances.
internal fun GroupedTranscript.phoneTurn(index:Int,kind:(String)->ToolKind):PhoneTurnKind {
    val start=rows.getOrNull(index)?.undoOffset ?: return PhoneTurnKind.None
    val family=toolFamily(phoneTool)
    var phone=false
    var other=false
    for(i in index downTo 0){
        val row=rows[i]
        if(row.offset<start)break
        if(row.role=="助手" && row.body.legacyPhoneReply())phone=true
        if(row.role=="工具" && row.body.startsWith('@')){
            val ids=batches[row.offset] ?: listOf(row.body.drop(1))
            for(id in ids){
                if(kind(id).family==family)phone=true else other=true
            }
        }
        if(phone && other)return PhoneTurnKind.Mixed
    }
    return if(phone)PhoneTurnKind.DeviceOnly else PhoneTurnKind.None
}

// Earlier overlay turns stored just an assistant line. Render a read-only card in
// place, preserving historical offsets, undo ownership and the original transcript.
internal fun legacyPhoneRecord(body:String):JSONObject=JSONObject().apply {
    put("name",phoneTool)
    put("state","recorded")
    val output=phoneOutput(body)
    put("detail",output).put("summary",output.lineSequence().firstOrNull().orEmpty().take(180))
}

/** Decode old phone records only in the UI. Do not rewrite the user's history. */
internal fun JSONObject.forToolDisplay():JSONObject {
    if(optString("name")!=phoneTool)return this
    val args=optString("arguments")
    val body=optString("detail")
    if(args.startsWith("app · "))put("arguments",phoneToolArguments(JSONObject().put("app",args.removePrefix("app · "))))
    if(optString("state")=="running"){
        if(body=="正在执行 $phoneTool" || body=="app · ")put("detail",phonePreparing)
    }else if(body.startsWith("助手 · ") || body.legacyPhoneReply()){
        val output=phoneOutput(body)
        put("detail",output).put("summary",output.lineSequence().firstOrNull().orEmpty().take(180))
    }
    return this
}
