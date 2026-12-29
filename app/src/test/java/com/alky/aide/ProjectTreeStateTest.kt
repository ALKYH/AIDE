package com.alky.aide

import androidx.compose.runtime.saveable.SaverScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ProjectTreeStateTest {
    private fun dir(path:String)=ProjectEntry(path,true)
    private fun file(path:String)=ProjectEntry(path,false)

    @Test fun ordersEachLevelBeforeDescendingAndMarksConnectorEnds()=runBlocking {
        val levels=mapOf(
            "" to listOf(file("z.md"),dir("tools"),file("a.kt"),dir("Src"),file("A.kt")),
            "Src" to listOf(file("Src/main.kt"),dir("Src/test")),
            "Src/test" to listOf(file("Src/test/é.kt"),file("Src/test/Z.kt"))
        )
        val rows=readProjectRows(setOf("Src","Src/test")){levels.getValue(it)}
        val expected=listOf("Src","Src/test","Src/test/Z.kt","Src/test/é.kt","Src/main.kt",
            "tools","A.kt","a.kt","z.md")
        assertEquals(expected,rows.entries.map {it.path})
        assertEquals(setOf("Src","Src/test","tools"),rows.folders)
        assertEquals(setOf("Src/test/é.kt","Src/main.kt","z.md"),rows.last)
        expected.forEachIndexed {index,path->assertEquals(index,rows.indexOf(path))}
        assertEquals(-1,rows.indexOf("hidden"))
    }

    @Test fun foldingLargeBranchesKeepsNeighboursWithoutMeasuringOffscreenChildren()=runBlocking {
        val rows=readProjectRows(setOf("src","src/app","src2")){path->
            when(path){
                ""->listOf(dir("res"),dir("src"),dir("src2"),file("z.kt"))
                "src"->listOf(dir("src/app"),file("src/main.kt"))
                "src/app"->List(1200){file("src/app/$it.txt")}
                else->listOf(file("src2/keep.kt"))
            }
        }
        val window=FoldingEntries(rows,"src",12)
        assertEquals(2,window.first)
        assertEquals(12,window.count)
        assertEquals(rows.entries.take(14)+rows.entries.takeLast(3),window.toList())
        assertEquals(rows.entries,FoldingEntries(rows,"missing",12))
        assertEquals(rows.entries,FoldingEntries(rows,"src2",12))
        assertEquals(rows.entries,FoldingEntries(rows,"res",12))
    }

    @Test fun readsOnlyReachableBranchesAndReusesEvenEmptyLevels()=runBlocking {
        val reads=mutableListOf<String>()
        fun read(path:String):List<ProjectEntry>{
            reads+=path
            return when(path){
                ""->listOf(dir("assets"),dir("src"),dir("build"),file("README.md"))
                "assets"->emptyList()
                "src"->listOf(file("src/Main.kt"))
                else->error("Unexpected read of $path")
            }
        }
        val first=readProjectRows(setOf("assets","build/generated","README.md"),readLevel=::read)
        assertEquals(listOf("","assets"),reads)
        reads.clear()
        val second=readProjectRows(setOf("assets","src"),first,::read)
        assertEquals(listOf("src"),reads)
        assertSame(first.children["assets"],second.children["assets"])
        assertEquals(-1,first.indexOf("src/Main.kt"))
        assertTrue(second.indexOf("src/Main.kt")>0)
        assertTrue(second.errors.isEmpty())
    }

    @Test fun reopeningParentRestoresChildChoicesButCollapseAllClearsThem()=runBlocking {
        val tree=ProjectTreeState()
        val levels=mapOf(
            "" to listOf(dir("app")),
            "app" to listOf(dir("app/src"),dir("app/test")),
            "app/src" to listOf(file("app/src/Main.kt"))
        )
        tree.follow("app/src/Main.kt","")
        assertEquals("app/src/Main.kt",tree.focus)
        assertEquals(setOf("app","app/src"),tree.expanded)
        assertEquals("",tree.toggle("app"))
        tree.follow("app/src/Main.kt","app/src")
        assertNull(tree.focus)
        val folded=readProjectRows(tree.expanded){levels.getValue(it)}
        assertEquals(listOf(dir("app")),folded.entries)
        assertEquals("app",tree.toggle("app"))
        val reopened=readProjectRows(tree.expanded,folded){levels.getValue(it)}
        assertEquals(listOf("app","app/src","app/src/Main.kt","app/test"),reopened.entries.map {it.path})
        tree.collapse()
        assertTrue(tree.expanded.isEmpty())
        assertEquals("",tree.focus)
        tree.toggle("app")
        assertEquals(setOf("app"),tree.expanded)
    }

    @Test fun followsNewFileAndKeepsUnrelatedBranchesOpen(){
        val tree=ProjectTreeState()
        tree.follow("","docs/指南")
        assertEquals(setOf("docs","docs/指南"),tree.expanded)
        tree.anchor="docs"
        tree.follow("src/main/App.kt","docs")
        assertEquals(setOf("docs","docs/指南","src","src/main"),tree.expanded)
        assertEquals("src/main/App.kt",tree.focus)
        assertEquals("",tree.anchor)
        assertEquals("src",tree.toggle("src/main"))
        tree.reveal("src/test")
        assertEquals("src/test",tree.focus)
        assertFalse("src/main" in tree.expanded)
    }

    @Test fun failedFolderDoesNotHideSiblingsAndCanBeRetriedFromCache()=runBlocking {
        val expanded=setOf("docs","src")
        val partial=readProjectRows(expanded){path->
            when(path){
                ""->listOf(dir("docs"),dir("src"))
                "docs"->throw IOException("权限不足")
                else->listOf(file("src/Main.kt"))
            }
        }
        assertEquals(mapOf("docs" to "权限不足"),partial.errors)
        assertFalse(partial.children.containsKey("docs"))
        assertEquals(2,partial.indexOf("src/Main.kt"))
        val retry=readProjectRows(expanded,partial){path->
            assertEquals("docs",path)
            listOf(file("docs/README.md"))
        }
        assertTrue(retry.errors.isEmpty())
        assertEquals(1,retry.indexOf("docs/README.md"))
        assertEquals(3,retry.indexOf("src/Main.kt"))
    }

    @Test fun rootFailuresAndCancellationReachTheCaller(){
        val failure=assertThrows(IOException::class.java){
            runBlocking {readProjectRows(emptySet()){throw IOException("项目已移动")}}
        }
        assertEquals("项目已移动",failure.message)
        assertThrows(CancellationException::class.java){
            runBlocking {
                readProjectRows(setOf("src")){path->
                    if(path.isEmpty())listOf(dir("src")) else throw CancellationException("newer request")
                }
            }
        }
    }

    @Test fun movingAndDeletingBranchesRespectsPathComponentBoundaries(){
        val tree=ProjectTreeState()
        tree.reveal("src/main/kotlin")
        tree.reveal("src2/main")
        tree.reveal("lib")
        tree.changed("src","lib/core")
        assertEquals(setOf("lib","lib/core","lib/core/main","lib/core/main/kotlin","src2","src2/main"),tree.expanded)
        tree.changed("lib/core",null)
        assertEquals(setOf("lib","src2","src2/main"),tree.expanded)
        tree.changed(null,"lib/new.kt")
        assertEquals(3,tree.refresh)
        assertEquals(setOf("lib","src2","src2/main"),tree.expanded)
    }

    @Test fun savedStateBoundsBranchCountAndPreservesManualCollapse(){
        val tree=ProjectTreeState()
        tree.follow("app/Main.kt","")
        tree.toggle("app")
        repeat(120){tree.toggle("folder$it")}
        tree.anchor="folder100"
        val scope=object:SaverScope {override fun canBeSaved(value:Any)=value is String}
        val saved=with(ProjectTreeState.Saver){requireNotNull(scope.save(tree))}
        val restored=requireNotNull(ProjectTreeState.Saver.restore(saved))
        restored.follow("app/Main.kt","")
        assertEquals((24..119).map {"folder$it"}.toSet(),restored.expanded)
        assertEquals("folder100",restored.anchor)
        assertNull(restored.rows)
        assertNull(restored.focus)
    }
}
