package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class PhoneIntentTest {
    private val schedule=SkyTarget("Schedule","org.demo.schedule",10001).localized(listOf("日程"))
    private val clock=SkyTarget("Desk Clock","org.demo.clock",10002).localized(listOf("时钟"))
    private val pad=SkyTarget("Paper Pad","org.demo.pad",10003)
    private val apps=listOf(schedule,clock,pad)

    @Test fun onlySelfContainedActionsSkipTheParentModel(){
        assertTrue(apps.localPhoneShortcut("打开时钟"))
        assertTrue(apps.localPhoneShortcut("打开时钟，点击闹钟"))
        assertFalse(apps.localPhoneShortcut("打开时钟，查看闹钟并按照之前的要求写到项目中"))
        assertFalse(apps.localPhoneShortcut("打开时钟，查看刚才提到的时间"))
    }

    @Test fun localizedLookupsAndComparisonsKeepOrder(){
        for(task in listOf(
            "帮我从日程查一下下一项安排，然后到时钟查看闹钟",
            "请对比「日程」和“时钟”里的时间",
            "在日程中搜索会议，再到时钟查看下一条闹钟并对比",
            "从日程到时钟，分别浏览明天的提醒",
            "Compare Schedule and Desk Clock for upcoming events",
            "Please check Schedule then switch to Desk Clock",
            "Search for lunch in Schedule, then check Desk Clock"
        )){
            assertEquals(task,task,apps.naturalPhoneTask(task))
            assertEquals(task,listOf(schedule,clock),apps.requestedApps(task))
            assertFalse(task,apps.internalResearchTask(task))
            assertFalse(task,apps.externalNoteTask(task))
        }
    }

    @Test fun joinedSourcesInAggregationPreserveOrderAndIgnoreQuotedData(){
        for(task in listOf(
            "在日程中找出「会议与 Paper Pad」，结合时钟的闹钟与 Paper Pad 中的记录，汇总时长",
            "Read Schedule and Desk Clock and Paper Pad to calculate the total"
        )){
            assertEquals(task,apps,apps.requestedApps(task))
            assertEquals(task,task,apps.naturalPhoneTask(task))
        }
        assertEquals(listOf(schedule),apps.requestedApps("在日程查找「会议与时钟」，汇总时间"))
    }

    @Test fun quotedSearchIsDataNotALaunchInstruction(){
        for(task in listOf(
            "请在日程里搜索「如何打开时钟？」",
            "请在日程里搜索『如何打开时钟？』",
            "打开“日程”搜索“何时去 Paper Pad？”",
            "Search Schedule for “when to open Desk Clock?”",
            "Find \"how to open Desk Clock?\" in Schedule"
        )){
            assertEquals(task,task,apps.naturalPhoneTask(task))
            assertEquals(listOf(schedule),apps.requestedApps(task))
        }
    }

    @Test fun existingItemsDoNotLaunchWebResearch(){
        val local="在 Paper Pad 搜索笔记并总结"
        assertEquals(local,apps.naturalPhoneTask(local))
        assertFalse(apps.internalResearchTask(local))
        assertFalse(apps.externalNoteTask(local))
        assertFalse(apps.externalNoteTask("在 Paper Pad 搜索图文笔记并总结"))
        assertTrue(apps.externalNoteTask("帮我在 Paper Pad 整理一篇关于候鸟迁徙的图文笔记"))
        assertTrue(apps.internalResearchTask("上网对比两种桥梁的结构"))
    }

    @Test fun advisoryDangerousAndAmbiguousRequestsStayInChat(){
        for(task in listOf(
            "打开时钟助手","Open Scheduler","Open org.demo.clock.extra","查看日程项目的代码","在日程里搜索后闪退",
            "我想知道怎么打开时钟","对比时钟和日程的优缺点","查看日程可以吗？",
            "在日程中搜索并删除会议","在日程里输入验证码","打开时钟，授权访问日历",
            "How to open Schedule?","Open Schedule and delete the first item",
            "Check Schedule project code","Search for meetings in Schedule and send to friends"
        ))assertNull(task,apps.naturalPhoneTask(task))
        val ambiguous=apps+SkyTarget("Other","org.demo.other",10004).localized(listOf("日程"))
        assertNull(ambiguous.naturalPhoneTask("打开日程，然后到时钟浏览"))
        assertFalse(ambiguous.internalResearchTask("在日程搜索会议并总结"))
        assertNull(ambiguous.naturalPhoneTask("在日程搜索会议并总结"))
        assertEquals(schedule,ambiguous.firstRequestedApp("打开 org.demo.schedule"))
        assertNull((apps+SkyTarget("日程","other.schedule",10005)).resolveApp("日程"))
    }
}
