#![recursion_limit = "256"]

use codex_app_server::{
    AppServerRuntimeOptions, AppServerTransport, PluginStartupTasks, RemoteControlStartupMode,
    run_main_with_transport_options,
};
use codex_protocol::protocol::SessionSource;
use codex_utils_cli::CliConfigOverrides;
use std::ffi::c_void;
use std::io::Write;
use std::os::fd::FromRawFd;

// Called once, from a worker thread in the dedicated Android service process.
// Android owns the descriptors. Only this process's stdin/stdout are redirected.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_alky_aide_CodexService_runServer(
    _env: *mut c_void,
    _service: *mut c_void,
    socket_fd: i32,
) -> i32 {
    if socket_fd < 0 || unsafe { libc::dup2(socket_fd, 0) < 0 || libc::dup2(socket_fd, 1) < 0 } {
        return 1;
    }
    let Some(home) = std::env::var_os("CODEX_HOME") else { return 4; };
    if std::env::set_current_dir(std::path::PathBuf::from(home).join("work")).is_err() {
        return 4;
    }
    let Ok(runtime) = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
    else {
        return 2;
    };
    let options = AppServerRuntimeOptions {
        install_shutdown_signal_handler: false,
        plugin_startup_tasks: PluginStartupTasks::Skip,
        remote_control_startup_mode: RemoteControlStartupMode::DisabledEphemeral,
        ..Default::default()
    };
    let Ok(url) = std::env::var("AIDE_MODEL_BASE_URL") else { return 4; };
    let mut config = CliConfigOverrides::default();
    config.raw_overrides = vec![
        "model_provider=\"aide\"".into(),
        "model_providers.aide.name=\"AIDE\"".into(),
        "model_providers.aide.wire_api=\"responses\"".into(),
        "features.shell_tool=false".into(),
        "features.view_image=false".into(),
        "features.code_mode=false".into(),
        format!(
            "features.goals={}",
            std::env::var("AIDE_THREAD_GOALS").as_deref() == Ok("1")
        ),
        "features.default_mode_request_user_input=false".into(),
        "features.multi_agent=false".into(),
        "features.multi_agent_v2=false".into(),
        "web_search=\"disabled\"".into(),
        format!("model_providers.aide.base_url={}", serde_json::Value::String(url)),
    ];
    if std::env::var_os("AIDE_MODEL_KEY").is_some() {
        config.raw_overrides.push("model_providers.aide.env_key=\"AIDE_MODEL_KEY\"".into());
    }
    match runtime.block_on(run_main_with_transport_options(
        Default::default(), config, Default::default(), false, false,
        AppServerTransport::Stdio, SessionSource::VSCode, Default::default(), options,
    )) {
        Ok(_) => 0,
        Err(error) => {
            let mut reason = format!("Codex 初始化失败：{error}");
            let mut cause = std::error::Error::source(&error);
            while let Some(error) = cause {
                let detail = error.to_string();
                if !reason.ends_with(&detail) {
                    reason.push_str(": ");
                    reason.push_str(&detail);
                }
                cause = error.source();
            }
            if let Ok(key) = std::env::var("AIDE_MODEL_KEY") && !key.is_empty() {
                reason = reason.replace(&key, "[redacted]");
            }
            let duplicate = unsafe { libc::dup(socket_fd) };
            if duplicate >= 0 {
                let mut peer = unsafe { std::fs::File::from_raw_fd(duplicate) };
                let event = serde_json::json!({"method":"aide/startFailed","params":{"reason":reason}});
                let _ = writeln!(peer, "{event}");
            }
            3
        }
    }
}
