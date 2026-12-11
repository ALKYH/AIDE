package com.alky.aide

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ToolchainSchemeTest {
    @Test fun builtinPlansRoundTrip(){
        builtinSchemes.forEach {assertEquals(it,ToolchainScheme.parse(it.json()))}
    }
    @Test fun rejectsUnrecognizedFieldsAndEscapingOutputs(){
        val valid=JSONObject(builtinSchemes.last().json())
        assertThrows(IllegalArgumentException::class.java){ToolchainScheme.parse(valid.put("shell","echo x").toString())}
        valid.remove("shell")
        listOf("../app","/tmp/file","a/../b",".git/config","bad\\path","a//b").forEach {path->
            assertThrows(IllegalArgumentException::class.java){ToolchainScheme.parse(valid.put("outputs",JSONArray().put(path)).toString())}
        }
        assertThrows(IllegalArgumentException::class.java){
            ToolchainScheme.parse(valid.put("outputs",JSONArray(listOf("dir/file","dir"))).toString())
        }
    }
    @Test fun rejectsWrongTypesAndUnknownVersion(){
        val python=JSONObject(builtinSchemes[1].json())
        python.getJSONArray("steps").getJSONObject(0).put("args",JSONArray().put(1))
        assertThrows(IllegalArgumentException::class.java){ToolchainScheme.parse(python.toString())}
        assertThrows(IllegalArgumentException::class.java){ToolchainScheme.parse(JSONObject(builtinSchemes[0].json()).put("scheme","v2").toString())}
    }
    @Test fun argumentsStayDistinct(){
        val step=SchemeStep("print",listOf("printf","%s","space ' and \$HOME"))
        val script=ToolchainScheme("demo","Demo",SchemeEngine.Termux,listOf(step)).termuxScript("/transfer","hash")
        assertTrue(script.contains("command 'printf' '%s' 'space '\"'\"' and \$HOME' || exit \$?"))
    }
    @Test fun modelProposesWithoutToolAccess()=runBlocking{
        val plan=builtinSchemes[1].copy(id="my-check",name="My check")
        val engine=object:TurnEngine{
            override suspend fun next(history:JSONArray,allowed:Set<String>,onText:((String)->Unit)?):JSONObject {
                assertTrue(allowed.isEmpty())
                assertEquals("Run tests",history.getJSONObject(1).getString("content"))
                return msg("assistant","```json\n"+plan.json()+"\n```")
            }
        }
        assertEquals(plan,generateScheme(engine,"contract","Run tests"))
    }
}
