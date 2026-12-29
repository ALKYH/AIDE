package com.alky.aide

import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class InlineCodeTest {
    private fun field(text:String)=TextFieldValue(text,TextRange(text.length))

    @Test fun ghostPreservesCursorAndMapsSuffixAcrossLines(){
        val text="val x = fun()\n下一行"
        val at=text.indexOf(')')
        val insert="first,\n    second"
        val shown=EditorSyntax(false).render(AnnotatedString(text),at,insert)
        assertEquals("val x = fun(first,\n    second)\n下一行",shown.text.text)
        val offsets=shown.offsetMapping
        for(i in 0..text.length){
            val pos=offsets.originalToTransformed(i)
            assertEquals(if(i<=at)i else i+insert.length,pos)
            assertEquals(i,offsets.transformedToOriginal(pos))
        }
        for(i in at..at+insert.length)assertEquals(at,offsets.transformedToOriginal(i))
        assertTrue(shown.text.spanStyles.any {it.start==at && it.end==at+insert.length})
    }

    @Test fun markdownPreservesOffsetsAndOnlyStylesRealHeadings(){
        val source=AnnotatedString("# 文件\n- [x] 读取 `tasks.md`\n~~~sh\n# comment\n~~~\n## 下一步")
        val cursor=source.text.indexOf("读取")
        val accent=androidx.compose.ui.graphics.Color.Green
        val syntax=EditorSyntax(true,accent)
        val rendered=syntax.render(source,cursor,"")
        assertEquals(source.text,rendered.text.text)
        val markers=rendered.text.spanStyles.filter {it.item.color==accent}.map {source.text.substring(it.start,it.end)}
        assertEquals(listOf("# 文件","- [x]","~~~","~~~","## 下一步"),markers)
        assertSame(rendered,syntax.render(source,0,""))
        val shown=syntax.render(source,cursor,"测试\n")
        for(i in 0..source.length){
            assertEquals(i,rendered.offsetMapping.originalToTransformed(i))
            assertEquals(i,shown.offsetMapping.transformedToOriginal(shown.offsetMapping.originalToTransformed(i)))
        }
    }

    @Test fun previewAndDismissReuseOnlyUnchangedSource(){
        val syntax=EditorSyntax(true)
        val source=AnnotatedString("val x = 10")
        val plain=syntax.render(source,0,"")
        assertEquals("val x = 100",syntax.render(source,9,"0").text.text)
        assertEquals("val x = 120",syntax.render(source,9,"2").text.text)
        assertSame(plain,syntax.render(AnnotatedString(source.text),0,""))
        assertEquals("val x = 90",syntax.render(AnnotatedString("val x = 90"),0,"").text.text)
    }

    @Test fun contextIsBoundedAndProtectsSensitiveFiles(){
        val source="a".repeat(3200)+"光标"+"z".repeat(1100)
        val ctx=codeContext("src/Math.kt",source,3202,true)!!
        assertEquals("Math.kt",ctx.file)
        assertEquals(2304,ctx.prefix.length)
        assertEquals(768,ctx.suffix.length)
        assertTrue(ctx.prefix.endsWith("光标"))
        for(path in listOf(".env","private/.env.dev","config/secrets.properties","keys/signing.jks","private/.ssh/config"))
            assertNull(codeContext(path,"secret text",8,false))
        for(s in listOf("val token = \"private\"","{\"api_key\":\"abcdef\"}","// Bearer 123456789","// sk-123456789"))
            assertNull(codeContext("test.kt",s,s.length,false))
        assertNull(codeContext("test.kt","abc😺def",4,false))
    }

    @Test fun normalizesEchoClosersAndLineEndings(){
        val ctx=CodeContext("a.kt","return max(a, ",")\n",true,false)
        assertEquals("b",cleanInsertion(ctx,"return max(a, b)"))
        assertEquals("",cleanInsertion(ctx,")"))
        assertEquals("b",cleanInsertion(ctx,"b)\n"))
        assertEquals("",cleanInsertion(ctx,"<EMPTY>"))
        assertEquals("value()",cleanInsertion(ctx,"value()"))
        assertEquals("value()",cleanInsertion(ctx,"value())"))
        assertEquals("a()\n    b()",cleanInsertion(ctx,"a()\\n    b()"))
        assertEquals("println(\"a\\n b\")",cleanInsertion(ctx,"println(\"a\\n b\")"))
        assertEquals("",cleanInsertion(ctx,"<CURSOR>"))
        assertEquals("",cleanInsertion(ctx,"Here is the code:"))
        assertEquals("b",cleanInsertion(ctx.copy(multiline=false),"b\nmore()"))
        val body=ctx.copy(prefix="fun go() {\n    ",suffix="\n}",crlf=true)
        assertEquals("a()\r\n    b()",cleanInsertion(body,"    a()\n    b()\n}"))
        assertEquals("ntln()",cleanInsertion(ctx.copy(prefix="pri",suffix=""),"println()"))
    }

    @Test fun commitsCompositionOnlyOnceAndKeepsRemainingLinesLocally()=runBlocking {
        var calls=0
        val state=InlineCodeSession(this,InlineCodeSource {_,_,_->calls++;"first\r\n    second"})
        val original=field("val 名")
        val composing=original.copy(composition=TextRange(4,5))
        state.edit(field("val "),composing)
        delay(250)
        assertEquals(0,calls)
        state.edit(composing,original)
        delay(260)
        assertEquals(1,calls)
        val first=state.accept(original,true)!!
        assertEquals("val 名first\r\n",first.text)
        assertEquals("    second",state.visible(first))
        val last=state.accept(first,false)!!
        assertEquals("val 名first\r\n    second",last.text)
        assertEquals(last.text.length,last.selection.end)
        assertEquals(1,calls)
        assertNull(state.accept(last,false))
    }

    @Test fun fastTypingCancelsPreviousAndCannotResurrectGhost()=runBlocking {
        var count=0
        var cancelled=false
        var stale:(String)->Unit={}
        val session=InlineCodeSession(this,InlineCodeSource {_,_,partial->
            if(++count==1){
                stale=partial
                try{awaitCancellation()}finally{cancelled=true}
            }
            "ntln(value)"
        })
        session.edit(field("pr"),field("pri"))
        delay(260)
        session.edit(field("pri"),field("prin"))
        session.edit(field("prin"),field("print"))
        delay(260)
        assertTrue(cancelled)
        assertEquals(2,count)
        stale("wrong")
        yield()
        assertEquals("ntln(value)",session.visible(field("print")))
        session.edit(field("print"),field("printn"))
        assertEquals("tln(value)",session.visible(field("printn")))
        assertNull(session.accept(field("old"),false))
        session.edit(field("printn"),TextFieldValue("printn",TextRange(3)))
        delay(260)
        assertEquals(2,count)
        assertEquals("",session.visible(field("printn")))
        session.clear()
    }
}
