package com.alky.aide

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class ResearchWebTest {
    @Test fun routeByGoalWithoutSpecificActions() {
        for(task in listOf("写一篇极光的图文笔记","上网对比两种桥梁的结构","搜集材料复制粘贴整理一个图文并茂的笔记",
            "帮我做一份关于铁塔的图文笔记，讲清楚它如何被保留下来","帮我整理一份关于望远镜的笔记，附上出处"))
            assertEquals(task,task,emptyList<SkyTarget>().naturalPhoneTask(task))
        assertFalse(ResearchGoal.matches(SkyRequest("写一篇极光的图文笔记",PhoneHandoff("Browser"))))
        assertFalse(ResearchGoal.illustrated("网上查一下和整理资料"))
    }

    @Test fun noImplicitSearchForLocalOrPrivateTasks() {
        listOf("如何整理图文笔记","不要联网，整理一篇极光图文笔记","整理当前网页的图文笔记",
            "登录网站搜索资料做笔记","查一下我的文件并整理","请搜索当前项目并总结","搜索并总结 API Key 的内容",
            "搜索并总结 alice@example.org 的经历","搜索并总结后发给家人","网上搜索资料并保存到备忘录",
            "搜索并总结 https://example.org/abc","请帮我修复搜索笔记功能").forEach {
            assertFalse(it,ResearchGoal.matches(it))
        }
        assertFalse(ResearchGoal.validQuery("bob@example.org"))
        assertFalse(ResearchGoal.validQuery("weather\nforecast"))
    }

    @Test fun rejectPrivateAddressesAndActions() {
        for(ip in listOf("0.0.0.0","127.0.0.1","192.168.1.5","100.64.0.1","169.254.169.254","::1",
            "::ffff:127.0.0.1","fd00::1","2001:db8::1","fe80::1","198.51.100.12"))
            assertFalse(ip,ResearchWeb.publicIp(InetAddress.getByName(ip)))
        assertTrue(ResearchWeb.publicIp(InetAddress.getByName("192.0.66.161")))
        for(raw in listOf("http://example.org/","https://intranet.local/","https://127.0.0.1/",
            "https://u:p@example.org/","https://example.org:8443/", "https://example.org/a?token=abc",
            "https://example.org/%6cogin","javascript:alert(1)"))assertNull(raw,ResearchWeb.url(raw))
        assertEquals("https://www.example.org/news",ResearchWeb.url("https://www.example.org/news#top").toString())
    }

    @Test fun unwrapOnlyPublicSearchHits() {
        val doc=Jsoup.parse("""<div class=result>
            <a class=result__a href="/l/?uddg=https%3A%2F%2Fexample.org%2Fscience">Research</a>
            <p class=result__snippet>Evidence</p></div>
            <a class=result__a href="https://example.org/science">Duplicate</a>
            <a class=result__a href="/l/?uddg=https%3A%2F%2F127.0.0.1">Local</a>
            <a class=result__a href="https://bing.com/ck?u=a1%25">Broken</a>""","https://duckduckgo.com/")
        val result=ResearchWeb.searchResults(doc).single()
        assertEquals("https://example.org/science",result.url.toString())
        assertEquals("Evidence",result.description)
    }

    @Test fun extractRelevantPublicTextAndIllustrations() {
        val url="https://news.example.org/story".toHttpUrl()
        val doc=Jsoup.parse("""<title>Observations</title><meta property=og:image content="/default-share.jpg">
            <meta property=og:image content="/opengraph-image?123"><main><form>private text</form><script>secret</script><p hidden>hidden message</p>
            <p>${"Public facts and useful details. ".repeat(12)}</p>
            <img src="/logo.jpg"><img src="/other.png"><img data-src="/mirror.jpg" alt="telescope">
            <a href="/related">Related source</a><a href="https://other.example.net/abc">Unexpected</a></main>""",url.toString())
        val page=ResearchWeb.article(doc,ResearchHit(url,"Observations",""),listOf("telescope"))!!
        assertTrue(page.paragraphs.single().startsWith("Public facts"))
        assertEquals("/mirror.jpg",page.pictures.first().encodedPath)
        assertEquals(2,page.pictures.size)
        assertEquals("/related",page.links.single().url.encodedPath)
    }

    private fun clip(host:String,image:String)=ResearchClip(ResearchPage(
        ResearchHit("https://$host/article".toHttpUrl(),"Untrusted <script> & 'quote'",""),
        listOf("Quote <iframe> in article"),emptyList()),ResearchImage("https://$host/photo".toHttpUrl(),image))
    private val data="""{"title":"图文笔记","intro":"主题说明","sections":[
        {"heading":"第一节","text":"整理内容","source":1,"paragraph":1},
        {"heading":"第二节","text":"其他内容","source":2,"paragraph":1}],"conclusion":"总结"}"""

    @Test fun verifyReferencesBeforeSaving() {
        val first=clip("news.example.org","AA==")
        val second=clip("example.net","BB==")
        fun parse(other:ResearchClip,json:String=data)=ResearchNote.parse(JSONObject(json),listOf(first,other),true)
        assertThrows(IllegalArgumentException::class.java){parse(clip("www.example.org","BB=="))}
        assertThrows(IllegalArgumentException::class.java){parse(clip("example.net","AA=="))}
        assertThrows(IllegalArgumentException::class.java){parse(second,data.replace("\"paragraph\":1","\"paragraph\":9"))}
        assertThrows(IllegalArgumentException::class.java){parse(second,data.replace("整理内容","<img>"))}
        val withIds=parse(second,data.replace("整理内容","整理内容 [[1,2],[2,7]]。"))
        assertEquals("整理内容。",withIds.sections.first().text)
        val doc=Jsoup.parse(parse(second).html())
        assertTrue(doc.select("script,iframe").isEmpty())
        assertEquals(2,doc.select("section > a").size)
        assertEquals(2,doc.select("img[src^=data:]").size)
    }

    @Test fun repeatedCitationRetainsEvidenceWithoutRepeatingImage() {
        val obj=JSONObject(data)
        val rows=obj.getJSONArray("sections")
        rows.put(rows.getJSONObject(0))
        val clips=listOf(clip("example.org","AA=="),clip("example.net","BB=="))
        val note=ResearchNote.parse(obj,clips,true)
        assertEquals(3,note.sections.size)
        assertEquals(2,note.images)
        assertNull(note.sections.last().clip.image)
        assertThrows(IllegalArgumentException::class.java){
            ResearchNote.parse(obj,listOf(clip("a.example.org","AA=="),clip("b.example.org","BB==")),true)
        }
    }

    @Test fun addOnlyMissingEvidenceWithoutRerunningTheSearch() = kotlinx.coroutines.runBlocking {
        val stages=mutableListOf<String>()
        var requests=0
        val engine=object:TurnEngine {
            override suspend fun next(history:org.json.JSONArray,allowed:Set<String>,onText:((String)->Unit)?):JSONObject {
                assertTrue(allowed.isEmpty())
                val user=JSONObject(history.getJSONObject(1).getString("content"))
                val sources=user.getJSONArray("sources")
                val raw=when(requests++){
                    0->{
                        assertEquals(2,sources.length())
                        data.replace("\"source\":2","\"source\":1")
                    }
                    1->{
                        assertEquals(1,sources.length())
                        assertEquals(2,sources.getJSONObject(0).getInt("id"))
                        assertEquals(2,user.getJSONArray("draft").length())
                        """{"heading":"额外证据","text":"补充论述","source":2,"paragraph":1}"""
                    }
                    else->error("unnecessary rewrite")
                }
                return msg("assistant",raw)
            }
        }
        val task=PhoneResearch({engine},{},{},{stages.add(it)})
        val note=task.write("整理图文笔记",listOf(clip("example.org","AA=="),clip("example.net","BB==")),true,"")
        assertEquals(2,requests)
        assertEquals(listOf("supplement"),stages)
        assertEquals(2,note.images)
        assertEquals(2,note.sites.size)
        assertEquals("补充论述",note.sections.last().text)
    }

    @Test fun invalidNoteIdsCannotBeOpened() {
        val answer="phone-use · 已完成\n\n[AIDE笔记 91234567-0000-4321-8444-123456789012]"
        assertEquals("助手 · $answer",ResearchFiles.handoff(answer.removePrefix("phone-use · ")))
        assertEquals("phone-use · 已完成",ResearchFiles.display(answer))
        assertNull(ResearchFiles.id(answer.replace("91234567","--------")))
        assertNull(ResearchFiles.id(answer.removePrefix("phone-use · ")))
    }
}
