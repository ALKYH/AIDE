package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

fun gitLetter(status:String)=when(status){
    "未跟踪"->"U";"新增"->"A";"修改"->"M";"删除"->"D";"重命名"->"R";"复制"->"C"
    "冲突"->"!";"已忽略"->"I";"已跟踪"->"=";else->"?"
}

@Composable
fun CommitLanes(node: GitNode, lanes: Int, scroll: ScrollState, colors: List<Color>, surface: Color) {
    val lane = node.before.indexOf(node.id)
    Box(Modifier.width((16+lanes.coerceAtMost(6)*12).dp).horizontalScroll(scroll)){
        Canvas(Modifier.width((16+lanes*12).dp).fillMaxHeight()){
            fun x(i:Int)=(12+i*12).dp.toPx()
            val mid=size.height/2
            fun edge(i:Int,j:Int,from:Float,to:Float){
                val c=(from+to)/2
                val path=Path().apply {moveTo(x(i),from);cubicTo(x(i),c,x(j),c,x(j),to)}
                drawPath(path,colors[j%colors.size],style=Stroke(2.dp.toPx()))
            }
            node.before.forEachIndexed {i,id->
                val j=node.after.indexOf(id)
                if(id==node.id){if(node.hasChild)edge(i,i,0f,mid)} else if(j>=0)edge(i,j,0f,size.height)
            }
            node.parents.forEach {p->val j=node.after.indexOf(p);if(j>=0)edge(lane,j,mid,size.height)}
            drawCircle(colors[lane%colors.size],5.dp.toPx(),Offset(x(lane),mid))
            if(node.parents.size>1)drawCircle(surface,2.5.dp.toPx(),Offset(x(lane),mid))
        }
    }
}
