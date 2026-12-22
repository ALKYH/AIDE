package com.alky.aide

import org.json.JSONObject
import org.jsoup.nodes.Entities

internal data class ResearchSection(val clip:ResearchClip,val heading:String,val text:String,val paragraph:Int)
internal data class ResearchNote(val title:String,val intro:String,val sections:List<ResearchSection>,val conclusion:String){
    val images get()=sections.count {it.clip.image!=null}
    val sites get()=sections.map {ResearchWeb.domain(it.clip.page.hit.url)}.distinct()
    fun summary():String=buildString {
        append(title).append("\n\n").append(intro)
        sections.forEachIndexed {index,section->
            append("\n\n").append(index+1).append(". ").append(section.heading).append(" · ").append(section.text)
        }
        append("\n\n").append(conclusion).append("\n\n").append(sites.joinToString(" · "))
    }
    fun html()=ResearchMarkup.document(title,buildString {
        append("<small>AIDE &nbsp; / &nbsp; 资料笔记 &nbsp; · &nbsp; ${sites.size} 个网站</small>")
        append("<h1>${safe(title)}</h1><p class=lead>${safe(intro)}</p>")
        sections.forEachIndexed {i,section->
            val page=section.clip.page
            append("<section><small>0${i+1} &nbsp; / &nbsp; ${safe(page.hit.url.host)}</small>")
            append("<h2>${safe(section.heading)}</h2>")
            section.clip.image?.let {img->
                append("<figure><img alt='${safe(page.hit.title)}' src='data:image/jpeg;base64,${img.jpeg}'>")
                append("<figcaption><a href='${safe(img.url.toString())}'>图片来源 · ${safe(img.url.host)}</a></figcaption></figure>")
            }
            append("<p>${safe(section.text)}</p>")
            append("<details><summary>核对原文</summary><blockquote>${safe(excerpt(page.paragraphs[section.paragraph]))}</blockquote></details>")
            append("<a href='${safe(page.hit.url.toString())}'>[${i+1}] ${safe(page.hit.title)} ↗</a></section>")
        }
        append("<h2>小结</h2><p>${safe(conclusion)}</p>")
    })
    companion object {
        private fun excerpt(value:String):String {
            val short=value.split(Regex("\\s+")).take(16).joinToString(" ").take(96)
            return if(short.length<value.length)"$short…" else short
        }
        // Some providers echo internal [source, paragraph] pairs in the prose.
        // Only the validated section references are visible in the document.
        private val inlineIds=Regex("""\s*\[\[\s*\d+\s*,\s*\d+\s*](?:\s*,\s*\[\s*\d+\s*,\s*\d+\s*])*]""")
        private fun JSONObject.prose(name:String,max:Int):String =
            getString(name).replace(inlineIds,"").trim().replace(Regex("""[\p{Cc}\p{Cf}]+""")," ").also {
                require(it.none {ch->ch in "<>"} && it.length in 2..max && "://" !in it && !it.contains("]("))
            }
        fun parse(obj:JSONObject,clips:List<ResearchClip>,illustrated:Boolean):ResearchNote {
            val rows=obj.getJSONArray("sections")
            require(rows.length() in 2..5){"row-count"}
            val photos=mutableSetOf<String>()
            val sections=List(rows.length()){i->
                val item=rows.getJSONObject(i)
                val clip=requireNotNull(clips.getOrNull(item.getInt("source")-1)){"source-id"}
                val p=item.getInt("paragraph")-1
                require(p in clip.page.paragraphs.indices){"paragraph-id"}
                val unique=clip.image?.takeIf {photos.add(it.jpeg)}
                ResearchSection(clip.copy(image=unique),item.prose("heading",80),item.prose("text",650),p)
            }
            val note=ResearchNote(obj.prose("title",80),obj.prose("intro",450),sections,obj.prose("conclusion",500))
            require(note.sites.size>=2){"source-diversity"}
            if(illustrated)require(sections.mapNotNull {it.clip.image?.jpeg}.distinct().size>=2){"missing-pictures"}
            return note
        }
    }
}

internal fun safe(text:String)=Entities.escape(text).replace("'","&#39;").replace("\"","&quot;")
internal object ResearchMarkup {
    fun document(title:String,body:String)="""<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<title>${safe(title)}</title><style>
:root{color-scheme:light dark;--ink:#1d2724;--soft:#63716b;--green:#11674e;--surface:#f3f6f5;--card:#fff}
@media(prefers-color-scheme:dark){:root{--ink:#e6ebe9;--soft:#acb8b3;--green:#84ddbb;--surface:#101513;--card:#1d2421}}
body{margin:auto;max-width:740px;background:var(--surface);padding:26px 18px 60px;color:var(--ink);font:16px/1.75 system-ui,sans-serif;overflow-wrap:anywhere}
small,figcaption,summary{font-size:13px;color:var(--soft)}h1,h2{line-height:1.35;letter-spacing:-.02em;margin:10px 0}h1{font-size:29px}h2{font-size:21px}
section{background:var(--card);padding:18px;margin:18px 0;border-radius:22px}a{color:var(--green);text-decoration:none;font-size:14px}
figure{margin:16px 0}img{display:block;width:100%;max-height:480px;object-fit:contain;border-radius:14px}
figcaption{text-align:right}figcaption a{font-size:12px;color:var(--soft)}blockquote{margin:8px;padding-left:12px;border-left:3px solid var(--green);font-size:14px}
details{margin:12px 0}.lead{font-size:17px}p{margin:12px 0}
</style></head><body>$body</body></html>"""
    fun results(query:String,hits:List<ResearchHit>)=document(query,buildString {
        append("<small>公开网页搜索 · ${hits.size} 条结果</small><h1>${safe(query)}</h1>")
        hits.forEach {append("<section><small>${safe(it.url.host)}</small><h2>${safe(it.title)}</h2>${safe(it.description)}</section>")}
    })
    fun page(clip:ResearchClip)=document(clip.page.hit.title,buildString {
        append("<small>${safe(clip.page.hit.url.host)} · 阅读模式</small><h1>${safe(clip.page.hit.title)}</h1>")
        clip.image?.let {append("<img alt='' src='data:image/jpeg;base64,${it.jpeg}'>")}
        clip.page.paragraphs.forEach {append("<p>${safe(it)}</p>")}
    })
}
