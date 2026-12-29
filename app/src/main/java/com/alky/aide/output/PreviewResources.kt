package com.alky.aide

import android.content.res.Configuration
import android.graphics.Color
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader

internal data class XmlElement(val name:String,val attrs:Map<String,String>,
    val children:MutableList<XmlElement> = mutableListOf(),val text:StringBuilder=StringBuilder())

internal fun parsePreviewXml(source:String,limit:Int=400):XmlElement {
    require(!source.contains("<!DOCTYPE",true)){"不支持 XML 文档类型声明"}
    val parser=Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
        setInput(StringReader(source.removePrefix("\uFEFF")))
    }
    val stack=ArrayDeque<XmlElement>()
    var root:XmlElement?=null
    var count=0
    while(parser.next()!=XmlPullParser.END_DOCUMENT){
        when(parser.eventType){
            XmlPullParser.START_TAG->{
                require(++count<=limit && parser.depth<=32){"XML 层级过深或节点过多"}
                val attrs=buildMap {
                    for(i in 0 until parser.attributeCount){
                        val prefix=if(parser.getAttributeNamespace(i)=="http://schemas.android.com/tools")"tools:" else ""
                        put(prefix+parser.getAttributeName(i),parser.getAttributeValue(i))
                    }
                }
                val node=XmlElement(parser.name,attrs)
                if(stack.isEmpty()){
                    require(root==null){"布局只能有一个根节点"}
                    root=node
                }else stack.last().children.add(node)
                stack.addLast(node)
            }
            XmlPullParser.END_TAG->stack.removeLast()
            XmlPullParser.TEXT->if(stack.isEmpty())require(parser.isWhitespace){"根节点之外不能包含文本"}
                else stack.last().text.append(parser.text)
        }
    }
    require(stack.isEmpty()){"布局标签未闭合：<"+stack.last().name+">"}
    return root ?: error("没有找到布局根节点")
}

internal fun previewColor(value:String?):Int? {
    val raw=value?.removePrefix("@android:color/") ?: return null
    if(raw=="transparent")return Color.TRANSPARENT
    val code=if(raw.startsWith('#') && raw.length in 4..5)"#"+raw.drop(1).map {"$it$it"}.joinToString("") else raw
    return runCatching {Color.parseColor(code)}.getOrNull()
}

// Resolve the source set without loading project bytecode or installing an APK.
internal class PreviewResources(private val ws:Workspace,path:String,val night:Boolean){
    val files=PreviewFiles(ws)
    val res=path.substringBeforeLast('/',"").substringBeforeLast('/',"").takeIf {it.substringAfterLast('/')=="res"}
    val sourceSet=res?.removeSuffix("res").orEmpty()
    private val styles=mutableMapOf<String,XmlElement>()
    private val values=mutableMapOf<String,String>()
    private var remaining=6*1024*1024
    private val config=ws.context.resources.configuration
    private val dirs=res?.let {files.resource(it)?.listFiles().orEmpty().filter {f->f.isDirectory && f.isWorkspaceEntry()}}.orEmpty()
    val theme:Map<String,String>
    private val cache=mutableMapOf<String,XmlElement>()

    private fun score(dir:File):Int {
        var score=0
        for(q in dir.name.split('-').drop(1)){
            score+=when {
                q=="night" && night || q=="notnight" && !night->1000
                q=="land" && config.orientation==Configuration.ORIENTATION_LANDSCAPE ||
                    q=="port" && config.orientation==Configuration.ORIENTATION_PORTRAIT->2000
                q==config.locales[0].language->4000
                q=="r"+config.locales[0].country->100
                q.matches(Regex("v[0-9]+")) && (q.drop(1).toIntOrNull() ?: 999)<=android.os.Build.VERSION.SDK_INT->q.drop(1).toInt()
                q in listOf("anydpi","nodpi","mdpi","hdpi","xhdpi","xxhdpi","xxxhdpi")->50
                else->return -1
            }
        }
        return score
    }
    private val folders by lazy {dirs.map {it to score(it)}.filter {it.second>=0}.sortedBy {it.second}
        .groupBy({it.first.name.substringBefore('-')},{it.first})}

    fun file(ref:String,extensions:List<String> = listOf("xml")):String? {
        if(res==null || !ref.matches(Regex("@(drawable|mipmap|layout|color)/[a-z0-9_]+")))return null
        val kind=ref.drop(1).substringBefore('/')
        for(folder in folders[kind].orEmpty().asReversed()){
            for(ext in extensions){
                val path="$res/"+folder.name+"/"+ref.substringAfter('/')+"."+ext
                val file=files.resource(path) ?: continue
                if(file.isFile && file.isWorkspaceEntry())return path
            }
        }
        return null
    }
    fun read(path:String):String {
        val size=(files.resource(path) ?: error("关联资源不可访问")).length()
        require(size in 0..remaining.toLong()){"引用的资源过大"}
        remaining-=size.toInt()
        return ws.readSource(path)
    }
    fun xml(path:String)=cache.getOrPut(path){parsePreviewXml(read(path))}
    private fun text(node:XmlElement):String=node.text.toString().trim().replace("\\n","\n").replace("\\'","'")
    init {
        var budget=128
        for(dir in folders["values"].orEmpty()){
            for(f in dir.listFiles().orEmpty().sortedBy {it.name}){
                if(f.extension!="xml" || !f.isWorkspaceEntry() || budget<=0 || f.length()>remaining)continue
                budget--
                val root=runCatching {parsePreviewXml(read("$res/"+dir.name+"/"+f.name),12000)}.getOrNull() ?: continue
                for(item in root.children){
                    val name=item.attrs["name"] ?: continue
                    when(val type=item.attrs["type"] ?: item.name){
                        "style"->styles[name]=item
                        "string","color","dimen","integer","bool","drawable"->values["@$type/$name"]=text(item)
                    }
                }
            }
        }
        val manifest=sourceSet+"AndroidManifest.xml"
        val app=runCatching {xml(manifest).children.first {it.name=="application"}}.getOrNull()
        val projectTheme=app?.attrs?.get("theme") ?: styles.keys.firstOrNull {it=="AppTheme" || it.startsWith("Theme.")}
        theme=style(projectTheme)
    }
    fun style(ref:String?):Map<String,String>{
        var name=ref?.removePrefix("@style/") ?: return emptyMap()
        val result=mutableMapOf<String,String>()
        val seen=mutableSetOf<String>()
        while(name.isNotBlank() && seen.size<16 && seen.add(name)){
            val style=styles[name] ?: break
            for(item in style.children){
                val key=item.attrs["name"]?.removePrefix("android:") ?: continue
                result.putIfAbsent(key,text(item))
            }
            name=style.attrs["parent"]?.removePrefix("@style/") ?: name.substringBeforeLast('.', "")
        }
        return result
    }
    private val defaults by lazy {
        val bg=if(night)"#151519" else "#ffffff"
        val fg=if(night)"#f1f1f4" else "#202124"
        val accent=if(night)"#b9c3ff" else "#35499c"
        mapOf("colorBackground" to bg,"windowBackground" to "?attr/colorBackground","colorSurface" to "?attr/colorBackground",
            "colorOnSurface" to fg,"textColorPrimary" to "?attr/colorOnSurface","textColorSecondary" to if(night)"#cccccc" else "#616161",
            "colorPrimary" to accent,"colorAccent" to "?attr/colorPrimary","colorOnPrimary" to "#ffffff","colorOnBackground" to fg)
    }
    fun resolve(value:String,scope:Map<String,String> = theme):String{
        var v=value
        repeat(16){
            val key=v.removePrefix("?").substringAfterLast('/').removePrefix("android:")
            val next=when{
                v.startsWith("?")->scope[key] ?: defaults[key]
                v.startsWith("@color/") && v !in values->file(v)?.let {path->
                    val items=xml(path).children
                    (items.firstOrNull {it.attrs.keys.none {attr->attr.startsWith("state_")}} ?: items.firstOrNull())?.attrs?.get("color")
                }
                v.startsWith("@android:")->{
                    val name=v.substringAfter(':')
                    val sys=android.content.res.Resources.getSystem()
                    val id=sys.getIdentifier(name.substringAfter('/'),name.substringBefore('/'),"android")
                    if(id==0)null else runCatching {
                        when(name.substringBefore('/')){
                            "string"->sys.getString(id)
                            "color"->"#%08X".format(sys.getColor(id,null))
                            "dimen"->sys.getDimension(id).toString()+"px"
                            else->null
                        }
                    }.getOrNull()
                }
                else->values[v]
            }
            if(next==null || next==v)return v
            v=next
        }
        return v
    }
    fun attributes(node:XmlElement,scope:Map<String,String>,type:String):Map<String,String>{
        val defaults=when{
            type.endsWith("Button")->"buttonStyle"
            type.endsWith("EditText")->"editTextStyle"
            type.endsWith("TextView")->"textViewStyle"
            else->""
        }
        val styled=style(scope[defaults])+style(node.attrs["style"]?.let {resolve(it,scope)})+node.attrs
        val attrs=(style(styled["textAppearance"]?.let {resolve(it,scope)})+styled).toMutableMap()
        for((k,v) in node.attrs)if(k.startsWith("tools:"))attrs[k.removePrefix("tools:")]=v
        if(type.endsWith("TextView") || type.endsWith("EditText") || type=="CheckBox" || type=="RadioButton")
            attrs.putIfAbsent("textColor","?android:attr/textColorPrimary")
        return attrs.mapValues {resolve(it.value,scope)}
    }
}
