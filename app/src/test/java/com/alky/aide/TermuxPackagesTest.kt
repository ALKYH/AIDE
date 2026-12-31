package com.alky.aide

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TermuxPackagesTest {
    private fun args(names:Any,op:String="check")=JSONObject().put("operation",op).put("packages",names)
    private fun request(names:String,op:String="check")=TermuxPackages.parse(args(names,op))

    @Test fun onlyCatalogNamesAndExactOperationsCanReachTheShell(){
        val list=request("python, ffmpeg unzip,openjdk-21 python")
        assertEquals(listOf("python","ffmpeg","unzip","openjdk-21"),list.packages)
        assertFalse(list.install)
        assertFalse("apt-get" in list.script)
        assertTrue("bin/python\" -I -S --version" in list.script)
        assertTrue("lib/jvm/java-21-openjdk/bin/javac" in list.script)
        for(bad in listOf("",",python","python,","python,,git","foo","../../git","git && echo","python;id",
            "python|cat","python\nffmpeg","python --allow-unauthenticated","python=1","python:*","-q","*.deb",
            "python$(id)","pip install url","https://example.org/a.deb",
            "python git jq ffmpeg tar nodejs cmake ninja zip"))
            assertTrue(bad,runCatching {request(bad,"install")}.isFailure)
        for(bad in listOf(args("git","remove"),args("python").put("command","rm"),args(123),JSONObject()))
            assertTrue(runCatching {TermuxPackages.parse(bad)}.isFailure)
    }

    @Test fun installIsLimitedToMissingPackagesAndIncludesARealProbe(){
        val req=request("python ffmpeg","install")
        assertTrue(req.install)
        assertTrue("python、ffmpeg" in req.summary)
        assertTrue("set -- python ffmpeg" in req.script)
        assertTrue("apt-get install -y --no-remove" in req.script)
        assertTrue("AllowUnauthenticated=false" in req.script)
        assertTrue("if ! installed" in req.script)
        assertTrue("dpkg-query" in req.script)
        assertTrue("bin/ffmpeg\" -version" in req.script)
        assertFalse("apt-get upgrade" in req.script)
        assertFalse("http" in req.script)
    }

    @Test fun partialStaleOrUnverifiedReceiptsCannotConfirmAnInstall(){
        val ready="AIDE_PACKAGE python ready 3.13.1"
        val missing="AIDE_PACKAGE ffmpeg missing -"
        val both=ready+"\nAIDE_PACKAGE ffmpeg ready 2:7.1.1-1\n"
        val install=request("python ffmpeg","install")
        val check=request("python ffmpeg")
        val known=TermuxPackages.report(check,0,"ignored terminal output\n$ready\n$missing")
        assertFalse("ignored" in known.text)
        assertTrue("python 3.13.1" in known.text && "未安装" in known.text)
        assertTrue(known.ok)
        for(output in listOf(ready,"$ready\n$missing",both+ready,both+"AIDE_PACKAGE git ready 2",
            both.replace("ffmpeg ready","ffmpeg broken"),both.replace("3.13.1","-")))
            assertTrue(TermuxPackages.report(install,0,output).status==ToolStatus.Failed)
        assertTrue(TermuxPackages.report(install,12,both).status==ToolStatus.Failed)
        assertTrue(TermuxPackages.report(install,0,both,true).status==ToolStatus.Failed)
        assertFalse(TermuxPackages.report(install,0,both).status==ToolStatus.Failed)
    }

    @Test fun callbackIsRegisteredBeforeDispatchAndCannotConsumeAnotherCommand()=runBlocking {
        val req=request("unzip")
        var first=""
        val result=TermuxPackages.await(req){id->
            first=id
            assertFalse(TermuxPackages.finish("other",null))
            assertTrue(TermuxPackages.finish(id,null))
        }
        assertTrue(result.status==ToolStatus.Failed)
        assertFalse(TermuxPackages.finish(first,null))
        var second=""
        val pending=async(start=CoroutineStart.UNDISPATCHED){TermuxPackages.await(req){second=it}}
        assertTrue(second.isNotBlank() && second!=first)
        pending.cancelAndJoin()
        assertFalse(TermuxPackages.finish(second,null))
    }
}
