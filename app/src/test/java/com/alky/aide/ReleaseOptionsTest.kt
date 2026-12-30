package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleaseOptionsTest {
    private fun release()=JSONObject().put("tag_name","v3.5.10").put("draft",false).put("prerelease",false)
        .put("assets",JSONArray(listOf("lite","full").map { edition ->
            JSONObject().put("name","AIDE-v3.5.10-$edition.apk").put("size",12345)
                .put("browser_download_url","https://example.invalid/redirect")
                .put("state","uploaded").put("digest","sha256:"+"b".repeat(64))
        }))

    @Test fun stableReleaseUsesMatchingEditionAndTrustedRepository(){
        for(full in listOf(false,true)){
            val choice=checkNotNull(latestRelease(release(),"3.5.9",full))
            val suffix=if(full)"full" else "lite"
            assertEquals("https://github.com/ALKYH/AIDE/releases/download/v3.5.10/AIDE-v3.5.10-$suffix.apk",choice.url)
            assertNull(latestRelease(release(),"3.5.10",full))
            assertNull(latestRelease(release(),"4.0.0",full))
        }
    }
    @Test fun noFallbackToAnotherEditionOrUnverifiedDownloads(){
        fun reject(data:JSONObject)=assertTrue(runCatching {latestRelease(data,"3.5.3",true)}.isFailure)
        for(key in listOf("draft","prerelease"))reject(release().put(key,true))
        reject(release().put("tag_name","v3.5.11-beta"))
        reject(release().apply {getJSONArray("assets").remove(1)})
        reject(release().apply {getJSONArray("assets").apply {put(getJSONObject(1))}})
        for((k,v) in listOf("state" to "starter","digest" to "x","size" to 0,"size" to Long.MAX_VALUE))
            reject(release().apply { getJSONArray("assets").getJSONObject(1).put(k,v) })
    }
    @Test fun publicChecksumsAreStrictAndEditionSpecific(){
        val hash="c".repeat(64)
        val text="$hash  AIDE-v3.5.10-full.apk\r\n$hash  AIDE-v3.5.10-lite.apk\n"
        assertEquals(hash,publishedRelease(text,"3.5.3",true)?.digest)
        assertNull(publishedRelease(text,"3.5.10",false))
        for(bad in listOf(text+text,text.replace("-lite.apk","-full.apk"),text.replace("  ","  ../"),
            text.replace("3.5.10","3.5.10-rc"),text.replace(hash,hash.drop(1))))
            assertTrue(runCatching {publishedRelease(bad,"3.5.3",false)}.isFailure)
    }
    @Test fun scheduleAndClockChanges(){
        assertTrue(updateDue(8000,0,"daily"))
        assertFalse(updateDue(8000,0,"off"))
        assertFalse(updateDue(dayMillis,1,"daily"))
        assertTrue(updateDue(dayMillis+1,1,"daily"))
        assertFalse(updateDue(dayMillis+1,1,"weekly"))
        assertTrue(updateDue(7*dayMillis+1,1,"weekly"))
        assertTrue(updateDue(5,9,"weekly"))
    }
    @Test fun noUnsolicitedRetriesOrLearningFromReadOnlyAndPrivateTurns(){
        fun turn(text:String="每次先验证，再汇总",tools:Set<String> = knowledgeTools)=
            KnowledgeTurn(KnowledgeState(),tools,null,text)
        assertNull(turn("仅限本次，每次先验证，再汇总").afterExecution(pythonTool,true))
        assertNull(turn(tools=setOf(readSkillTool)).afterExecution(pythonTool,true))
        assertNull(turn().apply {afterExecution(manageSkillTool,false)}.afterExecution(pythonTool,true))
        val current=turn()
        assertNull(current.afterExecution("read_file",true))
        assertNull(current.afterExecution(pythonTool,false))
        assertNotNull(current.afterExecution(pythonTool,true))
        assertNull(current.afterExecution(pythonTool,true))
    }
    @Test fun recurringWorkRequiresBothRepetitionAndSteps(){
        assertTrue(recurringProcedure("每次都先排序，再验证。"))
        assertTrue(recurringProcedure("Weekly task: first reconcile, then verify"))
        assertFalse(recurringProcedure("仅限本次，每周都先排序，再验证。"))
        assertFalse(recurringProcedure("每次报告都用蓝色"))
        assertFalse(recurringProcedure("先下载再验证"))
    }
}
