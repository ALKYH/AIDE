package com.alky.aide

import java.io.File
import java.io.StringReader
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** A small OOXML subset. Never extract a package or resolve external relationships. */
internal object OfficeAssets {
    private const val XML="""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""
    private const val rel="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val packageRel="http://schemas.openxmlformats.org/package/2006/relationships"
    private const val sheet="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val mime="application/vnd.openxmlformats-officedocument"
    private val numeric=Regex("""-?(?:0|[1-9]\d*)(?:\.\d+)?""")
    private fun escape(text:String)=text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")

    private fun column(index:Int):String {
        var n=index+1
        var column=""
        while(n>0){
            column=('A'+(n-1)%26)+column
            n=(n-1)/26
        }
        return column
    }

    private fun table(content:String):String {
        val rows=content.trimEnd('\n').split('\n').map {it.split('\t')}
        val width=rows.maxOf {it.size}
        require(width<=128 && rows.size<=4096 && rows.sumOf {it.size}<=12000){"表格最多 128 列、4096 行、12000 个单元格"}
        return buildString {
            append("""<worksheet xmlns="$sheet"><sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews><cols>""")
            for(i in 0 until width){
                val size=rows.maxOf {row->row.getOrNull(i).orEmpty().sumOf {if(it.code>127)2L else 1L}}
                append("""<col min="${i+1}" max="${i+1}" width="${(size+3).coerceIn(12L,56L)}" customWidth="1"/>""")
            }
            append("</cols><sheetData>")
            rows.forEachIndexed {r,cells->
                append("""<row r="${r+1}">""")
                cells.forEachIndexed {c,value->
                    require(value.length<=32767){"单元格内容过长"}
                    val ref=column(c)+(r+1)
                    if(value.length<=15 && numeric.matches(value)){
                        append("""<c r="$ref"><v>$value</v></c>""")
                    }else{
                        // Inline text, including leading '=' and '+' signs, never becomes a formula.
                        val text="""<t xml:space="preserve">${escape(value)}</t>"""
                        val rich=if(r==0)"<r><rPr><b/></rPr>$text</r>" else text
                        append("""<c r="$ref" t="inlineStr"><is>$rich</is></c>""")
                    }
                }
                append("</row>")
            }
            append("</sheetData></worksheet>")
        }
    }

    private fun word(content:String)=buildString {
        append("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>""")
        for(line in content.lineSequence()){
            val level=WorkspaceAssets.headingLevel(line)
            val heading=level>0
            val text=if(heading)line.drop(level+1) else line
            val style=if(heading)"""<w:b/><w:color w:val="215F56"/><w:sz w:val="${(38-2*level).coerceAtLeast(26)}"/>""" else """<w:sz w:val="23"/>"""
            append("""<w:p><w:pPr><w:spacing w:after="140"/></w:pPr><w:r><w:rPr>$style</w:rPr>""")
            append("""<w:t xml:space="preserve">${escape(text)}</w:t></w:r></w:p>""")
        }
        append("""<w:sectPr><w:pgSz w:w="11906" w:h="16838"/></w:sectPr></w:body></w:document>""")
    }

    fun create(file:File,ext:String,content:String):String {
        require(ext=="xlsx" || ext=="docx")
        val workbook=ext=="xlsx"
        val main=if(workbook)"xl/workbook.xml" else "word/document.xml"
        val type=if(workbook)"spreadsheetml.sheet" else "wordprocessingml.document"
        val extra=if(workbook)"""<Override PartName="/xl/worksheets/sheet1.xml" ContentType="$mime.spreadsheetml.worksheet+xml"/>""" else ""
        ZipOutputStream(file.outputStream().buffered()).use {zip->
            fun part(name:String,data:String){
                zip.putNextEntry(ZipEntry(name))
                zip.write((XML+data).toByteArray())
                zip.closeEntry()
            }
            part("[Content_Types].xml","""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/$main" ContentType="$mime.$type.main+xml"/>$extra</Types>""")
            part("_rels/.rels","""<Relationships xmlns="$packageRel"><Relationship Id="rId1" Type="$rel/officeDocument" Target="$main"/></Relationships>""")
            if(workbook){
                part(main,"""<workbook xmlns="$sheet" xmlns:r="$rel"><sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                part("xl/_rels/workbook.xml.rels","""<Relationships xmlns="$packageRel"><Relationship Id="rId1" Type="$rel/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                part("xl/worksheets/sheet1.xml",table(content))
            }else part(main,word(content))
        }
        // Read the saved structure once, without building or sharing a text preview.
        val expected=(if(workbook)content.trimEnd('\n') else content).count {it=='\n'}+1
        return read(file,ext,expected)
    }

    private const val xmlLimit=2*1024*1024
    private const val previewLimit=12000
    private class Reader(val shared:MutableList<String>,val output:StringBuilder?,val countTag:String?):DefaultHandler() {
        var count=0
            private set
        private var depth=0
        private var nodes=0
        private var tag=""
        private var cellType=""
        private val value=StringBuilder()
        private var column=0
        private var inCell=false
        private var inShared=false
        override fun resolveEntity(publicId:String?,systemId:String?):InputSource=error("不支持外部 XML 引用")
        private fun write(text:String){
            if(output==null)return
            if(output.length<=previewLimit)output.append(text.take(previewLimit+1-output.length))
        }
        override fun startElement(uri:String?,localName:String?,qName:String?,attributes:Attributes){
            require(++nodes<=80000 && ++depth<=64){"文档 XML 过于复杂"}
            val name=localName.orEmpty().ifEmpty {qName.orEmpty().substringAfter(':')}
            if(countTag!=null){
                if(name==countTag)count++
                return
            }
            when(name){
                "si"->{require(!inCell && !inShared);value.clear();inShared=true}
                "row"->column=0
                "c"->{
                    require(!inCell && !inShared)
                    value.clear()
                    inCell=true
                    val ref=attributes.getValue("r").orEmpty().takeWhile {it in 'A'..'Z'}
                    val index=if(ref.length in 1..3)ref.fold(0){n,c->n*26+(c-'A'+1)}-1 else column
                    if(column>0)write("\t")
                    repeat((index-column).coerceIn(0,128)){write("\t")}
                    column=index+1
                    cellType=attributes.getValue("t").orEmpty()
                }
                "t","v"->tag=name
                "br","cr"->write("\n")
                "tab"->write("\t")
            }
        }
        override fun characters(ch:CharArray,start:Int,length:Int){
            if(countTag!=null)return
            if(tag=="t" || tag=="v"){
                if(inCell || inShared)value.append(ch,start,length)
                else if(tag=="t")write(String(ch,start,length))
            }
        }
        override fun endElement(uri:String?,localName:String?,qName:String?){
            depth--
            if(countTag!=null)return
            when(localName.orEmpty().ifEmpty {qName.orEmpty().substringAfter(':')}){
                "t","v"->tag=""
                "si"->{
                    require(shared.size<30000){"共享字符串过多"}
                    shared.add(value.toString())
                    inShared=false
                }
                "c"->{
                    val raw=value.toString()
                    write(if(cellType=="s")shared.getOrNull(raw.toIntOrNull() ?: -1) ?: "[缺失引用]" else raw)
                    inCell=false
                }
                "p","row"->write("\n")
            }
        }
    }

    fun inspect(file:File,ext:String)=read(file,ext,null)

    private fun read(file:File,ext:String,expected:Int?):String=ZipFile(file).use {archive->
        require(archive.size()<=2048){"文档包含过多条目"}
        val shared=mutableListOf<String>()
        val result=StringBuilder()
        var remaining=6*1024*1024
        val factory=SAXParserFactory.newInstance().apply {isNamespaceAware=true}
        fun parse(name:String,countTag:String?=null):Int{
            val entry=archive.getEntry(name) ?: error("缺少文档部件 $name")
            require(entry.size in 1L..minOf(xmlLimit,remaining).toLong()){"文档内容超过读取限制"}
            val bytes=ByteArray(entry.size.toInt())
            remaining-=bytes.size
            archive.getInputStream(entry).use {input->
                java.io.DataInputStream(input).readFully(bytes)
                require(input.read()==-1){"文档部件长度不匹配"}
            }
            val text=Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
            require("<!DOCTYPE" !in text && "<!ENTITY" !in text && '\u0000' !in text){"不支持文档类型和实体声明"}
            val reader=Reader(shared,if(countTag==null)result else null,countTag)
            factory.newSAXParser().parse(InputSource(StringReader(text)),reader)
            return reader.count
        }
        if(expected!=null){
            val sheet=ext=="xlsx"
            val parts=listOf("[Content_Types].xml","_rels/.rels")+
                if(sheet)listOf("xl/workbook.xml","xl/_rels/workbook.xml.rels") else emptyList()
            check(parts.all { (archive.getEntry(it)?.size ?: 0L)>0 }){"文档包不完整"}
            val count=if(sheet)parse("xl/worksheets/sheet1.xml","row") else parse("word/document.xml","p")
            check(count==expected){"文档结构与写入内容不一致"}
            return@use if(sheet)"XLSX · $count 行" else "DOCX · $count 段"
        }
        if(ext=="docx")parse("word/document.xml")
        else {
            val pattern=Regex("""xl/worksheets/sheet(\d{1,6})\.xml""")
            val sheets=archive.entries().asSequence().mapNotNull {pattern.matchEntire(it.name)}
                .sortedBy {it.groupValues[1].toInt()}.toList()
            require(sheets.isNotEmpty()){"没有可读取的工作表"}
            if(archive.getEntry("xl/sharedStrings.xml")!=null)parse("xl/sharedStrings.xml")
            for(item in sheets.take(8)){
                if(result.length>previewLimit)break
                result.appendLine("工作表 "+item.groupValues[1])
                parse(item.value)
            }
            if(sheets.size>8)result.appendLine("仅显示前 8 张工作表")
        }
        if(result.length>previewLimit)result.take(previewLimit).toString()+"\n… 预览已截断"
        else result.toString().trimEnd()
    }
}
