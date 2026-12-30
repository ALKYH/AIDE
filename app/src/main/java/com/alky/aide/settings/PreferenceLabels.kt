package com.alky.aide

import androidx.compose.runtime.Composable

/** Display names for stable preference keys and routes. Never use translated labels as stored values. */
internal fun prefLabel(key:String):String {
    val res=when(key){
        updatePage -> R.string.aide_updates
        "APK 源码和资源分析" -> R.string.pref_inspect_apk_code_and_resources
        "Codex 引擎" -> R.string.pref_codex_engine
        "Excel 读写" -> R.string.pref_read_and_write_excel
        "Git 身份" -> R.string.pref_git_identity
        "HTML 解析" -> R.string.pref_parse_html
        "JDK 与 Gradle" -> R.string.pref_jdk_and_gradle
        "PDF 处理" -> R.string.pref_pdf_processing
        "Python 沙箱" -> R.string.pref_python_sandbox
        "Termux 软件包" -> R.string.pref_termux_packages
        "上下文" -> R.string.pref_context
        "不支持" -> R.string.pref_unsupported
        "个性化" -> R.string.pref_personalization
        "中性" -> R.string.pref_neutral
        "主屏" -> R.string.pref_main_display
        "仅本地" -> R.string.pref_on_device
        "仅观察" -> R.string.pref_observe_only
        "任务记录" -> R.string.pref_task_history
        "保真" -> R.string.pref_fidelity
        "允许操作" -> R.string.pref_allow_control
        "先前对话" -> R.string.pref_previous_messages
        "全部" -> R.string.pref_all
        "关于" -> R.string.pref_about_426
        "关闭" -> R.string.pref_off
        "内置终端" -> R.string.pref_built_in_terminal
        "前缀预览" -> R.string.pref_prefix_preview
        "助手" -> R.string.pref_assistant
        "助手权限" -> R.string.pref_assistant_permissions
        "单色" -> R.string.pref_monochrome
        "单行" -> R.string.pref_single_line
        "单项工具规则" -> R.string.pref_per_tool_rules
        "历史消息" -> R.string.pref_message_history
        "原色" -> R.string.pref_original
        "后台运行" -> R.string.pref_background_activity
        "外观" -> R.string.pref_appearance
        "外部存储" -> R.string.pref_external_storage
        "多行" -> R.string.pref_multiple_lines
        "完整 Termux 安装包" -> R.string.pref_full_termux_apk
        "审查记录" -> R.string.pref_review_history
        "对话偏好" -> R.string.pref_chat_preferences
        "工作区快照" -> R.string.pref_workspace_snapshot
        "工作区目录" -> R.string.pref_workspace_directory
        "工具" -> R.string.pref_tools_592
        "工具与扩展" -> R.string.pref_tools_and_extensions
        "工具安全审查" -> R.string.pref_tool_review
        "工具授权" -> R.string.pref_tool_permissions
        "工具清单" -> R.string.pref_tools
        "工具目录" -> R.string.pref_tool_catalog
        "工具调用" -> R.string.pref_tool_calls
        "工具返回" -> R.string.pref_tool_result
        "工具链下载" -> R.string.pref_toolchain_downloads
        "已就绪" -> R.string.pref_ready_1018
        "开发环境" -> R.string.pref_developer_tools
        "开源组件" -> R.string.pref_open_source
        "待配置" -> R.string.pref_setup_required
        "快捷技能" -> R.string.pref_shortcut
        "扩展管理" -> R.string.pref_extension_manager
        "技能" -> R.string.pref_skills
        "指定技能正文" -> R.string.pref_selected_skill
        "按需选择" -> R.string.pref_choose_later
        "文件内容" -> R.string.pref_file_content
        "无障碍" -> R.string.pref_accessibility
        "最后请求" -> R.string.pref_last_request
        "未安装" -> R.string.pref_not_installed
        "本地助手" -> R.string.pref_local_assistant
        "本地识别 · Vosk" -> R.string.pref_on_device_vosk
        "柔和" -> R.string.pref_soft
        "标准" -> R.string.pref_standard
        "检测异常" -> R.string.pref_check_failed
        "模型服务" -> R.string.pref_model_services
        "浅色" -> R.string.pref_light
        "海蓝" -> R.string.pref_ocean_blue
        "液态玻璃" -> R.string.pref_liquid_glass
        "深色" -> R.string.pref_dark
        "环境空间清理" -> R.string.pref_storage_cleanup
        "琥珀" -> R.string.pref_amber
        "用户" -> R.string.pref_user
        "私有存储" -> R.string.pref_private_storage
        "系统" -> R.string.pref_system
        "系统提示词" -> R.string.pref_system_prompt
        "系统服务" -> R.string.pref_system_service
        "系统识别" -> R.string.pref_system_recognition
        "终端与构建环境" -> R.string.pref_terminal_and_build_tools
        "经典 MD" -> R.string.pref_classic_material
        "编译与包管理 · F-Droid" -> R.string.pref_build_and_manage_packages_f_droid
        "编辑器" -> R.string.pref_editor
        "自动" -> R.string.pref_automatic
        "自选目录" -> R.string.pref_custom_folder
        "虚拟屏" -> R.string.pref_virtual_display
        "表现" -> R.string.pref_expressive
        "记忆" -> R.string.pref_memory
        "设备增强" -> R.string.pref_device_integration
        "设备文件" -> R.string.pref_device_file
        "设备端识别" -> R.string.pref_device_recognition
        "设置" -> R.string.pref_settings
        "设置引导" -> R.string.pref_setup_guide
        "语言" -> R.string.pref_language
        "语音识别" -> R.string.pref_speech_recognition
        "资源解码、Smali 和回编译" -> R.string.pref_decode_resources_edit_smali_and_rebuild
        "跟随系统" -> R.string.pref_system_default
        "输入" -> R.string.pref_input
        "运行环境" -> R.string.pref_runtimes
        "远程工作区" -> R.string.pref_remote_workspace
        "附件" -> R.string.pref_attachments
        "鲜明" -> R.string.pref_vibrant
        "鸢紫" -> R.string.pref_iris
        else -> return key
    }
    return uiString(res)
}

@Composable internal fun PreferenceRail(options:List<RailOption>,selected:String,change:(String)->Unit){
    val items=options.map {it.copy(label=prefLabel(it.label))}
    OptionRail(items,prefLabel(selected)){label->
        val index=items.indexOfFirst {it.label==label}
        if(index>=0)change(options[index].label)
    }
}
