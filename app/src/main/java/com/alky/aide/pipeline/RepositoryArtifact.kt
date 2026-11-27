package com.alky.aide

import android.content.pm.PackageManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.android.apksig.ApkVerifier
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val inspectDispatcher=Dispatchers.IO.limitedParallelism(1)

private data class RepoPackage(val file:File,val manifest:String,val minSdk:Int,val verified:Boolean,val unsigned:Boolean)

private fun Workspace.signedCopyOf(raw:File):File{
    val root=requireNotNull(repoArtifactDirectory()).canonicalFile
    val relative=raw.canonicalFile.toPath()
    require(relative.startsWith(root.toPath())){"请打开当前构建的产物"}
    val signedRoot=requireNotNull(repoSignedDirectory())
    return File(signedRoot,root.toPath().relativize(relative).toString()).let {
        File(it.parentFile,it.nameWithoutExtension.removeSuffix("-unsigned")+"-signed.apk")
    }
}

private fun Workspace.inspectRepoPackage(raw:File):RepoPackage{
    val apk=signedCopyOf(raw).takeIf {it.isFile} ?: raw
    val pm=context.packageManager
    val pkg=pm.getPackageArchiveInfo(apk.path,0) ?: error("无法读取 APK 清单")
    val min=requireNotNull(pkg.applicationInfo).minSdkVersion
    val verify=ApkVerifier.Builder(apk).setMinCheckedPlatformVersion(min).build().verify()
    val unsigned=apk==raw && !verify.isVerified && apk.name.endsWith("-unsigned.apk") &&
        pm.getPackageArchiveInfo(apk.path,PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo==null
    return RepoPackage(apk,pkg.packageName+" · "+listOfNotNull(pkg.versionName?.takeIf(String::isNotBlank),"("+pkg.longVersionCode+")").joinToString(" "),min,verify.isVerified,unsigned)
}

@Composable internal fun RepositoryArtifact(ws:Workspace,raw:File,install:(File)->Unit,logMode:DeviceMode?,exporting:Boolean,export:(File)->Unit){
    var info by remember(raw){mutableStateOf<RepoPackage?>(null)}
    var message by remember(raw){mutableStateOf("")}
    var busy by remember(raw){mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(raw){
        try{info=withContext(inspectDispatcher){ws.inspectRepoPackage(raw)}}
        catch(e:CancellationException){throw e}
        catch(e:Exception){message=e.localizedMessage ?: "读取 APK 失败"}
    }
    val item=info
    val module=ws.repoArtifactDirectory()?.let {raw.relativeTo(it).invariantSeparatorsPath.substringBefore("/build/outputs/","")}
    val title=listOfNotNull(module?.takeIf(String::isNotBlank),item?.file?.name ?: raw.name).joinToString(" / ")
    SettingsCard(title){
        Column(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            if(item!=null){
                Text(item.manifest,style=MaterialTheme.typography.bodySmall)
                Text(when{item.verified->"签名已验证";item.unsigned->"待签名 · 使用本机 AIDE 密钥";else->"APK 签名校验失败"},style=MaterialTheme.typography.labelMedium)
                if(item.unsigned)WorkbenchButton({
                    busy=true
                    scope.launch{
                        try{
                            info=withContext(Dispatchers.IO){
                                val target=ws.signedCopyOf(raw);val dir=requireNotNull(target.parentFile)
                                check(dir.isDirectory || dir.mkdirs()){"无法创建签名目录"}
                                val temp=File.createTempFile("sign-",".apk",dir)
                                try{
                                    ws.sign(raw,temp,item.minSdk)
                                    check(ApkVerifier.Builder(temp).setMinCheckedPlatformVersion(item.minSdk).build().verify().isVerified){"签名校验失败"}
                                    android.system.Os.rename(temp.path,target.path)
                                    item.copy(file=target,verified=true,unsigned=false)
                                }finally{temp.delete()}
                            }
                            message="已保留 Gradle 原始产物"
                        }catch(e:CancellationException){throw e}catch(e:Exception){message=e.localizedMessage ?: "签名失败"}finally{busy=false}
                    }
                },enabled=!busy,emphasis=WorkbenchEmphasis.Primary){Text(if(busy)"正在签名…" else "签名 APK")}
                if(item.verified){
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        WorkbenchButton({export(item.file)},enabled=!busy && !exporting,emphasis=WorkbenchEmphasis.Primary){Glyph("release",18);Text("导出 APK")}
                        WorkbenchButton({install(item.file)},enabled=!busy,emphasis=WorkbenchEmphasis.Secondary){Text("安装 APK")}
                    }
                    if(logMode!=null)ProjectLogButton(ws,item.file,logMode)
                }
            }
            if(message.isNotEmpty())Text(message,style=MaterialTheme.typography.bodySmall)
        }
    }
}
