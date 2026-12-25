package com.alky.aide

import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException

/** Unpublished edits are private to the project. Keep the original text too,
 * so a resumed editor can still detect writes made while it was away. */
internal data class DeviceDraft(val path:String,val base:String,val text:String,val assisted:Boolean)

internal class DeviceDraftStore(private val ws:Workspace){
    private val file=AtomicFile(File(ws.context.noBackupFilesDir,"device-draft-"+ws.projectId))
    private val gate=DeviceJournalStore(ws)

    private fun read():DeviceDraft?{
        val stream=try{file.openRead()}catch(_:FileNotFoundException){return null}
        return DataInputStream(stream.buffered()).use {input->
            fun value():String{
                val size=input.readInt()
                require(size in 0..8388608){"草稿大小异常"}
                return ByteArray(size).also(input::readFully).decodeToString(throwOnInvalidSequence=true)
            }
            check(input.readInt()==1){"不支持的草稿版本"}
            DeviceDraft(input.readUTF(),value(),value(),input.readBoolean())
        }
    }

    fun load()=gate.exclusive {read()}

    fun retain(previous:DeviceDraft?,next:DeviceDraft)=gate.exclusive {
        val current=read()
        if(current==next)return@exclusive
        check(previous==current){"另一个窗口修改了草稿，请先核对"}
        val stream=file.startWrite()
        try {
            val output=DataOutputStream(stream.buffered())
            fun write(value:String){
                val data=value.toByteArray()
                require(data.size<=8388608){"草稿过大，请先缩减或另存"}
                output.writeInt(data.size)
                output.write(data)
            }
            output.writeInt(1)
            output.writeUTF(next.path)
            write(next.base)
            write(next.text)
            output.writeBoolean(next.assisted)
            output.flush()
            file.finishWrite(stream)
        }catch(e:Exception){
            file.failWrite(stream)
            throw e
        }
        check(read()==next){"未能完整保存草稿"}
    }

    fun discard(expected:DeviceDraft?) {
        if(expected!=null)gate.exclusive {if(read()==expected)file.delete()}
    }
}
