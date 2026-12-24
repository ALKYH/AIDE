package com.alky.aide

import kotlin.random.Random

private const val lanes=48
internal data class TokenStyle(val pitch:Int=5,val rate:Int=10,val opacity:Int=6,val tail:Int=12,
    val gain:Int=4,val bitShare:Int=0){
    fun encode()="$pitch,$rate,$opacity,$tail,$gain,$bitShare"
    companion object {
        val sizes=3..10
        val rates=5..25
        val opacitySteps=1..20
        val lengths=3..16
        val gains=1..16
        val blend=0..10
        fun decode(value:String?):TokenStyle {
            val parts=value?.split(',') ?: return TokenStyle()
            val base=TokenStyle()
            fun part(index:Int,range:IntRange,default:Int)=parts.getOrNull(index)?.toIntOrNull()?.coerceIn(range) ?: default
            return TokenStyle(part(0,sizes,base.pitch),part(1,rates,base.rate),
                part(2,opacitySteps,base.opacity),part(3,lengths,base.tail),part(4,gains,base.gain),part(5,blend,base.bitShare))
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
    }
    private val trails=Array(lanes*2){Trail()}
    private val next=IntArray(2)
    private var previous=0L
    var moving=false
        private set

    private val remainder=intArrayOf(3,3)
    private fun burst(direction:Int,units:Long,gain:Int){
        if(units<=0)return
        // Logarithmic density with a hard visual cap, independent of context size.
        val power=(63-units.countLeadingZeroBits()-2).coerceIn(0,12)
        val base=direction*lanes
        // Carry fractional trails between bursts for multipliers below 1×.
        val scaled=(1+power*power/4)*gain+remainder[direction]
        remainder[direction]=scaled%4
        repeat(minOf(lanes,scaled/4)){
            // Keep visible tails alive even if deltas arrive faster than frames.
            val first=next[direction]
            var i=first
            while(trails[base+i].progress<1.2f){
                i=(i+1)%lanes
                if(i==first)return
            }
            next[direction]=(i+1)%lanes
            val trail=trails[base+i]
            trail.column=random.nextFloat()
            trail.progress=random.nextFloat()*.24f
            trail.speed=.90f+random.nextFloat()*.76f
            trail.length=random.nextInt(5,tailLimit+1)
            // A stable lottery for the entire trail avoids flicker at crossings.
            trail.priority=random.nextInt(1,1 shl 26) shl 3
            moving=true
        }
    }

    fun advance(now:Long,batch:TokenInbox.Batch,rate:Int=10,gain:Int=4){
        if(moving){
            val elapsed=(now-previous)*1e-9f*(rate/10f)
            moving=false
            for(trail in trails){
                if(trail.progress>=1.2f)continue
                trail.progress+=elapsed*trail.speed
                if(trail.progress<1.2f)moving=true
            }
        }
        previous=now
        burst(0,batch.up,gain)
        burst(1,batch.down,gain)
    }

    fun render(pixels:TokenPixels,tail:Int=12){
        for(i in trails.indices){
            val trail=trails[i]
            if(trail.progress>=1.2f)continue
            val direction=if(i<lanes)0 else 1
            val x=(trail.column*pixels.columns).toInt()
            val head=(trail.progress*pixels.rows).toInt()
            val length=(trail.length*tail/tailLimit).coerceIn(2,tailLimit)
            for(t in 0 until length){
                val row=head-t
                if(row !in 0 until pixels.rows)continue
                val y=if(direction==0)pixels.rows-1-row else row
                val band=if(t==0)0 else if(t*3<length)1 else 2
                pixels.offer(x+y*pixels.columns,trail.priority,direction*3+band)
            }
        }
        pixels.finish()
    }
}

/** Six point batches (two hues × three opacities), no per-pixel objects.
 * Resolve overlaps before drawing so two streams never mix into a third hue. */
internal class TokenPixels(val columns:Int,val rows:Int,private val step:Int) {
    private val winners=IntArray(columns*rows)
    private val touched=IntArray(lanes*2*tailLimit)
    private var count=0
    val points=Array(6){FloatArray(touched.size*2)}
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
