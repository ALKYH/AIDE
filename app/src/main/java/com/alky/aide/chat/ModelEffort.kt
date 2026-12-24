package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject

private val commonEfforts=listOf("none","minimal","low","medium","high","xhigh")
private val effortName=Regex("[a-z][a-z0-9_-]{0,31}")

internal fun effortKey(endpoint:String,model:String)="effort."+chatDigest(endpoint+":"+model)

internal fun JSONArray.effortNames():List<String> = (0 until length()).mapNotNull {index->
    val name=when(val item=opt(index)){
        is JSONObject->(item.opt("reasoningEffort") ?: item.opt("reasoning_effort") ?: item.opt("effort")) as? String
        is String->item
        else->null
    }
    name?.takeIf {it.matches(effortName)}
}.distinct()

// An omitted capability list is common on custom endpoints. Keep the wire
// request unchanged until the user explicitly selects a level. An advertised
// empty list means that the service offers no choices.
internal fun advertisedEfforts(raw:String,model:String):List<String>? =
    runCatching {JSONObject(raw).optJSONArray(model)?.effortNames()}.getOrNull()

internal fun effortOptions(raw:String,model:String):List<String> =
    if(model.isBlank() || model==offlineModel)emptyList() else advertisedEfforts(raw,model) ?: commonEfforts
