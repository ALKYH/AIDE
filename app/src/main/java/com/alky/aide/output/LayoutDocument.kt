package com.alky.aide

import android.view.ContextThemeWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory

internal data class LayoutNode(val type:String,val attrs:Map<String,String>,val children:List<LayoutNode> = emptyList())

private data class CustomBase(val type:String,val layout:String?=null)

// Infer a safe native superclass and a statically referenced layout, without class loading.
private fun PreviewResources.customBase(name:String,depth:Int=0):CustomBase? {
    if(depth>4 || !name.matches(Regex("""[a-zA-Z_]\w*(\.[a-zA-Z_]\w*)+""")))return null
    val path=name.replace('.','/')
    val file=listOf("java/$path.kt","kotlin/$path.kt","java/$path.java").map {sourceSet+it}
        .firstOrNull {files.resource(it)?.let {f->f.isFile && f.length()<=262144}==true} ?: return null
    val source=read(file)
    val short=name.substringAfterLast('.')
    val parent=Regex("""\bclass\s+$short\b(?:[^{]{0,2048}?)(?:extends\s+|\)\s*:\s*|\s+:\s*)([\w.]+)""")
        .find(source)?.groupValues?.get(1) ?: return null
    val layout=Regex("""\binflate\s*\([^;{}]{0,150}?R\.layout\.(\w+)""").find(source)?.groupValues?.get(1)
    val simple=parent.substringAfterLast('.')
    val full=if('.' in parent)parent else Regex("""import\s+([\w.]+\.$simple)\b""").find(source)?.groupValues?.get(1)
        ?: name.substringBeforeLast('.')+"."+parent
    val inherited=if(full.startsWith("android.") || full.startsWith("androidx."))null else customBase(full,depth+1)
    return CustomBase(inherited?.type ?: simple,layout?.let {"@layout/$it"} ?: inherited?.layout)
}

internal fun readLayoutPreview(ws:Workspace,path:String,source:String,night:Boolean=false):PreviewDocument {
    val resources=PreviewResources(ws,path,night)
    val images=mutableMapOf<String,Bitmap>()
    val drawings=mutableMapOf<String,XmlElement>()
    val custom=mutableMapOf<String,CustomBase>()
    fun image(ref:String,scope:Map<String,String>){
        if(images.size+drawings.size>=24 || ref in images || ref in drawings)return
        val name=resources.file(ref,listOf("xml","png","webp","jpg","jpeg")) ?: return
        if(name.endsWith(".xml")){
            fun resolve(n:XmlElement):XmlElement=n.copy(attrs=n.attrs.mapValues {resources.resolve(it.value,scope)},
                children=n.children.mapTo(mutableListOf(),::resolve))
            drawings[ref]=resolve(resources.xml(name))
            return
        }
        val file=resources.files.resource(name) ?: return
        if(images.size>=10 || file.length()>8*1024*1024)return
        val options=BitmapFactory.Options().apply {inJustDecodeBounds=true;inSampleSize=1}
        BitmapFactory.decodeFile(file.path,options)
        if(options.outWidth<=0 || options.outHeight<=0)return
        while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize>768)options.inSampleSize*=2
        options.inJustDecodeBounds=false
        BitmapFactory.decodeFile(file.path,options)?.let {images[ref]=it}
    }
    var count=0
    fun parse(element:XmlElement,stack:Set<String>,depth:Int,parent:Map<String,String>):LayoutNode {
        require(++count<=400 && depth<=32){"布局层级过深或控件过多"}
        val scope=element.attrs["theme"]?.let {parent+resources.style(resources.resolve(it,parent))} ?: parent
        val name=if(element.name=="view")element.attrs["class"] ?: "View" else element.name
        val type=name.substringAfterLast('.')
        val attrs=resources.attributes(element,scope,type).toMutableMap()
        fun include(ref:String):LayoutNode {
            val target=resources.file(ref) ?: error("找不到布局 $ref")
            require(target !in stack){"布局循环引用：$target"}
            return parse(resources.xml(target),stack+target,depth+1,scope)
        }
        if(type=="include"){
            val child=include(attrs["layout"].orEmpty())
            return child.copy(attrs=child.attrs+attrs)
        }
        if(type=="layout")return parse(element.children.firstOrNull {it.name!="data"} ?: error("缺少布局内容"),stack,depth+1,scope)
        val isCustom='.' in name && !name.startsWith("android.") && !name.startsWith("androidx.") && !name.startsWith("com.google.android.material.")
        val base=if(isCustom)custom.getOrPut(name){resources.customBase(name) ?: CustomBase(type)} else null
        val original=base?.type ?: type
        val children=element.children.filter {it.name !in listOf("requestFocus","tag")}.map {parse(it,stack,depth+1,scope)}.toMutableList()
        val layout=attrs["tools:layout"] ?: base?.layout
        if(layout!=null && (isCustom || type=="fragment" || type=="FragmentContainerView")){
            val child=include(layout)
            if(child.type=="merge")children.addAll(0,child.children) else children.add(0,child)
        }
        if(isCustom || type=="fragment")attrs["previewClass"]=name
        if(original.endsWith("TextView") || original.endsWith("EditText"))
            attrs.putIfAbsent("textColor",resources.resolve("?attr/textColorPrimary",scope))
        listOfNotNull(attrs["src"] ?: attrs["srcCompat"],attrs["background"]).forEach {image(it,scope)}
        return LayoutNode(original,attrs,children)
    }
    val element=parsePreviewXml(source)
    val theme=resources.theme+resources.style(element.attrs["theme"])
    val root=parse(element,setOf(path),0,resources.theme)
    val background=resources.resolve("?attr/windowBackground",theme)
    image(background,theme)
    return PreviewDocument {context,_->
        val style=if(night)android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar
        LayoutRenderer(ContextThemeWrapper(context,style),images,drawings,night).render(root,background)
    }
}
