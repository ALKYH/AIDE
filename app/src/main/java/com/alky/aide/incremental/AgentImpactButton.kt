package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class BrowserSegments(val count:Int,val detail:String,val reselect:()->Unit)

@Composable internal fun DeviceBrowserSwitch(journal:DeviceJournal,thread:String,liveTurn:String?,revision:Int,
    viewing:Boolean,modifier:Modifier,show:()->Unit,change:(Boolean)->Unit){
    var count by remember(journal,thread,liveTurn){mutableIntStateOf(0)}
    LaunchedEffect(journal,thread,liveTurn,revision){
        count=try {
            withContext(Dispatchers.IO){
                journal.agentEvents(thread,liveTurn).asSequence().filterNot {it.undone}
                    .map {it.path}.distinct().count()
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){0} // the tracking page presents the storage error
    }
    val summary=uiString(if(liveTurn!=null)R.string.work_this_turn else R.string.work_latest_assistant_edits)
    WorkspaceModeControl(viewing,true,change,modifier.width(114.dp),together=false,
        browser=BrowserSegments(count,"$summary · $count"+uiString(R.string.work_files),show))
}
