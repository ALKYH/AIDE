package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class PromptQueueTest {
    private val target=PromptTarget("","offline",ModelEngine.Native,AgentMode.EXECUTE)
    private fun item(text:String)=PendingPrompt(text,target)

    @Test fun failedOrCancelledInsertDoesNotChangeOrder(){
        val queue=PromptQueue()
        assertFalse(queue.insert(-1,item("取消")))
        assertFalse(queue.insert(0,item("  ")))
        val first=item("检查")
        val last=item("安装")
        queue.insert(0,first)
        queue.insert(1,last)
        assertFalse(queue.insert(3,item("无效")))
        queue.insert(1,item("构建"))
        assertEquals(listOf("检查","构建","安装"),queue.waiting.map {it.text})
        queue.choosing=true
        assertNull(queue.next)
        queue.choosing=false
        queue.pause()
        assertNull(queue.next)
        queue.accepted(first)
        assertEquals("构建",queue.next?.text)
        queue.remove(0)
        assertSame(last,queue.next)
        queue.accepted(last)
        assertNull(queue.next)
    }

    @Test fun waitingTurnsBelongToOneConversation(){
        val all=PromptQueues()
        val queue=all.get("A","one")
        queue.insert(0,item("test"))
        assertNull(all.get("B","one").next)
        assertNull(all.get("A","two").next)
        assertEquals("test",all.get("A","one").next?.text)
    }
}
