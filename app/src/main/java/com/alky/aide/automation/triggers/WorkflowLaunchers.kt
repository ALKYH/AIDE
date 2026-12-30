package com.alky.aide

import android.app.PendingIntent
import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

// Pending intents only display a workflow; a launcher, tile, or stale shortcut
// can never skip the Run button, execute a command, or grant a permission.
internal object WorkflowLaunchers {
    private fun settings(context:Context)=context.getSharedPreferences("workflow.launchers",Context.MODE_PRIVATE)
    private fun target(context:Context,kind:String)=settings(context).getString(kind,null)
    private fun resolve(context:Context,kind:String):SavedFlow? {
        val key=target(context,kind) ?: return null
        val project=key.substringBefore('/')
        val id=key.substringAfter('/',"")
        if(!validFlowKey(project,id))return null
        return runCatching {FlowShelf(context,project).get(id)}.getOrNull()
    }

    fun open(context:Context,kind:String)=Intent(context,Studio::class.java).apply {
        flags=Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        if(resolve(context,kind)!=null){
            action=quickFlowAction
            putExtra("workflow",target(context,kind))
        }
    }
    fun current(context:Context,kind:String)=resolve(context,kind)?.spec?.name ?: uiString(R.string.work_not_set)
    fun pending(context:Context,kind:String)=PendingIntent.getActivity(context,
        if(kind=="widget")103 else 104,open(context,kind),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun updateWidget(context:Context){
        val manager=AppWidgetManager.getInstance(context)
        val ids=manager.getAppWidgetIds(ComponentName(context,WorkflowWidget::class.java))
        if(ids.isEmpty())return
        val flow=resolve(context,"widget")
        val details=when(flow?.report?.state){
            "failed" -> uiString(R.string.work_launcher_failed)
            "success" -> uiString(R.string.work_completed)
            "stopped" -> uiString(R.string.work_stopped_state)
            "interrupted" -> uiString(R.string.work_view_run_status)
            else -> flow?.schedule?.displayLabel() ?: uiString(R.string.work_choose_a_workflow_in_the_menu)
        }
        manager.updateAppWidget(ids,RemoteViews(context.packageName,R.layout.aide_workflow_widget).apply {
            setTextViewText(R.id.workflow_title,flow?.spec?.name ?: uiString(R.string.work_aide_workflow))
            setTextViewText(R.id.workflow_state,details)
            setOnClickPendingIntent(R.id.workflow_root,pending(context,"widget"))
        })
    }
    fun changed(context:Context,project:String,id:String){
        if(target(context,"widget")=="$project/$id"){
            val app=context.applicationContext
            FlowTriggers.submit {updateWidget(app)}
        }
    }
    fun widget(context:Context,key:String):String {
        settings(context).edit().putString("widget",key).apply()
        val manager=AppWidgetManager.getInstance(context)
        val component=ComponentName(context,WorkflowWidget::class.java)
        if(manager.getAppWidgetIds(component).isNotEmpty()){
            updateWidget(context)
            return uiString(R.string.work_widget_updated)
        }
        return if(manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(component,null,null))
            uiString(R.string.work_confirm_on_the_home_screen) else uiString(R.string.work_add_aide_workflow_from_widgets)
    }
    fun tile(context:Context,key:String):String {
        settings(context).edit().putString("tile",key).apply()
        val component=ComponentName(context,WorkflowTile::class.java)
        if(Build.VERSION.SDK_INT>=33){
            context.getSystemService(StatusBarManager::class.java).requestAddTileService(component,uiString(R.string.work_aide_workflow),
                Icon.createWithResource(context,R.drawable.ic_turn),context.mainExecutor){result->
                val hint=when(result){
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> uiString(R.string.work_tile_added)
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> uiString(R.string.work_tile_updated)
                    else -> uiString(R.string.work_add_the_tile_from_quick_settings)
                }
                Toast.makeText(context,hint,Toast.LENGTH_SHORT).show()
            }
            return ""
        }
        return uiString(R.string.work_add_aide_workflow_in_quick_settings)
    }
}

class WorkflowWidget:AppWidgetProvider(){
    override fun onUpdate(context:Context,manager:AppWidgetManager,ids:IntArray){
        WorkflowLaunchers.updateWidget(context)
    }
}

class WorkflowTile:TileService(){
    override fun onStartListening(){
        super.onStartListening()
        qsTile?.apply {
            state=Tile.STATE_INACTIVE
            label=uiString(R.string.work_aide_workflow)
            subtitle=WorkflowLaunchers.current(this@WorkflowTile,"tile")
            updateTile()
        }
    }
    @Suppress("DEPRECATION")
    override fun onClick(){
        super.onClick()
        if(Build.VERSION.SDK_INT>=34)startActivityAndCollapse(WorkflowLaunchers.pending(this,"tile"))
        else startActivityAndCollapse(WorkflowLaunchers.open(this,"tile"))
    }
}

@Composable internal fun FlowLauncherDialog(project:String,flow:SavedFlow,close:()->Unit){
    val context=LocalContext.current
    val key=project+"/"+flow.id
    fun action(block:()->String){
        val detail=runCatching {FlowDsl.validate(flow.spec);block()}.getOrElse {it.localizedMessage?.let(::workError) ?: uiString(R.string.work_launcher_unavailable)}
        if(detail.isNotBlank())Toast.makeText(context,detail,Toast.LENGTH_LONG).show()
        close()
    }
    WorkspaceDialog(close,uiString(R.string.work_add_shortcut),text={
        Column(Modifier.verticalScroll(rememberScrollState())){
            Text(uiString(R.string.work_open)+flow.spec.name+uiString(R.string.work_and_tap_run_the_widget_and),style=workspaceBody())
            SettingsAction(uiString(R.string.work_home_screen_shortcut),uiString(R.string.work_add_separate_icons_for_multiple_workflows)){
                action{pinFlow(context,project,flow);""}
            }
            SettingsAction(uiString(R.string.work_home_screen_widget),uiString(R.string.work_current_prefix)+WorkflowLaunchers.current(context,"widget")){
                action{WorkflowLaunchers.widget(context,key)}
            }
            SettingsAction(uiString(R.string.work_quick_settings_tile),uiString(R.string.work_current_prefix)+WorkflowLaunchers.current(context,"tile")){
                action{WorkflowLaunchers.tile(context,key)}
            }
        }
    },confirmButton={WorkbenchButton(close){Text(uiString(R.string.work_close))}})
}
