package com.alky.aide

import kotlin.random.Random

internal const val trailCapacity=192
private const val lanes=trailCapacity
internal data class TokenStyle(val pitch:Int=5,val rate:Int=10,val opacity:Int=6,val tail:Int=12,
    val bitShare:Int=0){
    fun encode()="$pitch,$rate,$opacity,$tail,v2,$bitShare"
    companion object {
        val sizes=3..10
        val rates=5..25
        val opacitySteps=1..20
        val lengths=3..16
        val blend=0..10
        fun decode(value:String?):TokenStyle {
            val parts=value?.split(',') ?: return TokenStyle()
            val base=TokenStyle()
            fun part(index:Int,range:IntRange,default:Int)=parts.getOrNull(index)?.toIntOrNull()?.coerceIn(range) ?: default
            return TokenStyle(part(0,sizes,base.pitch),part(1,rates,base.rate),
                part(2,opacitySteps,base.opacity),part(3,lengths,base.tail),part(5,blend,base.bitShare))
        }
    }
}

private const val tailLimit=16

/** Two finite pools prevent a large upload from crowding out streamed replies. */
internal class TokenTrails(private val random:Random=Random.Default) {
    private class Trail {
        var column=0f
        var progress=2f
        var speed=0f
        var length=0
        var priority=0
        var cache:CacheSignal?=null
        var rank=0f
    }
    private val trails=Array(lanes*2){Trail()}
    private val next=IntArray(2)
    private var previous=0L
    var moving=false
        private set

    // Each token or bit gets one head while space permits. Carry partial
    // units through frame boundaries and coalesce only large bursts.
    private val remainder=intArrayOf(0,0)
    internal fun heads(direction:Int,units:Long):Int{
        if(units<=0)return 0
        val quarters=(units and 3L).toInt()+remainder[direction]
        remainder[direction]=quarters%4
        val count=units/4+quarters/4
        if(count<=48L)return count.toInt()
        val extra=kotlin.math.log2(count/48.0)
        return (48+(extra*12).toInt()).coerceAtMost(lanes)
    }
    private var phase=.5f
    private fun burst(direction:Int,units:Long,capacity:Int,cache:CacheSignal?=null){
        val base=direction*lanes
        val count=heads(direction,units).coerceAtMost(capacity)
        if(count==0)return
        repeat(count){index->
            // Keep visible tails alive even if deltas arrive faster than frames.
            val first=next[direction]
            var i=first
            while(trails[base+i].progress<1.2f){
                i=(i+1)%lanes
                if(i==first)return
            }
            next[direction]=(i+1)%lanes
            val trail=trails[base+i]
            // Stratify over the actual visible heads, including coalesced bit
            // bursts. The column is random but each trail keeps one stable rank.
            if(direction==0){
                trail.cache=cache
                trail.rank=(index+phase)/count
            }
            trail.column=random.nextFloat()
            trail.progress=random.nextFloat()*.24f
            trail.speed=.90f+random.nextFloat()*.76f
            trail.length=random.nextInt(5,tailLimit+1)
            // A stable lottery for the entire trail avoids flicker at crossings.
            trail.priority=random.nextInt(1,1 shl 26) shl 3
            moving=true
        }
        // Rotate the sampling point so isolated single heads also converge.
        if(direction==0)phase=(phase+.618034f)%1f
    }

    fun advance(now:Long,batch:TokenInbox.Batch,rate:Int=10){
        var freeUp=lanes
        var freeDown=lanes
        if(moving){
            val elapsed=(now-previous)*1e-9f*(rate/10f)
            moving=false
            for(i in trails.indices){
                val trail=trails[i]
                if(trail.progress>=1.2f)continue
                trail.progress+=elapsed*trail.speed
                if(trail.progress<1.2f){
                    moving=true
                    if(i<lanes)freeUp-- else freeDown--
                }
            }
        }
        previous=now
        burst(0,batch.up,freeUp,batch.cache)
        burst(1,batch.down,freeDown)
    }

    fun render(pixels:TokenPixels,tail:Int=12){
        for(i in trails.indices){
            val trail=trails[i]
            if(trail.progress>=1.2f)continue
            val direction=if(i<lanes)0 else 1
            val highlight=direction==0 && trail.rank<(trail.cache?.miss ?: 0f)
            val x=(trail.column*pixels.columns).toInt()
            val head=(trail.progress*pixels.rows).toInt()
            val length=(trail.length*tail/tailLimit).coerceIn(2,tailLimit)
            for(t in 0 until length){
                val row=head-t
                if(row !in 0 until pixels.rows)continue
                val y=if(direction==0)pixels.rows-1-row else row
                val band=if(t==0)0 else if(t*3<length)1 else 2
                // Two spare band codes cover the stronger head and
                // body. The brighter tail reuses the normal input body.
                val shade=if(!highlight)direction*3+band else if(band==2)1 else 6+band
                pixels.offer(x+y*pixels.columns,trail.priority,shade)
            }
        }
        pixels.finish()
    }
}

/** Eight point batches (six regular, two highlighted), no per-pixel objects.
 * Resolve overlaps before drawing so two streams never mix into a third hue. */
internal class TokenPixels(val columns:Int,val rows:Int,private val step:Int) {
    private val winners=IntArray(columns*rows)
    private val touched=IntArray(lanes*2*tailLimit)
    private var count=0
    val points=Array(8){FloatArray(touched.size*2)}
    val sizes=IntArray(points.size)

    fun offer(cell:Int,priority:Int,band:Int){
        if(winners[cell]==0)touched[count++]=cell
        if(priority>winners[cell])winners[cell]=priority or band
    }

    fun finish(){
        sizes.fill(0)
        for(i in 0 until count){
            val cell=touched[i]
            val b=winners[cell] and 7
            val offset=sizes[b]
            points[b][offset]=(cell%columns+.5f)*step
            points[b][offset+1]=(cell/columns+.5f)*step
            sizes[b]=offset+2
            winners[cell]=0
        }
        count=0
    }
}
