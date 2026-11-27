# AIDE 界面开发

新增或重构界面时，以项目锁定的 Miuix Compose UI 和 Preference 为组件基础。应用主题通过 AideMiuixTheme 对接用户强调色和明暗模式。设置页面使用 SettingsPageLayout、SettingsSection、SettingsLink 和现有设置控件，保留无障碍语义、触感总开关及返回导航。维护现有编辑器、MD3 或玻璃工具栏时，保留用户选择的外观行为。

工作区、对话和发布页使用 WorkbenchDesign 中的工具栏、按钮、锚定菜单和间距。项目操作弹窗使用 WorkspaceDialog。固定在底部的内容通过 LocalDockInset 避开导航，浮层通过 dockInset() 取得同一高度。
