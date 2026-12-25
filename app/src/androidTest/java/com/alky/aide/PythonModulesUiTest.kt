package com.alky.aide

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PythonModulesUiTest {
    @Test fun realIsolateRunsExtensionsAndRestoresFreshModules(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val engine=AgentPython(context,UUID.randomUUID().toString())
        val prefs=context.getSharedPreferences("studio",0)
        val previous=prefs.getString("pythonEngine",null)
        prefs.edit().putString("pythonEngine","MicroPython").commit()
        runBlocking {
            try{
                engine.installDataTools()
                engine.storage {it.install(mapOf("pack/__init__.py" to "message='成功'"))}
                val result=engine.run("""
                    import csv, statistics, pack, os
                    data = list(csv.DictReader(['name,n','"a,b",2','z,6']))
                    print(pack.message, data[0]['name'], int(statistics.mean([int(x['n']) for x in data])))
                    print(int(statistics.median([7,3,5])))
                    with open('/work/sample.csv','w') as out:
                        csv.writer(out).writerow(['a,b',5])
                    os.remove('/packages/statistics.py')
                """.trimIndent())
                assertTrue(result,result.contains("成功 a,b 4") && result.contains("5"))
                val again=engine.run("import statistics\nprint(int(statistics.variance([2,4])))\nprint(open('sample.csv').read())")
                assertTrue(again,again.contains("2") && again.contains("\"a,b\",5"))
                engine.storage {it.remove("statistics")}
                assertTrue(runCatching {engine.run("import statistics")}.isFailure)
                engine.installDataTools()
                assertEquals("7",engine.run("import statistics\nprint(statistics.median([7]))"))
                assertTrue(engine.run(pythonCheck,true).contains("/work 6"))
            }finally{
                prefs.edit().putString("pythonEngine",previous).commit()
                engine.storage {it.clear(false)}
            }
        }
    }
}
