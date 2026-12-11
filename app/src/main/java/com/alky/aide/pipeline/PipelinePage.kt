package com.alky.aide

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable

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
    identity:@Composable ColumnScope.(BuildTemplate)->Unit,configure:@Composable ColumnScope.()->Unit,build:@Composable ColumnScope.(BuildTemplate)->Unit,
    sign:@Composable ColumnScope.(BuildTemplate)->Unit,distribute:@Composable ColumnScope.(BuildTemplate)->Unit){
    SettingsPageLayout("构建与发布",null,terminal=terminal){
        picker()
        SettingsCard {
            val templates=if(canLight)listOf(BuildTemplate.Debug,BuildTemplate.Release,BuildTemplate.Light)
                else listOf(BuildTemplate.Debug,BuildTemplate.Release)
            BuildTemplatePicker(templates,selected,enabled,select)
            PanelSwap(selected){shown->SettingsForm {identity(shown);build(shown)}}
        }
        SettingsSection("签名与分发"){PanelSwap(selected){shown->SettingsForm {sign(shown);distribute(shown)}}}
        PanelExpansion(selected!=BuildTemplate.Light){SettingsSection("版本与工具链"){SettingsForm(content=configure)}}
    }
}
