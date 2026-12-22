package com.alky.aide

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class ChatCompletionTest {
    private val session=CompletionSession{error("No transport during input validation")}
    private fun query(text:String)=session.query(TextFieldValue(text,TextRange(text.length)),true)

    @Test fun ignoresPrivateTextCommandsSelectionAndComposition(){
        for(text in listOf("","/te","/device open","git\n","token=abc","sk-123456789","x".repeat(385)))assertNull(query(text))
        for(value in listOf(TextFieldValue("git",TextRange(2)),TextFieldValue("git",TextRange(0,3)),
            TextFieldValue("git",TextRange(3),TextRange(0,3))))assertNull(session.query(value,true))
        assertEquals("检查",query("检查")?.prefix)
    }

    @Test fun followUpUsesOnlyLastTurnAndDisappearsAfterEdit(){
        session.completed("查看项目","有两处待修复")
        assertEquals("有两处待修复",session.query(TextFieldValue(),false)?.turn?.reply)
        session.edited()
        assertNull(query(""))
        session.reset()
        assertNull(query("测试")?.turn)
        session.completed("密码=abc","内容")
        assertNull(query(""))
    }

    @Test fun handlesBothServicesAndRejectsMultilineResponses(){
        assertEquals(" status",completionText("git","git status"))
        assertEquals("日志",completionText("检查","“检查日志”"))
        assertEquals("",completionText("","/test"))
        assertEquals("",completionText("检查","正在回答你的问题"))
        assertEquals("status",completionText("git ","git status"))
        assertEquals("",completionText("","第一条\n第二条"))
        assertEquals("检查结果",readCompletion("""{"output":[{"type":"message","content":[{"type":"output_text","text":"检查结果"}]}]}""",true,false))
        assertEquals("继续",readCompletion("data: {\"type\":\"response.output_text.delta\",\"delta\":\"继续\"}\n\ndata: [DONE]\n",true,true))
        assertEquals("检查结果",readCompletion("""{"choices":[{"message":{"content":"检查结果"}}]}""",false,false))
    }

    @Test fun ghostIsOutsideEditableRange(){
        val result=CompletionPreview(" status",Color.Gray).filter(AnnotatedString("git"))
        assertEquals("git status",result.text.text)
        assertEquals(3,result.text.spanStyles.single().start)
        for(i in 0..3)assertEquals(i,result.offsetMapping.originalToTransformed(i))
        for(i in 0..10)assertEquals(minOf(i,3),result.offsetMapping.transformedToOriginal(i))
    }
}
