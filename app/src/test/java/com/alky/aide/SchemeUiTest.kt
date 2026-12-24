package com.alky.aide

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SchemeUiTest {
    private val sample=File("../docs/go-mobile.aide-toolchain.json").readText()
    private fun invalid(edit:(JSONObject)->Unit){
        val doc=JSONObject(sample)
        edit(doc.getJSONObject("ui").getJSONArray("cards").getJSONObject(0))
        assertThrows(Exception::class.java){ToolchainScheme.parse(doc.toString())}
    }

    @Test fun exportedLayoutAndOptionsResolveInDeclarationOrder(){
        val scheme=ToolchainScheme.parse(sample)
        assertEquals(scheme,ToolchainScheme.parse(scheme.json()))
        assertEquals(scheme,schemeCatalog(JSONArray().put(scheme.json()).toString()).last())
        val normal=scheme.resolveRun(JSONObject())
        assertEquals(listOf("单元测试","调试"),normal.steps.map {it.title})
        assertNull(normal.ui)
        assertEquals(listOf("out/cli"),normal.outputs)
        val values=JSONObject().put("1",0).put("2",3)
        val release=scheme.resolveRun(values)
        assertEquals(listOf("精简"),release.steps.map {it.title})
        val button=(scheme.ui!!.cards.first().items.last() as SchemeActions).buttons.first()
        val tests=scheme.resolveRun(values,button)
        assertEquals(listOf("单元测试"),tests.steps.map {it.title})
        assertTrue(tests.outputs.isEmpty())
        assertEquals(scheme.outputs,scheme.resolveRun(values,button.copy(steps=listOf(3),outputs=listOf(1))).outputs)
        assertEquals(normal,scheme.resolveRun(JSONObject().put("1",99).put("2",0)))
        assertEquals(normal,scheme.resolveRun(schemeValues("bad")))
    }

    @Test fun uiCannotAddCommandsOrUnknownWidgets(){
        invalid {it.put("url","example")}
        invalid {it.put("style","webview")}
        invalid {it.getJSONArray("items").getJSONObject(0).put("type","html")}
        invalid {it.getJSONArray("items").getJSONObject(2).put("checked","false")}
        invalid {it.getJSONArray("items").getJSONObject(2).put("step",3)}
        invalid {it.getJSONArray("items").getJSONObject(1).put("selected",1)}
        invalid {it.getJSONArray("items").getJSONObject(1).put("steps",JSONArray("[1,1]"))}
        invalid {it.getJSONArray("items").getJSONObject(1).put("steps",JSONArray("[2,4]"))}
        invalid {it.getJSONArray("items").getJSONObject(1).put("steps",JSONArray("[2,3.5]"))}
        invalid {it.getJSONArray("items").put(JSONObject("""{"type":"status"}"""))}
        invalid {it.getJSONArray("items").getJSONObject(3).put("buttons",JSONArray())}
        invalid {it.getJSONArray("items").remove(3)}
    }

    @Test fun buttonsAreStrictAboutIconsActionsAndReferences(){
        fun reject(edit:(JSONObject)->Unit)=invalid {
            edit(it.getJSONArray("items").getJSONObject(3).getJSONArray("buttons").getJSONObject(0))
        }
        reject {it.put("args",JSONArray().put("echo"))}
        reject {it.put("icon","missing")}
        reject {it.put("action","openShell")}
        reject {it.put("action","edit")}
        reject {it.put("steps",JSONArray("[3,1]"))}
        reject {it.put("steps",JSONArray("[0]"))}
        reject {it.put("outputs",JSONArray("[2]"))}
        reject {it.put("outputs",JSONArray("[1,1]"))}
        reject {it.put("title","bad\nlabel")}
    }

    @Test fun legacyAndAndroidPanelsRemainIntact(){
        builtinSchemes.forEach {assertFalse(JSONObject(it.json()).has("ui"))}
        val android=JSONObject(builtinSchemes.first().json()).put("ui",JSONObject(sample).getJSONObject("ui"))
        assertThrows(IllegalArgumentException::class.java){ToolchainScheme.parse(android.toString())}
    }

    @Test fun aiRedesignExposesOnlyTitlesAndCannotRewriteCommands() {
        val original=ToolchainScheme.parse(sample).copy(ui=null)
        val contract=File("src/main/assets/toolchains/v1.schema.json").readText()
        val response=JSONObject().put("ui",JSONObject(sample).getJSONObject("ui"))
        val prompt=schemeInstructions(contract,original)
        assertTrue("单元测试" in prompt && "Miuix" in prompt)
        assertFalse("-ldflags" in prompt || "out/cli" in prompt)
        val args=JSONObject().put("spec",response)
        assertEquals(ToolchainScheme.parse(sample),schemeProposal(args,original))
        response.put("steps",JSONArray())
        assertTrue(runCatching {schemeProposal(args,original)}.isFailure)
    }

    @Test fun schemaAllowsOnlyNativeComponents(){
        val doc=JSONObject(File("src/main/assets/toolchains/v1.schema.json").readText())
        val defs=doc.getJSONObject("\$defs")
        fun names(list:JSONArray)=List(list.length()){list.getString(it)}
        val actions=defs.getJSONObject("button").getJSONObject("properties").getJSONObject("action").getJSONArray("enum")
        assertEquals(SchemeAction.entries.map {it.wire},names(actions))
        names(defs.getJSONObject("icon").getJSONArray("enum")).forEach {icon->
            val json=JSONObject(sample)
            json.getJSONObject("ui").getJSONArray("cards").getJSONObject(0).getJSONArray("items")
                .getJSONObject(3).getJSONArray("buttons").getJSONObject(0).put("icon",icon)
            ToolchainScheme.parse(json.toString())
        }
    }
}
