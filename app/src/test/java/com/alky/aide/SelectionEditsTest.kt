package com.alky.aide

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class SelectionEditsTest {
    private val text="private\nval one = 1\nval shared = 2\nval last = 3\noutside"
    private val code=CodeSelection("src/Example.kt",text,8,text.indexOf("outside"))
    private val proposed="const val one = 11\n// extra\nval shared = 2\nconst val last = 33\n"

    @Test fun onlySelectedTextReachesModelAndNoToolsCanRun()=runBlocking {
        val engine=object:TurnEngine{
            override suspend fun next(history:JSONArray,allowed:Set<String>,onText:((String)->Unit)?):JSONObject {
                assertTrue(allowed.isEmpty())
                assertEquals(2,history.length())
                val payload=JSONObject(history.getJSONObject(1).getString("content"))
                assertEquals("Example.kt",payload.getString("file"))
                assertEquals(code.code,payload.getString("selection"))
                assertEquals("改成常量",payload.getString("request"))
                assertFalse(history.toString().contains("private"))
                assertFalse(history.toString().contains("outside"))
                return msg("assistant",JSONObject().put("replacement",proposed).toString())
            }
        }
        val review=engine.respondToSelection(code,SelectionAction.Edit,"改成常量"){}.review!!
        assertEquals(2,review.pending.size)
        assertEquals(text,review.expected)
    }

    @Test fun laterHunkMovesAfterInsertionAndCanStillBeRejected(){
        val review=code.review(proposed)
        val first=review.decide(0,true)
        assertEquals(1,first.pending.size)
        assertEquals(2,first.pending.single().ordinal)
        assertEquals("val last = 3\n",first.pending.single().let {first.expected.substring(it.from,it.until)})
        assertEquals(5,first.preview(0).first {it.sign=='-'}.old)
        val result=first.decide(0,false)
        assertEquals("private\nconst val one = 11\n// extra\nval shared = 2\nval last = 3\noutside",result.expected)
        assertEquals(1,result.accepted)
        assertEquals(1,result.rejected)
        assertEquals("outside",result.expected.substring(result.end))
    }

    @Test fun reverseOrderAndRejectRestLeaveUnselectedCodeIntact(){
        val review=code.review(proposed)
        val last=review.decide(1,true).decide(0,false)
        assertEquals(text.replace("val last = 3","const val last = 33"),last.expected)
        val all=review.decide(1,true).decide(0,true)
        assertEquals("private\n"+proposed+"outside",all.expected)
        assertEquals(all,review.acceptRemaining())
        assertEquals(text,review.decide(1,false).decide(0,false).expected)
    }

    @Test fun lineEndingsAndPartialTokensSurviveReview(){
        val source="中文😺 val cost = 400\r\nval discount = 1\r\n"
        val from=source.indexOf("400")
        val r=CodeSelection("a.kt",source,from,from+3).review("22")
        assertEquals("中文😺 val cost = 400",r.preview(0).first {it.sign=='-'}.text)
        assertEquals("中文😺 val cost = 22",r.preview(0).first {it.sign=='+'}.text)
        assertEquals(source.replace("400","22"),r.acceptRemaining().expected)
        val full=CodeSelection("a.kt",source,0,source.length)
        assertEquals("one\r\ntwo\r\n",full.parseReplacement("{\"replacement\":\"one\\ntwo\"}"))
        assertEquals("",full.parseReplacement("{\"replacement\":\"\"}"))
        assertEquals("",full.review("").acceptRemaining().expected)
        assertTrue(full.review(source).pending.isEmpty())
        assertThrows(IllegalArgumentException::class.java){CodeSelection("a.kt",source,3,5)}
        assertThrows(IllegalArgumentException::class.java){CodeSelection("a.kt",source,0,source.indexOf('\n'))}
    }

    @Test fun invalidOrTruncatedProposalsNeverBecomeSource(){
        for(raw in listOf("I fixed it","{}", """{"replacement":null}""","""{"replacement":123}""",
            "{\"replacement\":\"a\"","{\"replacement\":\"a\"}junk","{\"replacement\":\"a\",\"path\":\"b\"}")){
            assertTrue(raw,runCatching {code.parseReplacement(raw)}.isFailure)
        }
        assertThrows(IllegalArgumentException::class.java){CodeSelection("a","a".repeat(32001),0,32001)}
    }

    @Test fun acceptingEveryHunkWorksAcrossRepeatedLinesAndEmptyReplacements(){
        val rng=Random(754)
        fun randomText():String=List(rng.nextInt(1,25)){listOf("one","two","三","😺","", "shared").random(rng)}
            .joinToString("\n").ifEmpty {"\n"}
        repeat(200){
            val before=randomText()
            val after=if(it%12==0)"" else randomText()
            var review=CodeSelection("x","prefix$before suffix",6,6+before.length).review(after)
            while(review.pending.isNotEmpty()){
                val index=rng.nextInt(review.pending.size)
                assertTrue(review.preview(index).isNotEmpty())
                review=review.decide(index,true)
            }
            assertEquals("prefix$after suffix",review.expected)
        }
    }
}
