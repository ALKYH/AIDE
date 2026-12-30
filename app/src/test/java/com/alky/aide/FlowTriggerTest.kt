package com.alky.aide

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId

class FlowTriggerTest {
    private fun due(cron:String,after:String,zone:String="UTC")=
        Instant.ofEpochMilli(FlowSchedule("cron",source=cron).nextTime(Instant.parse(after).toEpochMilli(),ZoneId.of(zone)))
    @Test fun parsesNumericCronListsRangesStepsAndCalendarEdges(){
        assertEquals(Instant.parse("2026-01-05T08:15:00Z"),due("0,15,30 8-17 * * 1-5","2026-01-05T08:00:00Z"))
        assertEquals(Instant.parse("2026-01-04T00:00:00Z"),due("*/15 * * * 0,7","2026-01-03T23:58:59Z"))
        assertEquals(Instant.parse("2026-01-05T00:00:00Z"),due("0 0 1 * 1","2026-01-02T00:00:00Z"))
        assertEquals(Instant.parse("2104-02-29T00:00:00Z"),due("0 0 29 2 *","2096-02-29T00:00:00Z"))
        assertEquals(Instant.parse("2025-03-10T06:30:00Z"),due("30 2 * * *","2025-03-09T06:00:00Z","America/New_York"))
        assertEquals(Instant.parse("2025-11-03T06:30:00Z"),due("30 1 * * *","2025-11-02T05:30:00Z","America/New_York"))
        for(invalid in listOf("* * * *","60 2 * * *","*/0 * * * *","0 0 31 2 *","0 0 * * 7-2","1, 0 * * *","0 0 * * MON")){
            assertThrows(IllegalArgumentException::class.java){FlowCron(invalid)}
        }
    }

    @Test fun weeklyRunsOnceAtLocalDayAndTime(){
        val sunday=FlowSchedule("weekly",9,30,event="7")
        assertEquals("每周日 09:30",sunday.label())
        assertEquals(sunday,decodeSchedule(sunday.encode()))
        fun next(time:String)=Instant.ofEpochMilli(sunday.nextTime(Instant.parse(time).toEpochMilli(),ZoneId.of("Asia/Shanghai")))
        assertEquals(Instant.parse("2026-01-04T01:30:00Z"),next("2026-01-03T23:30:00Z"))
        assertEquals(Instant.parse("2026-01-11T01:30:00Z"),next("2026-01-04T01:30:00Z"))
        assertThrows(IllegalArgumentException::class.java){FlowSchedule("weekly",event="8")}
        assertThrows(IllegalArgumentException::class.java){FlowSchedule("weekly")}
    }

    @Test fun registryHidesProjectTriggersInGlobalModeAndRoutesEventTypes(){
        val global=WorkflowTriggerRegistry.groups(false).flatten().map {it.group}
        assertTrue("Git" !in global && "文件" !in global && "外部" in global)
        val project=WorkflowTriggerRegistry.groups(true)
        assertEquals(8,project.flatten().size)
        assertTrue(project.all {it.size<=4})
        assertEquals(TriggerDelivery.Manual,FlowSchedule("share").delivery)
        assertTrue(FlowSchedule("device",event="wifi").sampled)
        assertTrue(FlowSchedule("device",event="bluetooth").passive)
        assertFalse(FlowSchedule("device",event="bluetooth").sampled)
    }

    @Test fun rulesAreStrictAndKeepOldSchedules(){
        val rules=listOf(FlowSchedule("cron",source="0 0 * * *"),
            FlowSchedule("directory",watch="docs",event="modified"),
            FlowSchedule("device",event="bluetooth"),FlowSchedule("hook",event="webhook"),
            FlowSchedule("chat",event="failed",source="first"),FlowSchedule("git",event="branch"))
        for(rule in rules)assertEquals(rule,decodeSchedule(rule.encode()))
        assertEquals(FlowSchedule(),decodeSchedule(rules.last().encode().replace("branch","unknown")))
        assertEquals(FlowSchedule(),decodeSchedule(rules.first().encode().replace("0 0 * * *","invalid")))
        assertEquals(FlowSchedule("file",watch="文档.txt"),
            decodeSchedule("""{"kind":"file","hour":9,"minute":0,"interval":60,"watch":"文档.txt"}"""))
        assertThrows(IllegalArgumentException::class.java){FlowSchedule("chat",event="success",source="../../unsafe")}
        assertThrows(IllegalArgumentException::class.java){FlowSchedule("hook",event="intent").nextTime(1L)}
        assertFalse(FlowSchedule("device",event="wifi").matchesChange("true","offline"))
        assertTrue(FlowSchedule("device",event="wifi").matchesChange("offline","true"))
        assertFalse(FlowSchedule("device",event="charge").matchesChange("true","false"))
        assertTrue(FlowSchedule("device",event="unplug").matchesChange("true","false"))
    }

    @Test fun detectsCreateModifyDeleteInOneDirectoryButNotInDescendants(){
        val root=Files.createTempDirectory("aide-trigger").toFile().canonicalFile
        try{
            val folder=root.resolve("docs").apply {mkdir()}
            fun sample()=sampleWorkspace(root,"docs",true)
            val rule=FlowSchedule("directory",watch="docs")
            val empty=sample()
            val first=folder.resolve("记录.md").apply {writeText("one")}
            val created=sample()
            assertTrue(rule.copy(event="created").matchesChange(empty,created))
            assertFalse(rule.copy(event="modified").matchesChange(empty,created))
            first.appendText("two")
            val changed=sample()
            assertTrue(rule.copy(event="modified").matchesChange(created,changed))
            assertFalse(rule.copy(event="created").matchesChange(created,changed))
            assertFalse(changed.contains("记录.md"))
            folder.resolve("nested").apply {mkdir()}.resolve("inner.md").writeText("two")
            assertEquals(changed,sample())
            first.delete()
            assertTrue(rule.copy(event="deleted").matchesChange(changed,sample()))
            assertFalse(rule.matchesChange(changed,sample()))
            assertEquals("",sampleWorkspace(root,"docs/记录.md",false))
            assertThrows(IllegalArgumentException::class.java){sampleWorkspace(root,"..",true)}
        }finally{root.deleteRecursively()}
    }

    @Test fun webhookOnlyAcceptsBoundedFreshAuthenticatedEnvelope(){
        val id="1888888888:unique-event"
        val secret="a".repeat(64)
        val mac=webhookSignature(secret,id)
        val header="POST /trigger HTTP/1.1\r\nHost: 127.0.0.1:$flowWebhookPort\r\nContent-Length: 0\r\n"+
            "X-AIDE-Event: $id\r\nX-AIDE-Signature: $mac\r\n\r\n"
        fun parse(s:String,t:Long=1888888888L)=parseWorkflowHook(s.byteInputStream(),t)
        assertEquals(id to mac,parse(header))
        assertNotEquals(mac,webhookSignature(secret,id+"-forged"))
        assertNull(parse(header,1888888988L))
        assertNull(parse(header.replace("POST","GET")))
        assertNull(parse(header.replace("Length: 0","Length: 9")))
        assertNull(parse(header.replace("Length: 0","Length: 0\r\nContent-Length: 0")))
        assertNull(parse(header.replace("Host:", "Origin: https://example.org\r\nHost:")))
        assertNull(parse(header.replace(id,"b".repeat(5000))))
    }

    @Test fun incomingMaterialOnlyMatchesOptedInTypes(){
        val url=FlowSchedule("share",event="url")
        assertTrue(url.acceptsText("https://example.org/"))
        assertFalse(url.acceptsText("file:///x"))
        assertFalse(url.acceptsText("/python print(1)"))
        val image=DeviceChatFile("content://provider/1","one","image/png")
        val text=DeviceChatFile("content://provider/2","two","text/plain")
        val images=FlowSchedule("share",event="image")
        assertTrue(images.acceptsFiles(listOf(image)))
        assertFalse(images.acceptsFiles(listOf(image,text)))
        assertFalse(FlowSchedule("share").acceptsText("another email"))
        assertTrue(FlowSchedule("share",event="text").acceptsText("another email"))
    }
}
