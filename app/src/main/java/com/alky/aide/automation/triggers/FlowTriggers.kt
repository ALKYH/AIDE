package com.alky.aide

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.util.Log
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.UUID
import kotlinx.coroutines.*

internal const val triggerAction="com.alky.aide.TRIGGER_WORKFLOW"

// This queue carries IDs, never conversation contents. Do not emit a second event
// when a workflow's assistant produces a turn of its own.
internal object FlowTriggers {
    private val workers=CoroutineScope(SupervisorJob()+Dispatchers.IO.limitedParallelism(2))
    fun submit(action:()->Unit)=workers.launch {
        try {action()}catch(e:Exception){Log.w("AideFlowSignal","Could not deliver an event",e)}
    }

    fun conversation(context:Context,project:String,thread:String,turn:String,signal:String){
        if(signal !in chatTriggers || turn.isBlank())return
        val app=context.applicationContext
        submit {FlowAlarms.signal(app,"chat",signal,turn,project,thread)}
    }

    fun external(context:Context,type:String,credential:String,id:String):Boolean {
        if(credential.length!=64 || !id.matches(Regex("[a-zA-Z0-9.:_-]{1,96}")))return false
        return FlowAlarms.signal(context,"hook",type,id,credential=credential)>0
    }
}

/** Only explicit broadcasts. A different, revocable key is issued for each saved
 * workflow. Extras other than the credential and idempotency key are ignored. */
class WorkflowSignalReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action!=triggerAction || intent.component?.className!=javaClass.name)return
        val token=runCatching {intent.getStringExtra("token")}.getOrNull() ?: return
        val id=runCatching {intent.getStringExtra("event")}.getOrNull() ?: return
        if(token.length!=64 || id.length !in 1..96)return
        val pending=goAsync()
        FlowTriggers.submit {
            try{FlowTriggers.external(context.applicationContext,"intent",token,id)}
            finally{pending.finish()}
        }
    }
}

internal fun bluetoothAllowed(context:Context)=Build.VERSION.SDK_INT<31 ||
    ContextCompat.checkSelfPermission(context,Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED

/** Android's protected Bluetooth connection broadcasts are delivered by the
 * system stack. We do not retain the device name, MAC or other device identity. */
class WorkflowBluetoothReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        if(!bluetoothAllowed(context))return
        val signal=when(intent.action){
            BluetoothDevice.ACTION_ACL_CONNECTED->"bluetooth"
            BluetoothDevice.ACTION_ACL_DISCONNECTED->"disconnect"
            else->return
        }
        val pending=goAsync()
        FlowTriggers.submit {
            try{FlowAlarms.signal(context.applicationContext,"device",signal,UUID.randomUUID().toString())}
            finally{pending.finish()}
        }
    }
}

@Composable internal fun WorkflowTriggerHost(){
    val owner=LocalLifecycleOwner.current
    val app=LocalContext.current.applicationContext
    var visible by remember(owner){mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))}
    DisposableEffect(owner){
        val observer=LifecycleEventObserver {_,_->
            visible=owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        owner.lifecycle.addObserver(observer)
        onDispose {owner.lifecycle.removeObserver(observer)}
    }
    if(!visible)return
    var revision by remember {mutableIntStateOf(0)}
    DisposableEffect(app){val close=FlowAlarms.observeAll(app){revision++};onDispose(close)}
    val rules by produceState<Set<Pair<String,String>>>(emptySet(),revision){
        value=withContext(Dispatchers.IO){FlowAlarms.subscribed(app)}
    }
    if(("hook" to "webhook") in rules){
        DisposableEffect(app){
            val gateway=FlowLoopback(app)
            gateway.start()
            onDispose {gateway.close()}
        }
    }
    if(rules.any {it.first=="device" && it.second in setOf("network","wifi")}){
        DisposableEffect(app){
            val manager=app.getSystemService(ConnectivityManager::class.java)
            val callback=object:ConnectivityManager.NetworkCallback(){
                private fun refresh(){FlowTriggers.submit {FlowAlarms.refreshDevice(app,false)}}
                override fun onAvailable(network:Network)=refresh()
                override fun onLost(network:Network)=refresh()
            }
            val listening=runCatching {manager.registerDefaultNetworkCallback(callback)}.isSuccess
            onDispose {if(listening)runCatching {manager.unregisterNetworkCallback(callback)}}
        }
    }
    if(rules.any {it.first=="device" && it.second in setOf("charge","unplug")}){
        DisposableEffect(app){
            val listener=object:BroadcastReceiver(){
                override fun onReceive(context:Context,intent:Intent){
                    FlowTriggers.submit {FlowAlarms.refreshDevice(app,true)}
                }
            }
            val filter=IntentFilter(Intent.ACTION_POWER_CONNECTED).apply {addAction(Intent.ACTION_POWER_DISCONNECTED)}
            ContextCompat.registerReceiver(app,listener,filter,ContextCompat.RECEIVER_NOT_EXPORTED)
            FlowTriggers.submit {FlowAlarms.refreshDevice(app,true)}
            onDispose {app.unregisterReceiver(listener)}
        }
    }
}
