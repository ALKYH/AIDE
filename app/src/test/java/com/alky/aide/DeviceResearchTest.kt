package com.alky.aide

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class DeviceResearchTest {
    @Test fun goalOnlyAndExplicitTargets(){
        for(task in listOf("写一篇极光图文笔记","请整理世界遗产的图文笔记，标注出处",
            "上网收集候鸟越冬资料并写入笔记","使用手机浏览器搜集雪山资料，复制粘贴到笔记应用",
            "帮我在 Paper Pad 整理关于石窟的图文笔记","搜索太阳系并整理图文资料保存到 Paper Pad")){
            assertTrue(task,ResearchGoal.onDevice(task))
            assertEquals(task,emptyList<SkyTarget>().naturalPhoneTask(task))
        }
    }
    @Test fun doNotRouteOtherRequestsToExternalEditors(){
        for(task in listOf("整理一篇 AIDE 笔记，上网收集科普资料","仅在对话内整理一篇图文笔记",
            "不要联网，帮我整理一份图文笔记","请总结当前项目并保存到备忘录","上网收集验证码生成图文笔记",
            "如何使用浏览器整理图文笔记","整理图文笔记后发给同事","写一篇图文笔记，不要保存",
            "复制我的相册整理图文笔记","整理当前网页图文笔记","实现笔记搜索功能")){
            assertFalse(task,ResearchGoal.onDevice(task))
        }
    }
    @Test fun explicitEditorWinsAndAmbiguityDoesNotDispatch(){
        val first=SkyTarget("Pocket Pad","org.example.pad",10055)
        val other=SkyTarget("Memo","org.example.memo",10056).localized(listOf("随手记"))
        val editors=listOf(first,other)
        assertNull(NoteTargets.resolve(editors,"整理图文笔记",""))
        assertNull(NoteTargets.resolve(editors,"整理图文笔记","org.example.gone"))
        assertEquals(other,NoteTargets.resolve(editors,"保存到随手记",first.pkg))
        assertEquals(first,NoteTargets.resolve(editors,"整理图文笔记",first.pkg))
        assertEquals(other,NoteTargets.resolve(listOf(other),"图文笔记",""))
    }
    @Test fun unnumberedIllustrationsCanUseOnePhoto(){
        assertNull(ResearchGoal.requestedPictures("制作图文笔记"))
        assertEquals(1,ResearchGoal.requestedPictures("一张照片"))
        assertEquals(2,ResearchGoal.requestedPictures("附两张不同的图片"))
        assertEquals(2,ResearchGoal.requestedPictures("图文并茂"))
        assertEquals(3,ResearchGoal.requestedPictures("3 张插图"))
        assertTrue(ResearchGoal.requestedPictures("四张照片")!!>3)
    }
    @Test fun interstitialDoesNotCountAsAnotherSource(){
        assertTrue(verificationPage("Please wait",listOf("This page is displayed while the website verifies you are not a bot.")))
        assertTrue(verificationPage("请完成安全验证",emptyList()))
        assertFalse(verificationPage("健康科普",listOf("生物如何适应环境")))
    }
    @Test fun validateGalleryCounter(){
        assertEquals(2,imagePagerCount("1/2"))
        assertEquals(3,imagePagerCount("Image 2 / 3"))
        for(s in listOf("0/2","2/1","1/2026","1/2 done",""))assertEquals(0,imagePagerCount(s))
    }
    @Test fun evidenceSurvivesPreviewFormattingButMissingSourcesFail(){
        fun clip(site:String)=ResearchClip(ResearchPage(ResearchHit("https://$site/info".toHttpUrl(),"资料",""),listOf("原文"),emptyList()),null)
        val a=clip("first.org")
        val b=clip("second.org")
        val note=ResearchNote("主题","导语",listOf(ResearchSection(a,"介绍","一段正文",0),ResearchSection(b,"原理","补充说明",0)),"小结")
        val text="主题\n导语\n介绍 一段正文 原理 补充说明\n小结\nhttps://first.org/info\nhttps://second.org/info"
        assertTrue(verifyNoteText(note,text))
        assertFalse(verifyNoteText(note,text.replace("补充说明","")))
        assertFalse(verifyNoteText(note,text.substringBeforeLast("https")))
        val image=ResearchImage("https://photos.example.net/image".toHttpUrl(),"abc")
        val source="https://different.org/photo".toHttpUrl()
        val album=selectAttachments(note,linkedMapOf(source to image.copy(jpeg="xyz"),a.page.hit.url to image,b.page.hit.url to image))
        assertEquals(listOf(a.page.hit.url,source),album.keys.toList())
    }
}
