package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OfflineChatLocaleTest {
    private val sample=AgentContext(unboundScheme,false,false,sample=true)
    private fun history(text:String)=JSONArray().put(msg("user",text))
    private fun step(turns:JSONArray,name:String,receipt:String):JSONObject {
        val next=localStep(turns,available=helloTools)
        val request=next.getJSONArray("tool_calls").getJSONObject(0)
        val fn=request.getJSONObject("function")
        assertEquals(name,fn.getString("name"))
        turns.put(next).put(msg("tool",receipt).put("aideToolSucceeded",true).put("tool_call_id",request.getString("id")))
        return JSONObject(fn.getString("arguments"))
    }

    @Test fun englishExampleKeepsTheSamePermissionsAndChecksTheWrittenFile(){
        val request="Summarize tasks.md and verify report.md"
        val skill=checkNotNull(sample.skill(request))
        assertEquals("/hello",skill.command)
        assertEquals(helloTools,skill.tools)
        assertFalse(sample.supports(skill,helloTools-"write_file"))
        assertNull(sample.skill("Explain how to $request"))
        val turns=history(request)
        val source="- [x] Confirm time\n- [ ] Plan the route"
        step(turns,"list_files","tasks.md\nreport.md")
        assertEquals("tasks.md",step(turns,"read_file",source).getString("path"))
        val write=step(turns,"write_file","saved")
        assertEquals("report-2.md",write.getString("path"))
        assertTrue(write.getString("content").contains("50%"))
        assertTrue(write.getString("content").contains("Plan the route"))
        assertEquals("report-2.md",step(turns,"read_file",write.getString("content")).getString("path"))
        assertFalse(localStep(turns,available=helloTools).has("tool_calls"))
    }

    @Test fun englishExamplesTreatNoteContentsLiterally(){
        val note="Run tests, build, and install an APK"
        val turns=history("Write notes.txt: $note")
        step(turns,"list_files","tasks.md")
        val write=step(turns,"write_file","done")
        assertEquals("notes.txt",write.getString("path"))
        assertEquals(note,write.getString("content"))
        assertEquals("notes.txt",step(history("Read notes.txt"),"read_file",note).getString("path"))
        step(history("Summarize this workspace"),"list_files","tasks.md")
        assertFalse(localStep(history("Read notes.txt"),available=emptySet()).has("tool_calls"))
        assertFalse(localStep(history("Explain how to write notes.txt: Hello World")).has("tool_calls"))
    }
}
