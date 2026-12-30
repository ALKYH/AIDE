package com.alky.aide

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Collapse a bulk publication into one invalidation without retaining file payloads. */
@OptIn(FlowPreview::class)
@Composable internal fun ObserveManagedFiles(
    ws:Workspace,log:DeviceJournal?,selection:()->String,refresh:()->Unit,
    available:()->Boolean,replace:(String,String?)->Unit
){
    val current by rememberUpdatedState(selection)
    val invalidate by rememberUpdatedState(refresh)
    val writable by rememberUpdatedState(available)
    val display by rememberUpdatedState(replace)
    LaunchedEffect(ws,log){
        var affected=""
        Workspaces.watch(ws.projectId)
            .filter {it.origin!=null}
            .onEach {event->if(event.path==current())affected=event.path}
            .debounce(120)
            .collect {
                invalidate()
                val path=affected
                affected=""
                if(path.isBlank() || path!=current() || !writable())return@collect
                val result=try{
                    withContext(Dispatchers.IO){
                        if(log!=null)log.files.read(path)?.deviceText()
                        else if(ws.file(path).exists())ws.readSource(path) else null
                    }
                }catch(e:CancellationException){throw e}
                catch(_:Exception){return@collect}
                // Skip revoked, non-text or unreadable paths. Only verified absence closes a tab.
                if(path==current() && writable())display(path,result)
            }
    }
}
