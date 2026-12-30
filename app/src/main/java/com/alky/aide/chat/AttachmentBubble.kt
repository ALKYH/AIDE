package com.alky.aide

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class AttachmentKind(val icon:String,val label:String)

private fun attachmentKind(mime:String,name:String)=when{
    mime=="folder"->AttachmentKind("files",uiString(R.string.chat_attach_folder))
    mime=="project"->AttachmentKind("file",uiString(R.string.chat_attach_workspace))
    mime=="selection"->AttachmentKind("code",uiString(R.string.chat_selection))
    mime=="application/pdf"->AttachmentKind("file","PDF")
    mime.startsWith("image/")->AttachmentKind("picture",uiString(R.string.chat_image))
    mime.startsWith("text/")->AttachmentKind("file",uiString(R.string.chat_plain))
    else->AttachmentKind("file",name.substringAfterLast('.',"").takeIf {it.length in 1..6 && it.all(Char::isLetterOrDigit)}
        ?.uppercase() ?: uiString(R.string.chat_file))
}

@Composable private fun AttachmentMark(icon:String,size:Dp,preview:Bitmap?=null){
    val ink=MiuixTheme.colorScheme.primary
    Box(Modifier.size(size).clip(RoundedCornerShape(size*.32f)).background(ink.copy(alpha=.105f)),
        contentAlignment=Alignment.Center){
        if(preview==null)Glyph(icon,if(size>32.dp)20 else 17,tint=ink)
        else Image(preview.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
    }
}

private data class DraftAttachment(val key:String,val title:String,val kind:AttachmentKind,val removeLabel:String,
    val remove:()->Unit)

@Composable internal fun ChatAttachments(c:ChatControls){
    val colors=MiuixTheme.colorScheme
    PanelExpansion(c.preparingFiles){
        Text(uiString(R.string.chat_attachment_loading),Modifier.padding(horizontal=8.dp,vertical=3.dp),
            style=chatLabel(),color=colors.onSurfaceVariantSummary)
    }
    // Never read documents or decode draft media before attachment review.
    val files=buildList {
        c.folder?.let {folder->
            add(DraftAttachment("folder",folder.name,attachmentKind("folder",folder.name),
                uiString(R.string.chat_remove_folder, folder.name),c.removeFolder))
        }
        c.deviceFiles.forEachIndexed {index,entry->
            val occurrence=c.deviceFiles.take(index).count {it.uri==entry.uri}
            add(DraftAttachment("device:$occurrence:"+entry.uri,entry.name,attachmentKind(entry.mime,entry.name),
                uiString(R.string.chat_remove_device, entry.name)){c.removeDevice(entry)})
        }
        c.attachments.forEach {entry->
            val name=entry.path.substringAfterLast('/')
            val kind=if(entry.label==entry.path)attachmentKind("project",name)
                else AttachmentKind("code",uiString(R.string.chat_selection_range, entry.label.removePrefix(entry.path)))
            add(DraftAttachment("path:"+entry.path,name,kind,uiString(R.string.chat_remove_attachment, entry.label)){c.remove(entry)})
        }
    }
    ChatSlot(files.takeIf {it.isNotEmpty()}){items->
        val state=rememberLazyListState()
        val keys=items.map {it.key}
        var previous by remember {mutableStateOf(keys)}
        LaunchedEffect(keys){
            val before=previous
            previous=keys
            val added=keys.indexOfLast {it !in before}
            if(added>=0)state.animateScrollToItem(added)
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical=2.dp)){
            val width=(maxWidth-if(items.size>1)26.dp else 0.dp).coerceIn(132.dp,258.dp)
            LazyRow(Modifier.fillMaxWidth().semantics {contentDescription=uiString(R.string.chat_attach_added)},
                state,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                items(items,key={it.key}){entry->
                    Box(Modifier.animateItem().widthIn(max=width)){
                        ChatChip(entry.kind.icon,entry.title,entry.removeLabel,entry.kind.label,entry.remove)
                    }
                }
            }
        }
    }
}

@Composable internal fun ChatChip(icon:String,label:String,removeLabel:String,detail:String="",remove:()->Unit){
    val colors=MiuixTheme.colorScheme
    val touch=LocalTouch.current
    val glass=LocalDisplay.current.style==VisualStyle.GLASS
    val fill=lerp(colors.surfaceContainer,colors.primary,if(glass).082f else .065f)
    Row(Modifier.widthIn(max=258.dp).animateContentSize(panelSpring())
        .background(fill.copy(alpha=if(glass).84f else 1f),RoundedCornerShape(17.dp))
        .padding(start=8.dp),verticalAlignment=Alignment.CenterVertically){
        AttachmentMark(icon,30.dp)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f,fill=false).padding(vertical=5.dp)){
            Text(label,maxLines=1,overflow=TextOverflow.MiddleEllipsis,
                style=chatBody().copy(fontSize=13.sp,lineHeight=18.sp,fontWeight=FontWeight.SemiBold),color=colors.onSurface)
            if(detail.isNotBlank())Text(detail,maxLines=1,overflow=TextOverflow.Ellipsis,
                style=chatLabel().copy(fontSize=11.sp,lineHeight=15.sp),color=colors.onSurfaceVariantSummary)
        }
        IconButton({touch?.play(TouchCue.Close);remove()},modifier=Modifier.semantics {contentDescription=removeLabel},
            minWidth=44.dp,minHeight=48.dp){
            Box(Modifier.size(21.dp).background(colors.onSurface.copy(alpha=.075f),CircleShape),contentAlignment=Alignment.Center){
                Glyph("close",13,tint=colors.onSurface)
            }
        }
    }
}

private val thumbnailName=Regex("[a-f0-9-]{36}[.]jpg")

@Composable internal fun AttachmentCard(file:SentFile){
    val context=LocalContext.current
    val touch=LocalTouch.current
    val colors=MiuixTheme.colorScheme
    val kind=remember(file.kind,file.name){attachmentKind(file.kind,file.name)}
    val thumbnail=if(!thumbnailName.matches(file.preview))null else key(file.preview){
        val image by produceState<Bitmap?>(null,file.preview){
            value=withContext(Dispatchers.IO){
                val source=File(thumbnailDir(context),file.preview)
                if(source.isFile)BitmapFactory.decodeFile(source.path) else null
            }
        }
        image
    }
    var expanded by remember(file){mutableStateOf(false)}
    var truncated by remember(file){mutableStateOf(false)}
    val canExpand=file.bytes>=0 || truncated || expanded
    val details=remember(file,context){
        if(file.bytes<0)kind.label else kind.label+" · "+Formatter.formatShortFileSize(context,file.bytes)
    }
    val angle=animateFloatAsState(if(expanded)180f else 0f,panelSpring(),label="附件详情")
    val action=if(!canExpand)Modifier else Modifier.clickable(role=Role.Button,
        onClickLabel=if(expanded)uiString(R.string.chat_attach_close) else uiString(R.string.chat_attach_open)){
        expanded=!expanded
        touch?.play(if(expanded)TouchCue.Open else TouchCue.Close)
    }.semantics {stateDescription=if(expanded)uiString(R.string.chat_expanded) else uiString(R.string.chat_collapsed)}
    Column(Modifier.widthIn(max=276.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .background(lerp(colors.surfaceContainer,colors.primary,.035f).copy(alpha=.92f))
        .then(action).padding(horizontal=11.dp,vertical=9.dp)){
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            AttachmentMark(kind.icon,36.dp,thumbnail)
            Column(Modifier.weight(1f).animateContentSize(panelSpring())){
                Text(file.name,style=chatBody().copy(fontWeight=FontWeight.SemiBold,lineHeight=20.sp),
                    color=colors.onSurface,maxLines=if(expanded)Int.MAX_VALUE else 1,
                    overflow=if(expanded)TextOverflow.Clip else TextOverflow.MiddleEllipsis,
                    onTextLayout={if(!expanded)truncated=it.lineCount>0 && it.isLineEllipsized(0)})
                Text(details,style=chatLabel(),color=colors.onSurfaceVariantSummary)
            }
            if(canExpand)Box(Modifier.graphicsLayer {rotationZ=angle.value}){
                Glyph("down",15,tint=colors.onSurfaceVariantSummary)
            }
        }
        PanelExpansion(expanded && file.bytes>=0){
            Column(Modifier.fillMaxWidth().padding(top=9.dp)){
                if(thumbnail!=null)Image(thumbnail.asImageBitmap(),uiString(R.string.chat_preview_image, file.name),
                    Modifier.fillMaxWidth().heightIn(max=205.dp).clip(RoundedCornerShape(11.dp)),contentScale=ContentScale.Fit)
                else Text(file.kind+" · "+file.bytes+" B",style=chatLabel(),color=colors.onSurfaceVariantSummary)
            }
        }
    }
}
