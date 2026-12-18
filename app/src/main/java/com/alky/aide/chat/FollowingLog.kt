package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.RandomAccessFile

internal fun readLogTail(file:File,limit:Int):String {
    if(!file.isFile)return ""
    return RandomAccessFile(file,"r").use {reader->
        val length=reader.length()
        val count=minOf(length,limit.toLong()).toInt()
        reader.seek(length-count)
        val bytes=ByteArray(count)
        reader.readFully(bytes)
        var start=0
        if(length>count)while(start<count && bytes[start].toInt() and 0xc0==0x80)start++
        String(bytes,start,count-start,Charsets.UTF_8).trimEnd()
    }
}

@Composable internal fun FollowingLog(value:String,modifier:Modifier=Modifier,followInitially:Boolean=true,padding:Dp=6.dp){
    val scroll=rememberScrollState()
    var follow by remember {mutableStateOf(followInitially)}
    val dragging by scroll.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(scroll){
        var manual=false
        snapshotFlow {Triple(dragging,scroll.isScrollInProgress,scroll.canScrollForward)}.collect {(drag,moving,canAdvance)->
            if(drag)manual=true
            if(manual){
                follow=!canAdvance
                if(!moving && !drag)manual=false
            }
        }
    }
    LaunchedEffect(scroll){
        snapshotFlow {if(follow && !dragging && !scroll.isScrollInProgress)scroll.maxValue else null}.collect {max->
            if(max!=null && max!=Int.MAX_VALUE && scroll.value!=max)scroll.scrollTo(max)
        }
    }
    Box(modifier.verticalScroll(scroll).padding(vertical=padding)){
        SelectionContainer {Text(value,style=MaterialTheme.typography.bodySmall,fontFamily=FontFamily.Monospace)}
    }
}
