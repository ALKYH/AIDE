package com.alky.aide

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

class CPythonTest {
    @Test fun wheels() = runBlocking<Unit> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(CPython.installed(ctx))
        val source = InstrumentationRegistry.getArguments().getString("wheelTest")
        assumeTrue(source == "online" || source == "offline")
        val engine = AgentPython(ctx, java.util.UUID.randomUUID().toString())
        val ext = PythonExtensions(ctx)
        try {
            for (bundle in ext.catalog) {
                if (source == "online") ext.install(bundle)
                else ext.install(bundle) { w -> java.io.File(ctx.cacheDir, w.url.substringAfterLast('/')).readBytes() }
                assertTrue(ext.installed(bundle))
            }
            val output = engine.run("""
                import openpyxl, pypdf, bs4
                from io import BytesIO
                book = openpyxl.Workbook()
                book.active['A1'] = '中文'
                book.save('1.xlsx')
                print(openpyxl.load_workbook('1.xlsx').active['A1'].value)
                out = pypdf.PdfWriter()
                out.add_blank_page(100, 200)
                data = BytesIO()
                out.write(data)
                print(len(pypdf.PdfReader(data).pages))
                print(bs4.BeautifulSoup('<p>AIDE</p>', 'html.parser').p.text)
            """.trimIndent())
            assertEquals("中文\n1\nAIDE", output)
            ext.toggle(ext.catalog.first(), false)
            assertTrue(runCatching { engine.run("import openpyxl") }.isFailure)
            ext.toggle(ext.catalog.first(), true)
        } finally {
            ext.catalog.forEach { ext.remove(it) }
            engine.storage { it.clear(false) }
        }
    }

    @Test fun register() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = AgentPython(ctx, java.util.UUID.randomUUID().toString())
        try {
            val definition = PythonAction("double_value", "Double n",
                "def run(args):\n    return args['n'] * 2", """{"n":2}""")
            val args = definition.json().put("action", "create")
            assertTrue(engine.dispatch(registerPythonTool, args) { it.has("code") }.contains("4"))
            assertTrue(engine.dispatch(listPythonTools, org.json.JSONObject()) { true }.contains(definition.name))
            val input = org.json.JSONObject().put("name", definition.name).put("input", """{"n":21}""")
            assertEquals("42", engine.dispatch(callPythonTool, input) { true })
            val update = args.put("action","update").put("source","raise ValueError('bad')")
            assertTrue(runCatching { engine.dispatch(registerPythonTool, update) { true } }.isFailure)
            assertEquals(listOf(definition), engine.storage { it.tools() })
            assertTrue(runCatching { engine.dispatch(callPythonTool, input) {
                engine.storage { it.replace(definition,definition.copy(enabled=false)) }
                true
            } }.isFailure)
        } finally { engine.storage { it.clear(false) } }
    }

    @Test fun verifyInstaller() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(CPython.installed(ctx))
        val apk = ctx.packageManager.getApplicationInfo(CPython.pkg,0).sourceDir
        try {
            val uri = PythonInstaller.prepare(ctx,android.net.Uri.fromFile(java.io.File(apk)))
            assertEquals("content",uri.scheme)
            assertTrue(runCatching {
                PythonInstaller.prepare(ctx,android.net.Uri.fromFile(java.io.File(ctx.applicationInfo.sourceDir)))
            }.isFailure)
        } finally { PythonInstaller.clear(ctx) }
    }

    @Test fun deadlineAndRecovery() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(CPython.installed(ctx))
        val prefs = ctx.getSharedPreferences("studio", 0)
        val before = prefs.getString("pythonTimeout", null)
        val engine = AgentPython(ctx, java.util.UUID.randomUUID().toString())
        try {
            prefs.edit().putString("pythonTimeout", "3").commit()
            val failure = runCatching { engine.run("while True: pass") }.exceptionOrNull()
            assertTrue(failure.toString(), failure?.message.orEmpty().contains("超时"))
            assertEquals("42", engine.run("print(42)"))
        } finally {
            prefs.edit().putString("pythonTimeout", before).commit()
            engine.storage { it.clear(false) }
        }
    }

    @Test fun roundTrip() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(CPython.installed(ctx))
        val engine = AgentPython(ctx, java.util.UUID.randomUUID().toString())
        try {
            val result = engine.run(pythonCheck, true)
            assertTrue(result, result.contains("3.13.16 /work"))
            engine.storage { it.install(mapOf("demo.py" to "x = 42")); it.setEnvironment("EXAMPLE=中文") }
            assertEquals("42 中文", engine.run("""
                import os, demo, socket
                print(demo.x, os.getenv('EXAMPLE'))
                with open('text', 'w') as f: f.write('abc')
                try: socket.socket()
                except PermissionError: pass
                else: raise AssertionError('network')
            """.trimIndent()))
            assertTrue(runCatching { engine.run("open('text','w').write('fail'); raise ValueError()") }.isFailure)
            assertEquals("abc", engine.run("print(open('text').read())"))
        } finally { engine.storage { it.clear(false) } }
    }
}
