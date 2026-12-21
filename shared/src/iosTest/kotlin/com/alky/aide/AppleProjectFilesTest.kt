package com.alky.aide

import kotlin.random.Random
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okio.FileSystem

class AppleProjectFilesTest {
    @Test fun saveReopenAndRejectStaleEdits() = runBlocking {
        val fs = FileSystem.SYSTEM
        val root = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "aide-test-${Random.nextLong()}"
        fs.createDirectory(root, mustCreate = true)
        try {
            val files = AppleProjectFiles(root)
            val name = "入口.kt"
            files.save(name, "val n = 1", null)
            val doc = Document(name, files.read(name))
            doc.edit("val n = 2")
            assertTrue(doc.dirty)
            doc.save(files)
            assertFalse(doc.dirty)
            assertEquals(doc.text, AppleProjectFiles(root).read(name))
            assertFails { files.save(name, "", null) }
            files.save(name, "val n = 3", doc.text)
            doc.edit("val n = 4")
            assertFailsWith<IllegalStateException> { doc.save(files) }
            assertTrue(doc.dirty)
            assertEquals("val n = 3", files.read(name))
            assertEquals(listOf(name), files.list())
            assertEquals(1, fs.list(root).size)
        } finally {
            fs.deleteRecursively(root)
        }
    }
}
