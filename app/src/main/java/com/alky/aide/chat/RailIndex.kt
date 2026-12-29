package com.alky.aide

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min

/**
 * LazyColumn only measures visible items. Keep measurements by message offset,
 * and use a cheap, width-aware line estimate until an item enters the viewport.
 * The cache lives for one thread, column width, font scale and tool visibility.
 */
internal class RailHeights(private val width:Float,private val density:Float,
    private val fontScale:Float,private val showTools:Boolean) {
    private data class Sample(val body:String,val role:String,val height:Float)
    private val heights=HashMap<Int,Sample>()

    private var indexed:RailIndex?=null

    fun observe(rows:List<ConversationRow>,layout:LazyListLayoutInfo){
        if(layout.totalItemsCount!=rows.size)return
        for(item in layout.visibleItemsInfo){
            val row=rows.getOrNull(item.index) ?: continue
            if(item.key==row.offset)measure(row,item.size)
        }
    }

    fun measure(row:ConversationRow,pixels:Int){
        val old=heights[row.offset]
        val value=pixels.toFloat()
        if(old?.height==value && old.body===row.body && old.role==row.role)return
        heights[row.offset]=Sample(row.body,row.role,value)
        indexed=null
    }

    // Single owner: the collector waits for construction before it samples
    // another layout. Only the immutable index escapes to draw/input code.
    suspend fun index(rows:List<ConversationRow>):RailIndex {
        indexed?.takeIf {it.rows===rows}?.let {return it}
        val next=if(rows.size<256)RailIndex(rows,::height) else withContext(Dispatchers.Default){
            var scanned=0
            RailIndex(rows){row->
                if(scanned++%128==0)ensureActive()
                height(row)
            }
        }
        indexed=next
        return next
    }

    fun height(row:ConversationRow):Float {
        val known=heights[row.offset]
        if(known!=null && known.role==row.role && known.body===row.body)return known.height
        val user=row.role=="你"
        val estimate=if(row.role=="工具"){
            if(showTools)53f else 0f
        }else{
            val columns=((width-(if(user)64 else 0))/(14f*fontScale)).coerceAtLeast(5f)
            var lines=1
            var cells=0f
            // Bound work even for very long logs. The measured size replaces
            // this estimate on first layout, including tables and images.
            val sample=min(768,row.body.length)
            for(i in 0 until sample){
                val char=row.body[i]
                if(char=='\n'){lines++;cells=0f}
                else {
                    cells+=if(char.code>255)1f else .54f
                    if(cells>columns){lines++;cells=1f}
                }
            }
            val extra=ceil((row.body.length-sample)*.72f/columns)
            (if(user)43f else 66f)+(lines+extra)*22f*fontScale
        }*density
        heights[row.offset]=Sample(row.body,row.role,estimate)
        return estimate
    }
}

/** An immutable position map shared by the dots, heat bars and seek targets.
 * It remains fixed during a gesture so measuring a distant answer cannot move
 * the target under the user's finger. Every position is a document fraction. */
internal class RailIndex(val rows:List<ConversationRow>,height:(ConversationRow)->Float={1f}) {
    val anchors=buildList { rows.forEachIndexed {i,row->if(row.role=="你")add(i)} }
    val count get()=anchors.size
    private val starts=FloatArray(rows.size+1)
    val documentHeight:Float
    init {
        var sum=0.0
        for(i in rows.indices){
            sum+=height(rows[i]).coerceAtLeast(0f)
            starts[i+1]=sum.toFloat()
        }
        val total=sum.coerceAtLeast(1.0)
        documentHeight=total.toFloat()
        for(i in starts.indices)starts[i]=(starts[i]/total).toFloat()
    }
    private val points=FloatArray(count){starts[anchors[it]]}
    fun point(turn:Int)=points[turn]
    fun rowHeight(row:Int)=(starts[row+1]-starts[row])*documentHeight
    fun turn(position:Float):Int {
        val found=points.binarySearch(position)
        return if(found>=0)found else (-found-2).coerceAtLeast(0)
    }
    // An unmarked span belongs to the scroll range, but is not a turn selection.
    fun hit(position:Float,radius:Float):Int? {
        if(count==0)return null
        val i=turn(position)
        val nearest=if(i+1<count && abs(point(i+1)-position)<abs(point(i)-position))i+1 else i
        return nearest.takeIf {abs(point(it)-position)<=radius}
    }
    fun snap(position:Float,radius:Float):Float {
        if(position<=0f || position>=1f)return position
        val i=turn(position)
        val before=point(i)
        val after=points.getOrElse(i+1){1f}
        val nearest=if(abs(position-before)<abs(after-position))before else after
        return if(abs(position-nearest)<=min(radius,(after-before)*.35f))nearest else position
    }
    fun target(position:Float):Float {
        if(position>=1f)return rows.size.toFloat()
        // Upper bound skips zero-height rows belonging to hidden tools.
        var lo=0
        var hi=rows.size
        while(lo<hi){
            val mid=(lo+hi) ushr 1
            if(starts[mid+1]<=position)lo=mid+1 else hi=mid
        }
        if(lo==rows.size)return lo.toFloat()
        val span=starts[lo+1]-starts[lo]
        return lo+(if(span<=0f)0f else ((position-starts[lo])/span).coerceIn(0f,1f))
    }
    fun fraction(index:Int,offset:Float):Float {
        val i=index.coerceIn(0,rows.lastIndex)
        return starts[i]+(starts[i+1]-starts[i])*offset
    }
    fun progress(list:LazyListState):Float {
        if(!list.canScrollForward)return 1f
        if(!list.canScrollBackward)return 0f
        val first=list.layoutInfo.visibleItemsInfo.firstOrNull() ?: return 0f
        return fraction(first.index,(-first.offset.toFloat()/first.size.coerceAtLeast(1)).coerceIn(0f,1f)).coerceIn(0f,1f)
    }
    fun visible(list:LazyListState):ClosedFloatingPointRange<Float> {
        val info=list.layoutInfo
        val bottom=info.viewportEndOffset-info.afterContentPadding
        val first=info.visibleItemsInfo.firstOrNull {it.size>0} ?: return 0f..1f
        val last=info.visibleItemsInfo.lastOrNull {it.offset<bottom && it.size>0} ?: first
        val top=if(list.canScrollBackward)fraction(first.index,(-first.offset.toFloat()/first.size).coerceIn(0f,1f)) else 0f
        val end=if(list.canScrollForward)fraction(last.index,((bottom-last.offset).toFloat()/last.size).coerceIn(0f,1f)) else 1f
        return top..end.coerceAtLeast(top)
    }
    fun title(i:Int)=rows[anchors[i]].body.take(88).replace('\n',' ').trim()
}

// Merge only neighbours that would physically overlap. Leave all other gaps intact.
internal data class RailBand(val first:Int,val limit:Int,val at:Float)
internal fun RailIndex.bands(spacing:Float):List<RailBand> = buildList {
    var first=0
    while(first<count){
        val at=point(first)
        var end=first+1
        while(end<count && point(end)-at<spacing)end++
        add(RailBand(first,end,at))
        first=end
    }
}
