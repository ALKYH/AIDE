package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ToolPreflightTest {
    private fun edit(from:String="bad",to:String="good",line:String="0",column:String="0")=
        JSONObject().put("path","app.kt").put("line",line).put("column",column).put("before",from).put("after",to)
    private fun call(id:String,name:String,args:String)=JSONObject().put("id",id)
        .put("function",JSONObject().put("name",name).put("arguments",args))
    private fun batch(vararg calls:JSONObject)=JSONObject().put("tool_calls",JSONArray(calls.toList()))

    @Test fun anchorReportsLocationAndPreservesSource(){
        val change=sourceReplacement("一\r\nabc def\nlast",edit("def\nlast","正确"))
        assertEquals(SourceReplacement("一\r\nabc 正确",2,5),change)
        assertEquals("A  B",sourceReplacement("A bad B",edit(to="")).text)
    }

    @Test fun anchorRejectsAmbiguityOverlapsAndMissingSnippets(){
        for((text,part) in listOf("bad bad" to "bad","aaa" to "aa","a b" to " ","foo" to "bar")){
            assertThrows(IllegalArgumentException::class.java){sourceReplacement(text,edit(part))}
        }
    }

    @Test fun exactCoordinatesNeverRelocateEvenWhenUnique(){
        assertThrows(IllegalArgumentException::class.java){sourceReplacement("a bad",edit(line="1",column="2"))}
        assertThrows(IllegalArgumentException::class.java){sourceReplacement("bad",edit(line="1"))}
        assertEquals("a good",sourceReplacement("a bad",edit(line="1",column="3")).text)
    }

    @Test fun missingOrCoercedContentCannotClearAFile(){
        val args=JSONObject().put("path","file.txt")
        assertThrows(IllegalArgumentException::class.java){validateEdit("write_file",args)}
        for(value in listOf(JSONObject.NULL,42,true,JSONArray())){
            assertThrows(IllegalArgumentException::class.java){validateEdit("write_file",args.put("content",value))}
            assertThrows(IllegalArgumentException::class.java){validateEdit("replace_at",edit().put("after",value))}
        }
        validateEdit("write_file",args.put("content",""))
    }

    @Test fun malformedBatchIsRejectedBeforeReturningAnyTools(){
        val one=call("a","build_apk","{}")
        for(two in listOf(call("a","build_apk","{}"),call("b","write_file","{}"),call("c","list_files","{}secret"),
            call("","list_files","{}"),call("d","replace_at",edit().put("line",1.25).toString()),call("e","list_files","{secret"))){
            val error=assertThrows(InvalidToolBatch::class.java){nativeToolArguments(batch(one,two))}
            assertFalse(error.message.orEmpty().contains("secret"))
        }
        assertNull(nativeToolArguments(JSONObject()))
        assertEquals(2,nativeToolArguments(batch(one,call("b","replace_at",edit().toString())))?.size)
    }
}
