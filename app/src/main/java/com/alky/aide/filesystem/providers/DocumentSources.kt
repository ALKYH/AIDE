package com.alky.aide

import com.alky.aide.engine.WorkEntry

/**
 * Read side of a document grant. The editor and task runtime share a source,
 * but every publication still goes through WorkspaceFiles and DeviceJournal.
 * Metadata queries must never open a file or register a read version.
 */
internal interface DocumentSource {
    fun stat(path:String): WorkEntry?
    fun list(path:String): List<DeviceEntry>
    fun read(path:String): ByteArray?
}

internal fun DeviceEntry.metadata() = WorkEntry(path,directory,if(directory)0 else size,modified)

/**
 * Root and Shizuku are deliberately listing-only capabilities. Never pass one
 * of these to a document or interpreter session. The fixed transport exposes
 * names and folder markers only, not sizes, timestamps, or content handles.
 */
internal data class DirectoryPage(val entries:List<WorkEntry>, val truncated:Boolean=false) {
    fun display():String = buildList {
        for (entry in entries) add(entry.path.substringAfterLast('/') + if(entry.directory) "/" else "")
        if (truncated) add(truncation)
    }.joinToString("\n")

    companion object {
        const val truncation="…（仅显示前 48 KiB）"
        fun parse(parent:String, names:String):DirectoryPage {
            ProjectCommands.directoryArgs(parent)
            require(names.length<=65536){"设备目录回执过大"}
            val prefix=parent.trimEnd('/')+"/"
            val entries=linkedMapOf<String,WorkEntry>()
            var clipped=false
            for(line in names.lineSequence()){
                if(line==truncation){clipped=true;continue}
                val name=line.removeSuffix("/")
                if(name.isEmpty() || name=="." || name==".." || '/' in name ||
                    name.any {it.isISOControl()} || prefix.length+name.length>4096)continue
                val path=prefix+name
                val entry=WorkEntry(path,line.endsWith('/'),-1L,0L)
                // A malformed duplicate must not turn an inert row into a navigation grant.
                entries[path]=if(path in entries)entry.copy(directory=false) else entry
            }
            return DirectoryPage(entries.values.toList(),clipped)
        }
    }
}

internal class DeviceDirectoryProvider(
    private val authorize:()->Unit,
    private val transport:suspend (String)->String
) {
    suspend fun list(path:String):DirectoryPage {
        ProjectCommands.directoryArgs(path)
        authorize()
        val response=transport(path)
        authorize()
        return DirectoryPage.parse(path,response)
    }
}
