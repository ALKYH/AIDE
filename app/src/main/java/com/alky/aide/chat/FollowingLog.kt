package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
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

@Composable internal fun FollowingLog(value:String,modifier:Modifier=Modifier,followInitially:Boolean=true){
    val scroll=rememberScrollState()
    var follow by remember {mutableStateOf(followInitially)}
    LaunchedEffect(scroll){
        snapshotFlow {Triple(scroll.isScrollInProgress,scroll.value,scroll.maxValue)}.collect {(moving,position,max)->
            if(moving)follow=position>=max-2
        }
    }
    LaunchedEffect(value,scroll.maxValue){
        if(follow && !scroll.isScrollInProgress && scroll.maxValue!=Int.MAX_VALUE)scroll.scrollTo(scroll.maxValue)
    }
    Box(modifier.verticalScroll(scroll).padding(vertical=6.dp)){
        SelectionContainer {Text(value,style=MaterialTheme.typography.bodySmall,fontFamily=FontFamily.Monospace)}
    }
}
