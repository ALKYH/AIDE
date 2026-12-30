package com.alky.aide

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import androidx.core.graphics.PathParser
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import androidx.constraintlayout.widget.ConstraintLayout
import kotlin.math.roundToInt

private typealias Attrs=Map<String,String>

internal class LayoutRenderer(private val context:Context,private val images:Map<String,Bitmap>,private val drawings:Map<String,XmlElement>,
    private val night:Boolean){
    private val ids=mutableMapOf<String,Int>()
    private val metrics=context.resources.displayMetrics
    private fun id(value:String?):Int=when(value){
        null -> View.NO_ID
        "parent" -> 0
        else -> ids.getOrPut(value.substringAfterLast('/')){View.generateViewId()}
    }

    private fun px(value:String?,fallback:Int=0):Int {
        if(value==null)return fallback
        val unit=when{
            value.endsWith("sp")->TypedValue.COMPLEX_UNIT_SP
            value.endsWith("px")->TypedValue.COMPLEX_UNIT_PX
            else->TypedValue.COMPLEX_UNIT_DIP
        }
        val number=value.trimEnd {it.isLetter()}.toFloatOrNull()?.takeIf {it.isFinite()} ?: return fallback
        return TypedValue.applyDimension(unit,number,metrics).coerceIn(-8192f,8192f).roundToInt()
    }
    private fun size(value:String?)=when(value){
        "match_parent","fill_parent"->MATCH_PARENT
        "wrap_content",null->WRAP_CONTENT
        else->px(value).coerceAtLeast(0)
    }
    private fun color(value:String?)=previewColor(value)
    private val vectors=mutableMapOf<String,Bitmap>()
    private fun drawable(ref:String?):android.graphics.drawable.Drawable? {
        if(ref==null)return null
        images[ref]?.let {return BitmapDrawable(context.resources,it)}
        val xml=drawings[ref] ?: return null
        if(xml.name=="vector"){
            val bitmap=vectors.getOrPut(ref){
                val w=px(xml.attrs["width"],64).coerceIn(1,384)
                val h=px(xml.attrs["height"],64).coerceIn(1,384)
                val result=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                val canvas=Canvas(result)
                canvas.scale(w/(xml.attrs["viewportWidth"]?.toFloatOrNull() ?: 24f).coerceAtLeast(.1f),
                    h/(xml.attrs["viewportHeight"]?.toFloatOrNull() ?: 24f).coerceAtLeast(.1f))
                fun draw(element:XmlElement){
                    val a=element.attrs
                    if(element.name=="path"){
                        val data=a["pathData"]?.takeIf {it.length<=16384} ?: return
                        val path=PathParser.createPathFromPathData(data)
                        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
                        color(a["fillColor"])?.let {paint.color=it;canvas.drawPath(path,paint)}
                        color(a["strokeColor"])?.let {
                            paint.color=it;paint.style=Paint.Style.STROKE
                            paint.strokeWidth=a["strokeWidth"]?.toFloatOrNull() ?: 1f
                            canvas.drawPath(path,paint)
                        }
                    }else if(element.name=="group"){
                        canvas.save()
                        canvas.translate(a["translateX"]?.toFloatOrNull() ?: 0f,a["translateY"]?.toFloatOrNull() ?: 0f)
                        canvas.rotate(a["rotation"]?.toFloatOrNull() ?: 0f,a["pivotX"]?.toFloatOrNull() ?: 0f,a["pivotY"]?.toFloatOrNull() ?: 0f)
                        canvas.scale(a["scaleX"]?.toFloatOrNull() ?: 1f,a["scaleY"]?.toFloatOrNull() ?: 1f)
                        element.children.forEach(::draw)
                        canvas.restore()
                    }
                }
                xml.children.forEach(::draw)
                result
            }
            return BitmapDrawable(context.resources,bitmap)
        }
        if(xml.name!="shape")return null
        return GradientDrawable().apply {
            if(xml.attrs["shape"]=="oval")shape=GradientDrawable.OVAL
            for(item in xml.children){
                val a=item.attrs
                when(item.name){
                    "solid"->color(a["color"])?.let {setColor(it)}
                    "corners"->cornerRadius=px(a["radius"]).coerceAtLeast(0).toFloat()
                    "stroke"->setStroke(px(a["width"]),color(a["color"]) ?: Color.TRANSPARENT)
                    "gradient"->{
                        val stops=listOfNotNull(color(a["startColor"]),color(a["centerColor"]),color(a["endColor"]))
                        if(stops.size>=2)colors=stops.toIntArray()
                        orientation=if(a["angle"]=="90")GradientDrawable.Orientation.BOTTOM_TOP else GradientDrawable.Orientation.LEFT_RIGHT
                    }
                    "size"->setSize(px(a["width"]),px(a["height"]))
                }
            }
        }
    }
    private fun gravity(value:String)=value.split('|').fold(0){result,part->
        result or when(part){
            "center"->Gravity.CENTER
            "center_horizontal"->Gravity.CENTER_HORIZONTAL
            "center_vertical"->Gravity.CENTER_VERTICAL
            "top"->Gravity.TOP
            "bottom"->Gravity.BOTTOM
            "start"->Gravity.START
            "end"->Gravity.END
            "left"->Gravity.LEFT
            "right"->Gravity.RIGHT
            else->0
        }
    }

    private fun constraints(a:Attrs,w:Int,h:Int)=ConstraintLayout.LayoutParams(w,h).apply {
        fun ref(rule:String)=id(a["layout_constraint"+rule+"Of"])
        startToStart=ref("Start_toStart");startToEnd=ref("Start_toEnd")
        endToEnd=ref("End_toEnd");endToStart=ref("End_toStart")
        leftToLeft=ref("Left_toLeft");leftToRight=ref("Left_toRight")
        rightToLeft=ref("Right_toLeft");rightToRight=ref("Right_toRight")
        topToTop=ref("Top_toTop");topToBottom=ref("Top_toBottom")
        bottomToBottom=ref("Bottom_toBottom");bottomToTop=ref("Bottom_toTop")
        baselineToBaseline=ref("Baseline_toBaseline")
        a["layout_constraintHorizontal_bias"]?.toFloatOrNull()?.let {horizontalBias=it.coerceIn(0f,1f)}
        a["layout_constraintVertical_bias"]?.toFloatOrNull()?.let {verticalBias=it.coerceIn(0f,1f)}
        dimensionRatio=a["layout_constraintDimensionRatio"]
    }

    private fun params(parent:ViewGroup,a:Attrs):ViewGroup.MarginLayoutParams {
        val w=size(a["layout_width"]);val h=size(a["layout_height"])
        val align=a["layout_gravity"]?.let(::gravity) ?: -1
        val layout=when(parent){
            is ConstraintLayout->constraints(a,w,h)
            is LinearLayout->LinearLayout.LayoutParams(w,h).apply {
                weight=a["layout_weight"]?.toFloatOrNull()?.takeIf {it.isFinite() && it>0} ?: 0f
                gravity=align
            }
            is RelativeLayout->RelativeLayout.LayoutParams(w,h).apply {
                if(a["layout_centerInParent"]=="true")addRule(RelativeLayout.CENTER_IN_PARENT)
                if(a["layout_centerHorizontal"]=="true")addRule(RelativeLayout.CENTER_HORIZONTAL)
                if(a["layout_centerVertical"]=="true")addRule(RelativeLayout.CENTER_VERTICAL)
                if(a["layout_alignParentBottom"]=="true")addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
                if(a["layout_alignParentEnd"]=="true")addRule(RelativeLayout.ALIGN_PARENT_END)
                a["layout_below"]?.let {addRule(RelativeLayout.BELOW,id(it))}
                a["layout_above"]?.let {addRule(RelativeLayout.ABOVE,id(it))}
                a["layout_toEndOf"]?.let {addRule(RelativeLayout.END_OF,id(it))}
                a["layout_toStartOf"]?.let {addRule(RelativeLayout.START_OF,id(it))}
            }
            else->FrameLayout.LayoutParams(w,h,align)
        }
        val def=px(a["layout_margin"])
        val x=px(a["layout_marginHorizontal"],def);val y=px(a["layout_marginVertical"],def)
        layout.setMargins(px(a["layout_marginLeft"],x),px(a["layout_marginTop"],y),px(a["layout_marginRight"],x),px(a["layout_marginBottom"],y))
        a["layout_marginStart"]?.let {layout.marginStart=px(it)}
        a["layout_marginEnd"]?.let {layout.marginEnd=px(it)}
        return layout
    }

    private fun build(node:LayoutNode):View {
        val a=node.attrs
        val view=when(node.type){
            "LinearLayout","LinearLayoutCompat"->LinearLayout(context)
            "TextInputLayout","AppBarLayout"->LinearLayout(context).apply {orientation=LinearLayout.VERTICAL}
            "FrameLayout","merge","CardView","MaterialCardView","CoordinatorLayout","FragmentContainerView","Toolbar","MaterialToolbar"->FrameLayout(context)
            "RelativeLayout"->RelativeLayout(context)
            "ConstraintLayout"->ConstraintLayout(context)
            "ScrollView","NestedScrollView"->ScrollView(context)
            "HorizontalScrollView"->HorizontalScrollView(context)
            "View"->View(context)
            "Space"->Space(context)
            "TextView","AppCompatTextView","MaterialTextView"->TextView(context)
            "Button","AppCompatButton","MaterialButton"->Button(context)
            "EditText","TextInputEditText"->EditText(context).apply {
                isFocusable=false
                isFocusableInTouchMode=false
                showSoftInputOnFocus=false
            }
            "CheckBox"->CheckBox(context)
            "Switch","SwitchCompat","SwitchMaterial"->Switch(context)
            "RadioButton"->RadioButton(context)
            "RadioGroup"->RadioGroup(context)
            "ProgressBar"->ProgressBar(context)
            "SeekBar"->SeekBar(context)
            "ImageView","AppCompatImageView"->ImageView(context)
            "ImageButton"->ImageButton(context)
            else->if(node.children.isNotEmpty())FrameLayout(context) else TextView(context).apply {
                gravity=Gravity.CENTER
                setPadding(px("10dp"),px("8dp"),px("10dp"),px("8dp"))
                setBackgroundColor(0x22777777)
                hint="⟨"+(a["previewClass"] ?: node.type).substringAfterLast('.')+"⟩"
            }
        }
        a["id"]?.let {view.id=id(it)}
        a["visibility"]?.let {view.visibility=when(it){"gone"->View.GONE;"invisible"->View.INVISIBLE;else->View.VISIBLE}}
        view.isEnabled=a["enabled"]!="false"
        a["contentDescription"]?.let {view.contentDescription=it}
        drawable(a["background"])?.let {view.background=it}
        color(a["background"] ?: a["cardBackgroundColor"])?.let {
            if("cardCornerRadius" in a)view.background=GradientDrawable().apply {setColor(it);cornerRadius=px(a["cardCornerRadius"]).toFloat()}
            else view.setBackgroundColor(it)
        }
        color(a["backgroundTint"])?.let {view.backgroundTintList=ColorStateList.valueOf(it)}
        a["minWidth"]?.let {view.minimumWidth=px(it)}
        a["minHeight"]?.let {view.minimumHeight=px(it)}
        a["elevation"]?.let {view.elevation=px(it).toFloat()}
        if(a.keys.any {it.startsWith("padding")}){
            val pad=px(a["padding"])
            val x=px(a["paddingHorizontal"],pad);val y=px(a["paddingVertical"],pad)
            view.setPaddingRelative(px(a["paddingStart"] ?: a["paddingLeft"],x),px(a["paddingTop"],y),
                px(a["paddingEnd"] ?: a["paddingRight"],x),px(a["paddingBottom"],y))
        }
        if(view is LinearLayout){
            a["orientation"]?.let {view.orientation=if(it=="vertical")LinearLayout.VERTICAL else LinearLayout.HORIZONTAL}
            a["gravity"]?.let {view.gravity=gravity(it)}
        }
        if(view is TextView){
            view.text=a["text"].orEmpty().take(16384)
            a["hint"]?.let {view.hint=it}
            a["textAllCaps"]?.let {view.isAllCaps=it=="true"}
            color(a["textColorHint"])?.let {view.setHintTextColor(it)}
            a["textSize"]?.let {view.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(it,view.textSize.toInt()).coerceIn(1,512).toFloat())}
            color(a["textColor"])?.let(view::setTextColor)
            a["textStyle"]?.let {
                view.setTypeface(view.typeface,when {
                    "bold" in it && "italic" in it -> Typeface.BOLD_ITALIC
                    "bold" in it -> Typeface.BOLD
                    "italic" in it -> Typeface.ITALIC
                    else -> Typeface.NORMAL
                })
            }
            a["gravity"]?.let {view.gravity=gravity(it)}
            a["maxLines"]?.toIntOrNull()?.let {view.maxLines=it.coerceIn(1,500)}
        }
        if(view is CompoundButton)view.isChecked=a["checked"]=="true"
        if(view is ImageView){
            drawable(a["src"] ?: a["srcCompat"])?.let {view.setImageDrawable(it)}
            color(a["tint"])?.let {view.imageTintList=ColorStateList.valueOf(it)}
        }
        if(view is ProgressBar)a["progress"]?.toIntOrNull()?.let {view.progress=it}
        if(view is ViewGroup){
            for(child in node.children)view.addView(build(child),params(view,child.attrs))
        }else require(node.children.isEmpty()){node.type+uiString(R.string.extra_layoutrenderer_children)}
        return view
    }

    fun render(root:LayoutNode,windowBackground:String):View=object:FrameLayout(context){
        // Some invalid layouts (e.g. RelativeLayout cycles) fail during measurement.
        override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
            try{super.onMeasure(widthMeasureSpec,heightMeasureSpec)}
            catch(e:RuntimeException){
                removeAllViewsInLayout()
                addViewInLayout(TextView(context).apply {text=uiString(R.string.extra_layoutrenderer_error)+e.message},0,LayoutParams(MATCH_PARENT,WRAP_CONTENT))
                super.onMeasure(widthMeasureSpec,heightMeasureSpec)
            }
        }
    }.apply {
        importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setBackgroundColor(color(windowBackground) ?: if(night)Color.BLACK else Color.WHITE)
        drawable(windowBackground)?.let {background=it}
        addView(build(root),params(this,root.attrs))
    }
}
