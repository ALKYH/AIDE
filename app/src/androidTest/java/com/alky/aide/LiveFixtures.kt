package com.alky.aide

import android.content.Context
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.withTimeout

internal suspend fun prepareLiveCodex(ctx:Context){
    val local=File(ctx.cacheDir,"python-installer/test-engine.zip")
    if(local.exists()){
        try{
            val uri=FileProvider.getUriForFile(ctx,ctx.packageName+".releases",local)
            CodexRuntime.importArchive(ctx,uri)
        }finally{local.delete()}
    }
    withTimeout(360000){CodexRuntime.prepare(ctx).await()}
}
