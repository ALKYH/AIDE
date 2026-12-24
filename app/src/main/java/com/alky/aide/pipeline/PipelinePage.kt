package com.alky.aide

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalContext

internal enum class BuildTemplate(val title:String){
    Debug("Debug 调试"), Release("Release 发布"), Custom("自定义任务"), Light("轻量打包")
}

@Composable internal fun BuildTemplatePicker(templates:List<BuildTemplate>,selected:BuildTemplate,enabled:Boolean,
    change:(BuildTemplate)->Unit){
    SettingsChoice("构建配置模板",templates.map {it.title},selected.title,enabled=enabled){title->
        change(templates.first {it.title==title})
    }
}

@Composable internal fun PipelinePage(selected:BuildTemplate,canLight:Boolean,enabled:Boolean,
    select:(BuildTemplate)->Unit,terminal:TerminalSource,picker:@Composable ()->Unit,
    identity:@Composable ColumnScope.(BuildTemplate)->Unit,selectSdk:@Composable ColumnScope.()->Unit,
    configure:@Composable ColumnScope.()->Unit,build:@Composable ColumnScope.(BuildTemplate)->Unit,
    sign:@Composable ColumnScope.(BuildTemplate)->Unit,distribute:@Composable ColumnScope.(BuildTemplate)->Unit){
    // The SDK selector can peek out behind the dock. Keep it separate
    // from the five editable fields so this does not initialize their IME,
    // focus and selection state before those rows are visible.
    SettingsPageFrame("构建",null,terminal){area->
        val padding=PaddingValues(start=16.dp,end=16.dp,bottom=LocalDockInset.current+16.dp)
        LazyColumn(area,contentPadding=padding){
            item(key="build"){
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                    picker()
                    SettingsCard {
                        val templates=if(canLight)listOf(BuildTemplate.Debug,BuildTemplate.Release,BuildTemplate.Light)
                            else listOf(BuildTemplate.Debug,BuildTemplate.Release)
                        BuildTemplatePicker(templates,selected,enabled,select)
                        PanelSwap(selected){shown->SettingsForm {identity(shown);build(shown)}}
                    }
                    SettingsSection("签名与分发"){
                        if(selected==BuildTemplate.Light)PreviewCheckRow(terminal.status)
                        PanelSwap(selected){shown->SettingsForm {sign(shown);distribute(shown)}}
                    }
                    PanelExpansion(selected!=BuildTemplate.Light){SettingsSection("版本与工具链",selectSdk)}
                }
            }
            item(key="version"){
                PanelExpansion(selected!=BuildTemplate.Light){
                    Column(Modifier.padding(top=8.dp)){SettingsCard {SettingsForm(content=configure)}}
                }
            }
        }
    }
}

@Composable internal fun PreviewCheckRow(receipt:String){
    val digest=remember(receipt){previewFileDigest(receipt)} ?: return
    var expanded by remember(receipt){mutableStateOf(false)}
    val context=LocalContext.current
    SettingsLink("check","构建校验","SHA-256 · "+digest.take(12)+"…"+digest.takeLast(8)){expanded=true}
    DialogWhen(expanded){
        WorkspaceDialog({expanded=false},"本次构建校验",text={
            val colors=MaterialTheme.colorScheme
            val typography=MaterialTheme.typography
            val lines=remember(receipt){receipt.lines().filterNot {it.endsWith(digest)}}
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text(lines.joinToString("\n"),style=typography.bodyMedium)
                Text("APK 文件 SHA-256",style=typography.labelMedium,color=colors.onSurfaceVariant)
                SelectionContainer {Text(digest,style=typography.bodySmall.copy(fontFamily=FontFamily.Monospace))}
            }
        },confirmButton={
            WorkbenchButton({
                val clipboard=context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("APK SHA-256",digest))
                expanded=false
            }){Text("复制 SHA-256")}
        },dismissButton={WorkbenchButton({expanded=false}){Text("关闭")}})
    }
}
