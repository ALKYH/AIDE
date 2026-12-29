package com.alky.aide

import androidx.compose.runtime.Composable

private data class SettingsEntry(val icon:String,val title:String,val summary:String="")
private data class PreferenceGroup(val title:String,val entries:List<SettingsEntry>)

private val mainGroups=listOf(
    PreferenceGroup("界面与交互",listOf(SettingsEntry("sun","个性化","主题、配色与触感"),SettingsEntry("code","编辑器"),
        SettingsEntry("flowClock",backgroundPage,"任务通知、悬浮窗与电池限制"))),
    PreferenceGroup("项目与构建",listOf(SettingsEntry("files","工作区目录","项目存储、Shizuku 与 Root 目录访问"),SettingsEntry("tiles","开发环境","工具链、仓库连接与设备调试"))),
    PreferenceGroup("对话与助手",listOf(SettingsEntry("model","模型服务"),SettingsEntry("chat","对话偏好"),
        SettingsEntry("book",contextPage,"系统提示词、工具、技能与记忆"),
        SettingsEntry("code",pythonGroup,"解释器、扩展管理与虚拟文件"),
        SettingsEntry("mic","语音识别","本地 ASR 下载、部署与试用"),SettingsEntry("device",phonePage,"主屏、虚拟屏与设备授权"),SettingsEntry("settings","助手权限"),
        SettingsEntry("lock",reviewPage,"审批、工具限制与审查记录"))),
    PreferenceGroup("应用信息",listOf(SettingsEntry("info","关于")))
)
private val environmentGroups=listOf(
    PreferenceGroup("配置环境",listOf(SettingsEntry("settings","设置引导","外观、模型、助手、工作区与工具"),SettingsEntry("term","Termux"))),
    PreferenceGroup("工具与存储",listOf(SettingsEntry("release","工具链下载"),SettingsEntry("files","环境空间清理"))),
    PreferenceGroup("版本管理",listOf(SettingsEntry("graph","GitHub"),SettingsEntry("file","Git 身份"))),
    PreferenceGroup("运行与调试",listOf(SettingsEntry("play","设备增强")))
)

@Composable internal fun SettingsIndex(home:Boolean,back:(()->Unit)?,go:(String)->Unit){
    SettingsPageLayout(if(home)"设置" else "开发环境",back){
        for(group in if(home)mainGroups else environmentGroups){
            SettingsSection(group.title){
                group.entries.forEach {entry->SettingsLink(entry.icon,entry.title,entry.summary){go(entry.title)}}
            }
        }
    }
}
