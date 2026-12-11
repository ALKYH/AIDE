package com.alky.aide

import org.eclipse.jgit.api.Git
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class TurnSnapshotsTest {
    @get:Rule val temp=TemporaryFolder()
    @Test fun restoresOnlyTurnWritesAndPreservesRepoIndexAndUntrackedFiles(){
        val root=temp.newFolder("project")
        val source=File(root,"Main.kt").apply{writeText("committed")}
        Git.init().setDirectory(root).call().use {git->
            git.add().addFilepattern(".").call()
            val head=git.commit().setAuthor("Tester","tester@local").setMessage("initial").call().id
            source.writeText("staged");git.add().addFilepattern(".").call()
            val index=File(root,".git/index").readBytes()
            source.writeText("unsaved on branch")
            val extra=File(root,"new.txt");val user=File(root,"personal.txt").apply {writeText("mine")}
            val storage=temp.newFolder("chat.git")
            fun store()=TurnSnapshots(storage){File(root,it)}
            val id=UUID.randomUUID().toString()
            store().begin("first",id)
            store().write("first",id,"Main.kt","unsaved on branch","one"){source.writeText("one")}
            store().write("first",id,"Main.kt","one","two"){source.writeText("two")}
            store().write("first",id,"new.txt",null,"new"){extra.writeText("new")}
            assertEquals(listOf("Main.kt","new.txt"),store().changes("first",id))
            val patch=store().diff("first",id,"Main.kt")
            assertTrue(patch.contains("-unsaved on branch"));assertTrue(patch.contains("+two"))
            extra.writeText("manual")
            assertFalse(store().diff("first",id,"new.txt").contains("manual"))
            assertThrows(IllegalStateException::class.java){store().undo("first",id)}
            assertEquals("two",source.readText())
            extra.writeText("new")
            assertEquals(2,store().undo("first",id))
            assertEquals(0,store().undo("first",id))
            assertEquals("unsaved on branch",source.readText());assertFalse(extra.exists())
            assertEquals("mine",user.readText());assertEquals(head,git.repository.resolve("HEAD"))
            assertArrayEquals(index,File(root,".git/index").readBytes())
        }
    }
}
