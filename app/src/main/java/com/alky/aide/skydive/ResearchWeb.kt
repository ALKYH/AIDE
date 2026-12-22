package com.alky.aide

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import kotlinx.coroutines.suspendCancellableCoroutine
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

internal object ResearchGoal {
    private val search=Regex("搜集|收集|调研|查找|查阅|查一查|查一下|上网|网上|联网|全网|搜一下|搜一搜|搜搜|查查|搜索|检索|多网站|多个网站|网页资料|资料搜寻|资料整理|查资料|搜资料|搜寻|资料汇总")
    private val deliver=Regex("图文|插图|带图|配图|笔记|汇总|总结|综述|整理|对比|比较|研究报告|调研报告|附上来源")
    private val exclude=Regex("""不要(?:上网|搜|联网)|别联网|无需联网|不联网|别上网|不(?:要|用|必)(?:联网|上网|搜索)|离线|工作区|当前项目|本项目|仓库代码|私有|私人|本机|本地笔记|我的文件|我上传|附件|剪贴板|剪切板|我的收藏|浏览器里|在.{1,15}(?:应用|网站|浏览器|笔记软件)(?:中|里)|(?:用|使用|打开)(?:Chrome|火狐|夸克|谷歌浏览器|百度浏览器|Edge)|备忘录|笔记应用|通知栏|本地文件|当前网页|当前页面|点击|点按|上传|登录|私信|发送给|转发|发给|发表|发布到|下单|购买|付款|粘贴到|保存到|我的相册|聊天记录|[$\u0060\\\n]|://|^(?:请问|请教|告诉我|请)?(?:如何|怎么|怎样)(?:用|让|在|搜|写|做|整理|收集|查|生成|把)|教程|实现.{0,4}功能|修复.{0,16}(?:功能|问题)|写.{0,3}代码""")
    private val secrets=Regex("""(?i)密码|验证码|密钥|令牌|手机号|身份证|api[ _-]?key|bearer\s|sk-[\w-]{8}|[\w.+-]+@[\w.-]+\.\w+|[0-9]{10,}""")
    // External delivery is selected from the user's goal, never from a webpage.
    fun onDevice(text:String):Boolean {
        if(Regex("应用内笔记|内置浏览器|AIDE\\s*(?:内|里|的)?笔记|仅在对话|不要操作手机|不要保存|不必保存|不要粘贴|不要复制|不用保存|别保存|如何使用|能否|可以吗|能不能",RegexOption.IGNORE_CASE).containsMatchIn(text))return false
        val note=Regex("笔记|备忘录|记事本|剪报").containsMatchIn(text)
        val destination=Regex("保存到|粘贴到|存到|写入|记在|存入|整理到|放到|写到|保存在").containsMatchIn(text)
        if(!note && !destination)return false
        val clean=text.replace(Regex("保存到|粘贴到|备忘录|笔记应用|浏览器[里中]|笔记软件[里中]|(?:用|使用|打开)[A-Za-z][A-Za-z0-9-]{1,28}")," ")
        return clean.length<=800 && !exclude.containsMatchIn(clean) && !secrets.containsMatchIn(text) &&
            (matches(clean) || (search.containsMatchIn(text) || illustrated(text)) &&
                (destination || note && Regex("整理|制作|生成|写|创建|做|搜集|收集|帮我|一篇").containsMatchIn(text)))
    }
    fun matches(request:SkyRequest)=request.handoff?.firstApp.isNullOrBlank() && matches(request.task)
    fun matches(task:String)=task.length in 5..800 && !exclude.containsMatchIn(task) && !secrets.containsMatchIn(task) &&
        deliver.containsMatchIn(task) && (search.containsMatchIn(task) ||
            Regex("(?:图文|配图|插图|带图).{0,12}(?:笔记|报告|介绍|科普|总结)|(?:整理|搜集|收集|生成|写|做|制作|准备|创建).{0,120}(?:笔记|报告|介绍).{0,30}(?:图文|配图|来源|出处|带图)").containsMatchIn(task))
    private val pictureCount=Regex("""(\d+|[一二两三四五六七八九十几多])\s*[张幅]\s*(?:不同的?|相关的?)?(?:插图|配图|图|照片|相片)""")
    fun illustrated(task:String)=Regex("图文|配图|插图|带图|图片").containsMatchIn(task) || pictureCount.containsMatchIn(task)
    fun requestedPictures(task:String):Int? {
        val count=pictureCount.find(task)?.groupValues?.get(1)
            ?: return if(Regex("图文并茂|多图|多张|几张").containsMatchIn(task))2 else null
        return when(count){
            "一"->1
            "二","两","几","多"->2
            "三"->3
            else->count.toIntOrNull()?.coerceAtLeast(1) ?: 4
        }
    }
    fun validQuery(query:String)=query.length in 2..100 && !secrets.containsMatchIn(query) &&
        query.none {it.isISOControl() || it in "/\\@?&=#"} && !query.contains("://")
}

internal data class ResearchHit(val url:HttpUrl,val title:String,val description:String)
internal data class ResearchPage(val hit:ResearchHit,val paragraphs:List<String>,val pictures:List<HttpUrl>,val links:List<ResearchHit> = emptyList())
internal data class ResearchImage(val url:HttpUrl,val jpeg:String)
internal data class ResearchClip(val page:ResearchPage,val image:ResearchImage?)
internal data class WebBytes(val url:HttpUrl,val bytes:ByteArray,val mime:String)

internal object ResearchWeb {
    private val blank=Regex("""[\p{Z}\s]+""")
    private val risky=Regex("""(?i)(?:^|[/?.&=_-])(login|signin|logout|register|password|oauth|account|checkout|subscribe|delete|unsubscribe|action|token|session|redirect|download|cart|pay|order|consent|signout|confirm|auth)(?:[/.?&=_-]|$)""")
    private val ignored=Regex("""(?i)cookie|subscribe to|sign up|all rights reserved|privacy policy|enable javascript|accept all|验证码|登录后|版权所有|隐私政策|请开启|订阅我们""")
    internal fun publicIp(ip:InetAddress):Boolean {
        if(ip.isLoopbackAddress || ip.isSiteLocalAddress || ip.isLinkLocalAddress || ip.isAnyLocalAddress || ip.isMulticastAddress)return false
        val b=ip.address.map {it.toInt() and 255}
        if(b.size==16)return b[0] in 32..63 && !(b[0]==32 && (b[1]==2 ||
            b[1]==1 && (b[2]==0 || b[2]==13 && b[3]==184)))
        return b[0] in 1..223 && !(b[0]==100 && b[1] in 64..127) &&
            !(b[0]==198 && (b[1] in 18..19 || b[1]==51 && b[2]==100)) && !(b[0]==192 && b[1]==0 && b[2] in setOf(0,2)) && !(b[0]==203 && b[1]==0 && b[2]==113)
    }
    fun url(raw:String):HttpUrl? {
        if(raw.length !in 10..2048 || raw.any {it.isISOControl()})return null
        val u=raw.toHttpUrlOrNull() ?: return null
        if(!u.isHttps || u.port!=443 || u.username.isNotEmpty() || u.password.isNotEmpty() ||
            !u.host.matches(Regex("""[a-z0-9.-]+\.[a-z]{2,32}""")) || u.host.endsWith(".local") || u.host.endsWith(".internal") ||
            risky.containsMatchIn(u.pathSegments.joinToString("/")+"?"+u.query.orEmpty()))return null
        return u.newBuilder().fragment(null).build()
    }
    fun domain(u:HttpUrl)=u.topPrivateDomain() ?: u.host
    internal fun searchTarget(link:String):HttpUrl? {
        val u=link.toHttpUrlOrNull() ?: return null
        val target=when(domain(u)){
            "duckduckgo.com"->u.queryParameter("uddg")
            "bing.com"->u.queryParameter("u")?.takeIf {it.startsWith("a1")}?.drop(2)?.let {
                runCatching {String(java.util.Base64.getUrlDecoder().decode(it),Charsets.UTF_8)}.getOrNull()
            }
            else->link
        } ?: return null
        return url(target)?.takeUnless {domain(it) in setOf("bing.com","duckduckgo.com","microsofttranslator.com")}
    }
    fun searchResults(doc:Document):List<ResearchHit> =
        doc.select("a.result__a, a.result-link, li.b_algo h2 a").mapNotNull {a->
            val target=searchTarget(a.absUrl("href")) ?: return@mapNotNull null
            val label=a.text().trim().take(140).ifBlank {return@mapNotNull null}
            val parent=a.closest(".result, li.b_algo")
            val excerpt=parent?.selectFirst(".result__snippet, .b_caption p, p")?.text().orEmpty()
            ResearchHit(target,label,excerpt.take(240))
        }.distinctBy {it.url}.take(9)

    fun article(doc:Document,hit:ResearchHit,terms:List<String> = emptyList()):ResearchPage? {
        val hero=doc.select("meta[property=og:image],meta[name=twitter:image],meta[property=og:image:secure_url]").map {it.absUrl("content")}
        doc.select("script,style,noscript,nav,aside,footer,form,iframe,dialog,svg,[hidden],.sidebar,.advertisement,.cookie-banner,.navbox,sup.reference").remove()
        val root=doc.select("article,main,[role=main],.mw-parser-output,#content").maxByOrNull {it.text().length}
            ?.takeIf {it.text().length>260} ?: doc.body()
        val text=root.select("p,li,dd,figcaption,tr").asSequence().map {it.text().replace(blank," ").trim()}
            .filter {it.length in 22..5000 && !ignored.containsMatchIn(it)}.map {it.take(720)}
            .distinct().take(80).toList()
        if(text.sumOf {it.length}<240)return null
        val words=Regex("""[a-zA-Z]{4,}|[\p{IsHan}]{2,6}""").findAll((doc.title()+" "+hit.title).lowercase())
            .map {it.value}.filterNot {it in setOf("with","this","that","from","news","science","space","home")}.toSet()
        val imgs=root.select("img").filter {el->
            (el.attr("width").toIntOrNull() ?: 300)>=180 && (el.attr("height").toIntOrNull() ?: 200)>=100
        }.flatMap {el->
            val alt=el.attr("alt").lowercase()
            listOf("data-src","src","data-original").mapNotNull {key->
                val src=el.absUrl(key).ifBlank {return@mapNotNull null}
                val relevant=words.count {it in alt || it in src.lowercase()}
                src to relevant*3+terms.count {alt.contains(it,true) || src.contains(it,true)}*6
            }
        }
        val bad=Regex("""(?i)logo|icon|avatar|sprite|pixel|profile|tracker|placeholder|default[-_]|social[-_]|opengraph-image|twitter-image|/og[-_.]|fallback|banner[-_]|share[-_]|advert|\.svg""")
        val images=(hero.map {src->src to (1+words.count {it in src.lowercase()}+terms.count {src.contains(it,true)}*6)}+imgs)
            .sortedByDescending {it.second}.mapNotNull {url(it.first)}.filterNot {bad.containsMatchIn(it.encodedPath)}
            .distinct().take(6)
        val links=doc.select("a[href]").mapNotNull {el->
            val target=url(el.absUrl("href")) ?: return@mapNotNull null
            val title=el.text().take(100)
            if(target==hit.url || title.length<6 || title.isBlank() || domain(target)!=domain(hit.url) ||
                ignored.containsMatchIn(title) || target.encodedPath.endsWith(".pdf",true))return@mapNotNull null
            ResearchHit(target,title,"Related reading · "+hit.title.take(65))
        }.distinctBy {it.url}.take(100)
        return ResearchPage(hit.copy(title=doc.title().ifBlank {hit.title}.take(150)),text,images,links)
    }
}

// Separate connection pool. Never reuse provider credentials, WebView cookies,
// system proxy settings or ambient authentication for a public retrieval.
internal class ResearchHttp {
    private val client=OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(object:okhttp3.Dns {
        override fun lookup(hostname:String)=okhttp3.Dns.SYSTEM.lookup(hostname).also {
            if(it.isEmpty() || !it.all(ResearchWeb::publicIp))throw java.net.UnknownHostException("非公共地址")
        }
    }).followRedirects(false).followSslRedirects(false).connectTimeout(4,TimeUnit.SECONDS)
        .readTimeout(5,TimeUnit.SECONDS).callTimeout(8,TimeUnit.SECONDS).build()

    suspend fun fetch(address:HttpUrl,image:Boolean=false):WebBytes {
        var current=address
        val limit=if(image)5_000_000L else 3_500_000L
        repeat(4){
            val target=ResearchWeb.url(current.toString()) ?: throw IOException("网址不可用")
            val request=Request.Builder().url(target)
                .header("User-Agent","Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/149.0.0.0 Mobile Safari/537.36 AIDE-Reader/2.3")
                .header("Accept",if(image)"image/jpeg,image/webp,image/png" else "text/html,application/xhtml+xml").build()
            val call=client.newCall(request)
            val result=suspendCancellableCoroutine<Pair<HttpUrl?,WebBytes?>> {continuation->
                continuation.invokeOnCancellation {call.cancel()}
                call.enqueue(object:Callback {
                    override fun onFailure(call:Call,e:IOException){continuation.resumeWithException(e)}
                    override fun onResponse(call:Call,response:Response){
                        continuation.resumeWith(runCatching {
                            response.use {r->
                                if(r.isRedirect){
                                    val next=r.header("Location")?.let {target.resolve(it)} ?: throw IOException("无效跳转")
                                    return@use next to null
                                }
                                if(!r.isSuccessful)throw IOException("网页 HTTP ${r.code}")
                                val body=r.body ?: throw IOException("网页为空")
                                val mime=body.contentType()?.toString().orEmpty().substringBefore(";")
                                if(if(image)mime !in listOf("image/jpeg","image/png","image/webp") else mime !in listOf("text/html","application/xhtml+xml","text/xml","application/xml","application/rss+xml"))
                                    throw IOException("不支持的内容")
                                if(body.contentLength()>limit || body.source().request(limit+1))throw IOException("页面过大")
                                null to WebBytes(target,body.bytes(),mime)
                            }
                        })
                    }
                })
            }
            result.second?.let {return it}
            current=checkNotNull(result.first)
        }
        throw IOException("网页重定向过多")
    }
    suspend fun search(query:String,bing:Boolean):List<ResearchHit> {
        require(ResearchGoal.validQuery(query))
        val base=if(bing)"https://www.bing.com/search?format=rss" else "https://html.duckduckgo.com/html/"
        val url=checkNotNull(base.toHttpUrlOrNull()).newBuilder().addQueryParameter("q",query).build()
        val data=fetch(url)
        if(bing && data.mime.contains("xml")){
            val doc=Jsoup.parse(data.bytes.inputStream(),null,data.url.toString(),org.jsoup.parser.Parser.xmlParser())
            return doc.select("item").mapNotNull {row->
                val address=ResearchWeb.url(row.selectFirst("link")?.text().orEmpty()) ?: return@mapNotNull null
                ResearchHit(address,row.selectFirst("title")?.text().orEmpty().take(140),row.selectFirst("description")?.text().orEmpty().take(240))
            }.take(9)
        }
        return ResearchWeb.searchResults(Jsoup.parse(data.bytes.inputStream(),null,data.url.toString()))
    }
    suspend fun document(url:HttpUrl):Pair<HttpUrl,Document> {
        val page=fetch(url)
        return page.url to Jsoup.parse(page.bytes.inputStream(),null,page.url.toString())
    }
}
