// DevHelper desktop shell.
//
// Responsibilities:
//   1. locate a JVM, launch the bundled devhelper-server.jar as a child process
//      (data dir under the user home so snapshots are independent of launch method)
//   2. wait for http://127.0.0.1:8761 to answer, then point the webview at the
//      admin console served by the server itself
//   3. closing the window HIDES it to the system tray - the registry keeps running
//      in the background; only the tray menu "退出" really stops it
//   4. every exit path (tray quit, taskkill, crash) kills the java process tree:
//      graceful path uses taskkill, hard-kill path relies on a Job Object with
//      KILL_ON_JOB_CLOSE whose handle is intentionally leaked with this process
//
// If something already answers on 8761, the shell skips launching and simply
// navigates to it (reuse of an already-running server).

#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::net::TcpStream;
use std::path::PathBuf;
use std::process::{Child, Command};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use tauri::{
    menu::{Menu, MenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    Manager, RunEvent, WindowEvent,
};

const SERVER_PORT: u16 = 8761;
const READY_TIMEOUT_SECS: u64 = 90;

struct ServerProcess(Mutex<Option<Child>>);

fn main() {
    let app = tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            show_main_window(app);
        }))
        .manage(ServerProcess(Mutex::new(None)))
        .setup(|app| {
            // The "main" window is declared in tauri.conf.json and already exists here.
            let window = app
                .get_webview_window("main")
                .expect("main window missing from config");

            build_tray(app.handle())?;

            // Start the server in the background so the splash renders immediately.
            std::thread::spawn(move || {
                bring_server_up(&window);
            });
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("error while building tauri application");

    app.run(|app_handle, event| match event {
        // Closing the window only hides it to the tray; the registry keeps running.
        RunEvent::WindowEvent {
            event: WindowEvent::CloseRequested { api, .. },
            ..
        } => {
            api.prevent_close();
            if let Some(w) = app_handle.get_webview_window("main") {
                let _ = w.hide();
            }
        }
        // Real exit (tray quit, system shutdown...) - stop the registry with it.
        RunEvent::Exit => kill_server(&app_handle.state::<ServerProcess>().0),
        _ => {}
    });
}

fn show_main_window(app: &tauri::AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}

fn build_tray(app: &tauri::AppHandle) -> tauri::Result<()> {
    let show_item = MenuItem::with_id(app, "show", "显示管理界面", true, None::<&str>)?;
    let quit_item = MenuItem::with_id(app, "quit", "退出（停止注册中心）", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&show_item, &quit_item])?;

    TrayIconBuilder::with_id("eureka-mod-tray")
        .icon(app.default_window_icon().expect("no default icon").clone())
        .tooltip("DevHelper · 注册中心后台运行中")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id().as_ref() {
            "show" => show_main_window(app),
            "quit" => {
                kill_server(&app.state::<ServerProcess>().0);
                app.exit(0);
            }
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            // Left click on the tray icon reopens the admin window.
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                show_main_window(tray.app_handle());
            }
        })
        .build(app)?;
    Ok(())
}

/// Pre-checks the port, spawns the jar if needed, waits until ready, navigates.
fn bring_server_up(window: &tauri::WebviewWindow) {
    let splash = |text: &str, is_err: bool| {
        let js = format!(
            "window.__splashMsg && window.__splashMsg({}, {})",
            serde_json::to_string(text).unwrap_or_else(|_| "\"\"".into()),
            is_err
        );
        let _ = window.eval(&js);
    };

    if port_ready(SERVER_PORT) {
        splash("检测到已在运行的注册中心，直接连接…", false);
        navigate_to_admin(window);
        return;
    }

    splash("正在定位 Java 运行环境…", false);
    let java = match find_java() {
        Some(j) => j,
        None => {
            splash(
                "未找到 Java 运行环境（JAVA_HOME 或 PATH）。\n请安装 JDK 8+ 后重试。",
                true,
            );
            return;
        }
    };

    let jar = match server_jar_path(window.app_handle()) {
        Some(p) => p,
        None => {
            splash("未找到 devhelper-server.jar（打包资源缺失）。", true);
            return;
        }
    };

    // Same stable location as the bare-jar default (~/.devhelper/data):
    // manual services survive switches between desktop shell and command-line runs.
    let data_dir = match std::env::var(if cfg!(windows) { "USERPROFILE" } else { "HOME" }) {
        Ok(home) => PathBuf::from(home).join(".devhelper").join("data"),
        Err(_) => window
            .app_handle()
            .path()
            .app_data_dir()
            .map(|d| d.join("data"))
            .unwrap_or_else(|_| PathBuf::from("./data")),
    };
    let _ = std::fs::create_dir_all(&data_dir);

    splash("正在启动 Eureka 注册中心进程…", false);
    let jar_arg = jar.to_string_lossy().into_owned();
    // Spring config prefix is "devhelper" (DevHelperProperties); "eureka-mod" never matched.
    let data_arg = format!("-Ddevhelper.data-dir={}", data_dir.display());
    let child = match Command::new(java)
        .args(["-jar", jar_arg.as_str(), data_arg.as_str()])
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .spawn()
    {
        Ok(c) => c,
        Err(e) => {
            splash(&format!("启动注册中心进程失败：{}", e), true);
            return;
        }
    };

    // Safety net for hard kills / crashes: put the child in a Job Object whose
    // only job handle is owned by this process. When this process dies the OS
    // closes the handle and kills the whole job - no orphan java.exe, no matter
    // how the shell exits. (The graceful path additionally uses taskkill below.)
    #[cfg(windows)]
    assign_kill_on_close_job(child.id());

    // Hand ownership to the managed state so exit paths can kill it.
    if let Some(state) = window.app_handle().try_state::<ServerProcess>() {
        *state.0.lock().unwrap() = Some(child);
    }

    splash("等待注册中心就绪…", false);
    let started = Instant::now();
    loop {
        if port_ready(SERVER_PORT) {
            navigate_to_admin(window);
            return;
        }
        // If the child exited, surface that instead of waiting for the timeout.
        if let Some(state) = window.app_handle().try_state::<ServerProcess>() {
            let mut guard = state.0.lock().unwrap();
            if let Some(c) = guard.as_mut() {
                match c.try_wait() {
                    Ok(Some(status)) => {
                        splash(
                            &format!("注册中心进程已退出（{}）。请检查 8761 端口是否被其他程序占用。", status),
                            true,
                        );
                        guard.take();
                        return;
                    }
                    Ok(None) => {}
                    Err(e) => {
                        splash(&format!("无法查询注册中心进程状态：{}", e), true);
                        guard.take();
                        return;
                    }
                }
            }
        }
        if started.elapsed() > Duration::from_secs(READY_TIMEOUT_SECS) {
            splash(
                &format!("等待超时（{}秒）：注册中心未就绪。请检查 8761 端口。", READY_TIMEOUT_SECS),
                true,
            );
            return;
        }
        std::thread::sleep(Duration::from_millis(500));
    }
}

fn navigate_to_admin(window: &tauri::WebviewWindow) {
    let _ = window.eval(&format!(
        "window.location.replace('http://127.0.0.1:{}/admin/');",
        SERVER_PORT
    ));
    let _ = window.set_title("DevHelper 注册中心 - 管理控制台");
}

fn port_ready(port: u16) -> bool {
    use std::net::ToSocketAddrs;
    ("127.0.0.1", port).to_socket_addrs().ok().and_then(|mut addrs| addrs.next())
        .map(|addr| TcpStream::connect_timeout(&addr, Duration::from_millis(800)).is_ok())
        .unwrap_or(false)
}

fn find_java() -> Option<PathBuf> {
    let exe_names: [&str; 2] = if cfg!(windows) { ["javaw.exe", "java.exe"] } else { ["java", "java"] };
    if let Ok(home) = std::env::var("JAVA_HOME") {
        for name in exe_names {
            let candidate = PathBuf::from(&home).join("bin").join(name);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }
    // PATH scan
    if let Ok(path_var) = std::env::var("PATH") {
        for dir in std::env::split_paths(&path_var) {
            for name in exe_names {
                let candidate = dir.join(name);
                if candidate.is_file() {
                    return Some(candidate);
                }
            }
        }
    }
    None
}

/// Packaged: resources/devhelper-server.jar. Dev: fall back to the maven target dir.
fn server_jar_path(app: &tauri::AppHandle) -> Option<PathBuf> {
    if let Ok(resource_dir) = app.path().resource_dir() {
        let candidate = resource_dir.join("devhelper-server.jar");
        if candidate.is_file() {
            return Some(candidate);
        }
    }
    let dev = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../server/target/devhelper-server.jar");
    if dev.is_file() {
        return Some(dev);
    }
    None
}

fn kill_server(state: &Mutex<Option<Child>>) {
    if let Ok(mut guard) = state.lock() {
        if let Some(mut child) = guard.take() {
            let pid = child.id();
            #[cfg(windows)]
            {
                // Kill the whole tree: the java process has no children of its own,
                // but taskkill /T guards against any grandchildren before a hard kill.
                let _ = Command::new("taskkill")
                    .args(["/PID", &pid.to_string(), "/T", "/F"])
                    .stdout(std::process::Stdio::null())
                    .stderr(std::process::Stdio::null())
                    .status();
            }
            #[cfg(not(windows))]
            {
                let _ = child.kill();
            }
            let _ = child.wait();
        }
    }
}

/// Windows: create a kill-on-close Job Object and assign the child to it.
/// The job handle is intentionally never closed - it lives exactly as long as
/// this process, so the child cannot outlive the shell even on taskkill /F.
#[cfg(windows)]
fn assign_kill_on_close_job(pid: u32) {
    use std::mem;
    use windows_sys::Win32::System::JobObjects::{
        AssignProcessToJobObject, CreateJobObjectW, JobObjectExtendedLimitInformation,
        SetInformationJobObject, JOBOBJECT_EXTENDED_LIMIT_INFORMATION,
        JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE,
    };
    use windows_sys::Win32::System::Threading::OpenProcess;

    const PROCESS_SET_QUOTA: u32 = 0x0100;
    const PROCESS_TERMINATE: u32 = 0x0001;

    unsafe {
        let job = CreateJobObjectW(std::ptr::null(), std::ptr::null());
        if job.is_null() {
            return;
        }
        let info: JOBOBJECT_EXTENDED_LIMIT_INFORMATION = mem::zeroed();
        let mut limit_info = info;
        limit_info.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        let ok = SetInformationJobObject(
            job,
            JobObjectExtendedLimitInformation,
            &limit_info as *const _ as *const core::ffi::c_void,
            mem::size_of::<JOBOBJECT_EXTENDED_LIMIT_INFORMATION>() as u32,
        );
        if ok == 0 {
            return;
        }
        let proc_handle = OpenProcess(PROCESS_SET_QUOTA | PROCESS_TERMINATE, 0, pid);
        if proc_handle.is_null() {
            return;
        }
        if AssignProcessToJobObject(job, proc_handle) != 0 {
            // Leak both handles deliberately: closing the job handle would kill
            // the child, and the process handle is a cheap one-time allocation.
        }
    }
}
