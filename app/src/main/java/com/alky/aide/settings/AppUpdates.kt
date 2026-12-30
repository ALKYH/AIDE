package com.alky.aide

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.core.content.FileProvider
import com.android.apksig.ApkVerifier
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject

internal const val updatePage = "检查更新"
internal const val aideRepo = "https://github.com/ALKYH/AIDE"
internal const val dayMillis = 86_400_000L

internal data class AppRelease(val version:String,val edition:String,val size:Long,val digest:String) {
    val filename get()="AIDE-v$version-$edition.apk"
    val url get()="$aideRepo/releases/download/v$version/$filename"
}

internal fun latestRelease(json:JSONObject,installed:String,full:Boolean):AppRelease? {
    require(!json.getBoolean("draft") && !json.getBoolean("prerelease"))
    val tag=json.getString("tag_name")
    require(tag.startsWith("v"))
    val version=tag.drop(1)
    if(compareToolVersions(version,installed)<=0)return null
    val edition=if(full)"full" else "lite"
    val files=json.getJSONArray("assets")
    val asset=(0 until files.length()).map { files.getJSONObject(it) }
        .single {it.getString("name")=="AIDE-$tag-$edition.apk"}
    require(asset.getString("state")=="uploaded")
    val bytes=asset.getLong("size")
    val hash=asset.getString("digest")
    require(bytes in 1L..220L*1024*1024 && Regex("sha256:[0-9a-f]{64}").matches(hash))
    return AppRelease(version,edition,bytes,hash.substringAfter(':'))
}

// GitHub limits anonymous REST clients by egress IP. The public latest
// release has a checksum manifest on a separate, unauthenticated route.
internal fun publishedRelease(sums:String,installed:String,full:Boolean):AppRelease? {
    val edition=if(full)"full" else "lite"
    val line=Regex("""([a-f0-9]{64})  AIDE-v([0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4})-$edition\.apk""")
    val match=sums.lineSequence().mapNotNull {line.matchEntire(it)}.single()
    val version=match.groupValues[2]
    return if(compareToolVersions(version,installed)>0) AppRelease(version,edition,0L,match.groupValues[1]) else null
}

internal fun updateDue(now:Long,last:Long,interval:String):Boolean {
    val duration=when(interval){"weekly"->7*dayMillis;"daily"->dayMillis;else->return false}
    return last<=0L || now<last || now-last>=duration
}

internal object AppUpdates {
    private val checks=Mutex()
    private val downloads=Mutex()
    fun store(ctx:Context)=ctx.getSharedPreferences("app-updates",Context.MODE_PRIVATE)
    fun installed(ctx:Context)=ctx.packageManager.getPackageInfo(ctx.packageName,0)
    fun cached(ctx:Context):AppRelease?=runCatching {
        val json=JSONObject(store(ctx).getString("latest",null) ?: return null)
        latestRelease(json,checkNotNull(installed(ctx).versionName),ctx.includesExtensions())
    }.getOrNull()

    fun allowedNetwork(ctx:Context,unmetered:Boolean):Boolean {
        val cm=ctx.getSystemService(ConnectivityManager::class.java)
        val cap=cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!unmetered || cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }

    suspend fun check(ctx:Context,manual:Boolean):AppRelease?=withContext(Dispatchers.IO){
        val prefs=store(ctx)
        if(manual)checks.lock() else if(!checks.tryLock())return@withContext null
        try {
            if(!manual && (!updateDue(System.currentTimeMillis(),prefs.getLong("checked",0L),
                    prefs.getString("frequency","daily").orEmpty()) ||
                    !allowedNetwork(ctx,prefs.getString("unmetered","off")=="on")))return@withContext null
            val installedVersion=checkNotNull(installed(ctx).versionName)
            val full=ctx.includesExtensions()
            val next=try{
                latestRelease(ToolDownloads.latestAide(),installedVersion,full)
            }catch(_:java.io.IOException){
                ensureActive()
                publishedRelease(ToolDownloads.latestAideChecksums(),installedVersion,full)?.let {
                    it.copy(size=ToolDownloads.aideSize(it))
                }
            }
            ensureActive()
            val edit=prefs.edit().putLong("checked",System.currentTimeMillis())
            if(next==null)edit.remove("latest") else {
                // Keep only the matching asset, never the release body or supplied download URL.
                val file=JSONObject().put("name",next.filename).put("size",next.size)
                    .put("state","uploaded").put("digest","sha256:"+next.digest)
                edit.putString("latest",JSONObject().put("draft",false).put("prerelease",false)
                    .put("tag_name","v"+next.version).put("assets",org.json.JSONArray().put(file)).toString())
            }
            edit.apply()
            next
        } finally {checks.unlock()}
    }

    @Suppress("DEPRECATION")
    suspend fun prepare(ctx:Context,release:AppRelease,progress:(Float)->Unit):Uri=withContext(Dispatchers.IO){
        check(downloads.tryLock())
        val dir=File(ctx.cacheDir,"app-update")
        val part=File(dir,"incoming.apk")
        try {
            check(release==cached(ctx))
            check(dir.isDirectory || dir.mkdirs())
            val apk=File(dir,"update.apk")
            check(!apk.exists() || apk.delete())
            val job=currentCoroutineContext().job
            part.outputStream().buffered().use { out->
                ToolDownloads.download(release.url,release.digest,release.size,out){n,total->
                    job.ensureActive()
                    progress(n.toFloat()/total)
                }
            }
            ensureActive()
            val pm=ctx.packageManager
            val current=pm.getPackageInfo(ctx.packageName,PackageManager.GET_SIGNING_CERTIFICATES)
            val candidate=checkNotNull(pm.getPackageArchiveInfo(part.path,0))
            check(candidate.packageName==ctx.packageName && candidate.versionName==release.version &&
                candidate.longVersionCode>current.longVersionCode)
            val signer=checkNotNull(current.signingInfo?.apkContentsSigners?.singleOrNull())
            val result=ApkVerifier.Builder(part).build().verify()
            check(result.isVerified && result.signerCertificates.singleOrNull()?.encoded?.contentEquals(signer.toByteArray())==true)
            ensureActive()
            check(part.renameTo(apk))
            FileProvider.getUriForFile(ctx,ctx.packageName+".releases",apk)
        } finally {part.delete();downloads.unlock()}
    }
}
