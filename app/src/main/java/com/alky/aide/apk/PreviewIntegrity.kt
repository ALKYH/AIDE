package com.alky.aide

import com.android.apksig.ApkVerifier
import com.android.apksig.apk.ApkUtils
import com.android.apksig.internal.zip.CentralDirectoryRecord
import com.android.apksig.internal.zip.LocalFileRecord
import com.android.apksig.util.DataSources
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipEntry

private const val digestLabel="APK 文件 SHA-256 "
internal fun previewFileDigest(receipt:String)=receipt.lineSequence().firstOrNull {it.startsWith(digestLabel)}
    ?.removePrefix(digestLabel)?.takeIf {it.length==64 && it.all {ch->ch in '0'..'9' || ch in 'a'..'f'}}

internal fun apkFileSha256(file:File):String {
    val digest=MessageDigest.getInstance("SHA-256")
    file.inputStream().use {input->
        val buffer=ByteArray(128*1024)
        while(true){
            val n=input.read(buffer)
            if(n<0)break
            digest.update(buffer,0,n)
        }
    }
    return digest.digest().joinToString(""){"%02x".format(it)}
}

/** Only for the lightweight builder's own signed output. The signer may
 * reorder or pad ZIP records. Match the input assets by name, length and
 * CRC from the original write, without re-inflating their payloads. */
internal object PreviewIntegrity {
    data class Asset(val size:Long,val crc:Long)

    fun verify(apk:File,assets:Map<String,Asset>,native:Boolean):String {
        val signature=ApkVerifier.Builder(apk).setMinCheckedPlatformVersion(29).build().verify()
        check(signature.isVerified && signature.isVerifiedUsingV2Scheme){"预览 APK 签名校验失败"}
        checkArchive(apk,assets,native)
        val nested=assets.keys.count {it.startsWith("assets/")}
        val collisions=assets.keys.count {it.startsWith("assets/") && it.removePrefix("assets/") in assets}
        return buildString {
            appendLine("APK 构建完成 · ${apk.length()} bytes")
            appendLine(digestLabel+apkFileSha256(apk))
            appendLine("V2 签名已验证 · 资源表 4 字节对齐 · DEX ${if(native)2 else 1} 个")
            appendLine("工程资源 ${assets.size} 项，路径、大小和 CRC 已核对")
            if(nested>0)appendLine("注意：有 $nested 项位于 assets/assets/，其中 $collisions 项与上层同名。请核对目录层级。")
            append("本次仅构建并校验，尚未安装或启动。")
        }
    }

    internal fun checkArchive(apk:File,assets:Map<String,Asset>,native:Boolean){
        RandomAccessFile(apk,"r").use {file->
            val source=DataSources.asDataSource(file)
            val sections=ApkUtils.findZipSections(source)
            val start=sections.zipCentralDirectoryOffset
            val size=sections.zipCentralDirectorySizeBytes
            check(size in 1..64L*1024*1024){"预览 APK 文件目录过大或无效"}
            val records=source.getByteBuffer(start,size.toInt()).order(ByteOrder.LITTLE_ENDIAN)
            val required=mutableSetOf("AndroidManifest.xml","classes.dex","resources.arsc")
            if(native)required.add("classes2.dex")
            val seen=HashSet<String>()
            var matched=0
            repeat(sections.zipCentralDirectoryRecordCount){
                val entry=CentralDirectoryRecord.getRecord(records)
                val name=entry.name
                check(seen.add(name)){"预览 APK 存在重复条目"}
                if(required.remove(name))check(entry.uncompressedSize>0){"预览 APK 的清单、资源或代码为空"}
                if(name=="resources.arsc"){
                    val local=LocalFileRecord.getRecord(source,entry,start)
                    val offset=local.startOffsetInArchive+local.dataStartOffsetInRecord
                    check(entry.compressionMethod.toInt()==ZipEntry.STORED && offset%4L==0L){"资源表必须不压缩并按 4 字节对齐"}
                }
                if(name.startsWith("assets/")){
                    val wanted=assets[name.removePrefix("assets/")]
                    check(wanted!=null && wanted.size==entry.uncompressedSize && wanted.crc==entry.crc32){
                        "预览 APK 的资源与本次构建不符"
                    }
                    matched++
                }
            }
            check(required.isEmpty() && matched==assets.size){"预览 APK 缺少清单、资源或代码"}
        }
    }
}
