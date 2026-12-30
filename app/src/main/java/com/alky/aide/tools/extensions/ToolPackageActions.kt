package com.alky.aide

import androidx.compose.runtime.Composable

@Composable internal fun ToolPackageActions(ws:Workspace,onChanged:()->Unit){
    PythonToolPackages(ws.projectId,onChanged=onChanged)
}
