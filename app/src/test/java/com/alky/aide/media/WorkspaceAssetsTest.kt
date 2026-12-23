package com.alky.aide

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceAssetsTest {
    @get:Rule val temp=TemporaryFolder()

    @Test fun documentEscapesUserTextAndReadsParagraphs(){
        val file=temp.newFile("note.docx")
        val body="# 今日记录\r\n东站 & 西站 <12> 🙂\r\n保留文字"
        assertEquals("DOCX · 3 段",OfficeAssets.create(file,"docx",WorkspaceAssets.documentText(body)))
        assertEquals("今日记录\n东站 & 西站 <12> 🙂\n保留文字",OfficeAssets.inspect(file,"docx"))
        ZipFile(file).use {archive->
            assertNotNull(archive.getEntry("[Content_Types].xml"))
            assertNotNull(archive.getEntry("_rels/.rels"))
            val xml=archive.getInputStream(archive.getEntry("word/document.xml")).bufferedReader().use {it.readText()}
            assertTrue("&lt;12&gt;" in xml)
        }
    }

    @Test fun headingMarkersAreRemovedOnlyForMarkdownHeadings(){
        val file=temp.newFile("headings.docx")
        OfficeAssets.create(file,"docx","## 分区\n###### 说明\n#标签\n####### 纯文本")
        assertEquals("分区\n说明\n#标签\n####### 纯文本",OfficeAssets.inspect(file,"docx"))
    }

    @Test fun worksheetHandlesLeadingZerosUnicodeAndFormulasAsText(){
        val file=temp.newFile("ledger.xlsx")
        val content="名称\t编号\t金额\t备注\n甲 & 乙\t007\t-5.5\t=SUM(A1:A3)"
        assertEquals("XLSX · 2 行",OfficeAssets.create(file,"xlsx",content))
        assertEquals("工作表 1\n"+content,OfficeAssets.inspect(file,"xlsx"))
        ZipFile(file).use {archive->
            val xml=archive.getInputStream(archive.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().use {it.readText()}
            assertTrue("""<c r="C2"><v>-5.5</v>""" in xml)
            assertTrue("""<c r="B2" t="inlineStr">""" in xml)
            assertFalse("<f>" in xml)
        }
    }

    private fun packed(vararg entries:Pair<String,String>):File {
        val file=temp.newFile()
        ZipOutputStream(file.outputStream()).use {zip->
            for((name,text) in entries){
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }
    @Test fun readsSharedStringsAndSparseWorksheetsWithoutEvaluatingCode(){
        val file=packed(
            "xl/sharedStrings.xml" to "<sst><si><r><t>A</t></r><r><t>B</t></r></si></sst>",
            "xl/worksheets/sheet2.xml" to """<worksheet><row><c r="A1" t="s"><v>0</v></c><c r="C1"><f>3+4</f><v>7</v></c></row></worksheet>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><row><c t="inlineStr"><is><t>首页</t></is></c></row></worksheet>"""
        )
        assertEquals("工作表 1\n首页\n工作表 2\nAB\t\t7",OfficeAssets.inspect(file,"xlsx"))
    }

    @Test fun rejectsDtdAndOversizedPartsBeforeXmlParsing(){
        for(payload in listOf("""<!DOCTYPE a [<!ENTITY b SYSTEM "file:///private">]><a><t>&b;</t></a>""",
            "x".repeat(2*1024*1024+1))){
            val file=packed("word/document.xml" to payload)
            assertTrue(runCatching {OfficeAssets.inspect(file,"docx")}.isFailure)
        }
        assertTrue(runCatching {WorkspaceAssets.documentText("a\u0000b")}.isFailure)
    }

    @Test fun publicationCannotOverwriteOrEscapeAndRollsBackFailures(){
        val root=temp.newFolder()
        val out=File(root,"reports/note.docx")
        WorkspaceAssets.publish(root,"reports/note.docx"){file->file.writeText("done");"ok"}
        assertEquals("done",out.readText())
        for(path in listOf("reports/note.docx",".git/config","../outside","/tmp/a","a\\b","a//b")){
            var invoked=false
            assertTrue(runCatching {WorkspaceAssets.publish(root,path){invoked=true;"fail"}}.isFailure)
            assertFalse(invoked)
        }
        assertTrue(runCatching {WorkspaceAssets.publish(root,"draft.docx"){it.writeText("partial");error("cancelled")}}.isFailure)
        assertEquals(listOf("reports"),root.list().orEmpty().toList())
        assertEquals("done",out.readText())
    }

    @Test fun boundsVideoStartAndEnd(){
        assertEquals(1000 to 6200,WorkspaceAssets.clipRange("1000-6200"))
        for(input in listOf("-1-400","2-2","1","2000-1000","0-99999999999999"))
            assertTrue(runCatching {WorkspaceAssets.clipRange(input)}.isFailure)
    }

    @Test fun createdOfficeReceiptsCountBeyondPreviewLimitWithoutReturningContents(){
        val root=temp.newFolder()
        val content="私有字段".repeat(3400)+"\n\n末行\n"
        for((type,summary) in listOf("xlsx" to "XLSX · 3 行","docx" to "DOCX · 4 段")){
            val receipt=WorkspaceAssets.publish(root,"data.$type"){OfficeAssets.create(it,type,content)}
            assertTrue(receipt.startsWith("已创建并核验 data.$type · $summary · "))
            assertFalse("私有字段" in receipt || "末行" in receipt)
            assertTrue("预览已截断" in OfficeAssets.inspect(File(root,"data.$type"),type))
        }
    }
}
