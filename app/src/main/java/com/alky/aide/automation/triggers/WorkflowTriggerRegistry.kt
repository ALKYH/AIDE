package com.alky.aide

/** Registration is local to the application. A downloaded workflow can never
 * introduce listeners, opt into a timer, or register a new external endpoint. */
internal enum class TriggerDelivery { Manual, Calendar, Interval, Sample, Signal }

internal data class WorkflowTrigger(
    val kind:String,
    val group:String,
    val delivery:TriggerDelivery,
    val events:Map<String,String> = emptyMap(),
    val defaultEvent:String="",
    val projectOnly:Boolean=false,
    val watchesPath:Boolean=false,
    val checkSource:(String)->Unit={require(it.isEmpty())}
){
    fun resolve(rule:FlowSchedule):TriggerDelivery {
        checkSource(rule.source)
        if(watchesPath)require(validWatch(rule.watch)){"请输入项目相对路径"} else require(rule.watch.isEmpty())
        val event=rule.event.ifEmpty {defaultEvent}
        if(events.isEmpty())require(event.isEmpty()) else require(event in events){"请选择有效的事件"}
        return if(kind=="device" && (event=="bluetooth" || event=="disconnect"))TriggerDelivery.Signal else delivery
    }
}

internal object WorkflowTriggerRegistry {
    private val catalog=buildMap<String,WorkflowTrigger> {
        fun register(entry:WorkflowTrigger){
            require(put(entry.kind,entry)==null){"重复的触发方式"}
        }
        register(WorkflowTrigger("off","手动",TriggerDelivery.Manual))
        register(WorkflowTrigger("daily","定时",TriggerDelivery.Calendar))
        register(WorkflowTrigger("weekdays","定时",TriggerDelivery.Calendar))
        register(WorkflowTrigger("weekly","定时",TriggerDelivery.Calendar,weeklyTriggers))
        register(WorkflowTrigger("interval","定时",TriggerDelivery.Interval))
        register(WorkflowTrigger("cron","定时",TriggerDelivery.Calendar){FlowCron(it)})
        register(WorkflowTrigger("share","分享",TriggerDelivery.Manual,shareTriggers,"files"))
        for(kind in listOf("file","directory"))register(
            WorkflowTrigger(kind,"文件",TriggerDelivery.Sample,fileTriggers,"changed",projectOnly=true,watchesPath=true)
        )
        register(WorkflowTrigger("chat","对话",TriggerDelivery.Signal,chatTriggers){thread->
            require(thread=="first" || runCatching {java.util.UUID.fromString(thread).toString()==thread}.getOrDefault(false)){"请选择对话"}
        })
        register(WorkflowTrigger("git","Git",TriggerDelivery.Sample,gitTriggers,projectOnly=true))
        register(WorkflowTrigger("device","设备",TriggerDelivery.Sample,deviceTriggers))
        register(WorkflowTrigger("hook","外部",TriggerDelivery.Signal,hookTriggers))
    }
    operator fun get(kind:String)=requireNotNull(catalog[kind]){"未知触发方式"}
    fun groups(project:Boolean)=catalog.values.asSequence().filter {project || !it.projectOnly}
        .distinctBy {it.group}.toList().chunked(4)
}
