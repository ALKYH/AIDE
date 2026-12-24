package com.alky.aide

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
    @Test fun designContractUsesNativePublishAndQuestionTools(){
        val instructions=schemeInstructions("contract",null)
        assertTrue(askUserTool in instructions && publishSchemeTool in instructions)
        val tools=agentToolDefinitions(setOf(publishSchemeTool))
        assertEquals(1,tools.length())
        assertEquals("spec",tools.getJSONObject(0).getJSONObject("function")
            .getJSONObject("parameters").getJSONArray("required").getString(0))
    }
}
