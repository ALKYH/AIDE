package com.alky.aide

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.coroutines.*
import platform.UIKit.UIView

/** Swift owns UIKit views only. Authorization, transport and lifetime belong to the project. */
interface AppleWidgets {
    fun taskState(state: String)
    fun readSecret(slot: String, endpoint: String): String
    fun saveSecret(slot: String, endpoint: String, secret: String): Boolean
    fun makeGlass(): UIView
    fun positionGlass(view: UIView, fraction: Double, count: Int, sx: Double, sy: Double, dark: Boolean)
    fun showTerminal(actions: TerminalActions, project: String, connected: Boolean, enabled: Boolean, dark: Boolean)
    fun details(title: String, text: String, running: Boolean)
    fun terminalState(phase: String, message: String)
    fun terminalBytes(encoded: String)
    fun hideTerminal()
}

class TerminalActions internal constructor(
    private val remote: RemoteProject?, private val widgets: AppleWidgets, private val scope: CoroutineScope,
    private val closeWindow: () -> Unit, private val settings: () -> Unit, private val output: () -> Unit
) {
    private var session: RemoteTerminal? = null
    private var job: Job? = null
    private var disposed = false

    fun start(key: String, cols: Int, rows: Int) {
        if (disposed || job?.isCompleted == false || remote == null) return
        val shell = remote.terminal()
        session = shell
        widgets.terminalState("starting", "连接中")
        job = scope.launch {
            var message = "会话已结束"
            try {
                val code = shell.run(key, cols, rows, {
                    if (!disposed) widgets.terminalState("running", "已连接")
                }) { if (!disposed) widgets.terminalBytes(it) }
                if (code.isNotBlank()) message = "已退出 · $code"
            } catch (e: CancellationException) {
                message = "已断开"
                throw e
            } catch (e: Exception) {
                message = e.message ?: "连接中断"
            } finally {
                session = null
                if (!disposed) widgets.terminalState("ended", message)
            }
        }
    }

    fun input(encoded: String) {
        if (session?.input(encoded) == false) {
            job?.cancel()
            widgets.terminalState("ended", "终端写入拥堵，连接已停止")
        }
    }
    fun resize(cols: Int, rows: Int) { session?.resize(cols, rows) }
    fun disconnect() { job?.cancel() }
    fun dismiss() { dispose(); closeWindow() }
    fun configure() { dispose(); settings() }
    fun showOutput() { dispose(); output() }
    internal fun dispose() { disposed = true; disconnect() }
}

internal class AppleSurfaces(private val widgets: AppleWidgets) : MobileSurfaces {
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Composable override fun Glass(motion: DockMotion, count: Int, dark: Boolean) {
        UIKitView(factory = { widgets.makeGlass() }, modifier = Modifier.fillMaxSize(),
            properties = UIKitInteropProperties(interactionMode = null),
            update = { view ->
                val index = if (motion.rtl) count - 1 - motion.position.value else motion.position.value
                widgets.positionGlass(view, index.toDouble(), count, motion.stretchX.toDouble(), motion.stretchY.toDouble(), dark)
            })
    }

    @Composable override fun Terminal(remote: RemoteProject?, chat: MobileChat, project: String, dark: Boolean,
        close: () -> Unit, settings: () -> Unit, output: () -> Unit) {
        val scope = rememberCoroutineScope()
        val dismiss by rememberUpdatedState(close)
        val configure by rememberUpdatedState(settings)
        val showOutput by rememberUpdatedState(output)
        DisposableEffect(remote) {
            val actions = TerminalActions(remote, widgets, scope, { dismiss() }, { configure() }, { showOutput() })
            widgets.showTerminal(actions, project, remote != null, chat.info?.terminal == true, dark)
            onDispose { actions.dispose(); widgets.hideTerminal() }
        }
        val receipt = chat.lastOutput()
        LaunchedEffect(receipt, chat.live != null) {
            widgets.details(receipt?.name ?: "暂无执行记录", receipt?.text.orEmpty(), chat.live != null)
        }
    }
}
