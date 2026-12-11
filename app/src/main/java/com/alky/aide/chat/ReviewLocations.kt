package com.alky.aide

import org.json.JSONObject

internal data class ReviewLocation(val path:String,val line:Int)

// Accept only project-relative references; openFile validates the resolved path again.
internal fun reviewLocations(result:String):List<ReviewLocation> {
    val locations=linkedSetOf<ReviewLocation>()
    fun add(path:String,line:Int){
        if(line>0 && path.isNotBlank() && !path.startsWith('/') && !path.contains(':') &&
            !path.contains('\\') && path.split('/').none {it==".."}) locations+=ReviewLocation(path.removePrefix("./"),line)
    }
    val findings=runCatching {JSONObject(result).optJSONArray("findings")}.getOrNull()
    if(findings!=null)for(i in 0 until findings.length()){
        val loc=findings.optJSONObject(i)?.optJSONObject("code_location") ?: continue
        add(loc.optString("absolute_file_path"),loc.optJSONObject("line_range")?.optInt("start") ?: 0)
    }
    val reference=Regex("""(?:^|[\s(\x60])([\w./-]+\.[\w]+)(?::|#L)(\d+)""")
    reference.findAll(result).take(30).forEach {m->add(m.groupValues[1],m.groupValues[2].toIntOrNull() ?: 0)}
    return locations.take(10)
}
