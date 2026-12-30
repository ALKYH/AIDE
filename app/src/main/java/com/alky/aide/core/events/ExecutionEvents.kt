package com.alky.aide

import com.alky.aide.engine.FileScope
import com.alky.aide.engine.TaskRecord
import com.alky.aide.engine.WorkEvent

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*

/** Bounded notifications for visible clients. Durable history and snapshots are authoritative. */
internal object ExecutionEvents {
    private val activity=MutableSharedFlow<TaskRecord>(extraBufferCapacity=256,onBufferOverflow=BufferOverflow.DROP_OLDEST)
    private val changes=MutableSharedFlow<Pair<String,WorkEvent>>(extraBufferCapacity=256,onBufferOverflow=BufferOverflow.DROP_OLDEST)
    val tasks=activity.asSharedFlow()
    fun watch(project:String,path:String)=changes.filter {it.first==project && FileScope.inside(path,it.second.path)}.map {it.second}
    fun stage(record:TaskRecord){activity.tryEmit(record)}
    fun file(project:String,event:WorkEvent){changes.tryEmit(project to event)}
}
