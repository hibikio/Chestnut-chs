//! The egui frontend. It only draws `lighttouch_model::Model` and calls its methods; behaviour lives in the model so
//! another toolkit could replace this module.
mod carrier;
mod controller;
mod device_frame;
mod devshot;
mod fullscreen;
mod guest;
mod home;
pub mod icons;
mod inspector;
mod keyboard;
mod licenses;
mod location;
mod network;
mod overlay;
mod prepare;
mod scaling;
mod screen_scaling;
mod settings;
mod setup;
mod sidebar;
mod states;
mod storage;
mod store;
pub mod theme;
mod tools;
mod widgets;

use eframe::egui::{self, Align2, Color32, CornerRadius, Frame, Margin, RichText, vec2};
use lighttouch_core::paths::{DataDirs, Resources};
use lighttouch_model::settings::Theme;
use lighttouch_model::{Finished, Model};
use std::sync::Arc;
use std::time::{Duration, Instant};
use theme::Palette;

#[derive(Debug, Clone, PartialEq)]
pub enum Page {
    Device,
    Settings,
    /// Open source licenses (from Settings).
    Licenses,
    /// Settings → Network.
    Network,
    /// Settings → Location (`App::location` holds its typed fields).
    Location,
    /// Settings → Carrier, or the dock's Carrier menu (devices with a modem; `App::carrier` holds its fields).
    Carrier,
    /// Settings → Screen scaling (its unsaved measure and preview choices are `App::screen_scaling`).
    ScreenScaling,
    /// The frame inspector (the guest is paused; its state is `App::inspector`).
    Inspector,
    Setup(setup::Step),
    /// Prepare from an IPSW (its step lives in `App::prepare`).
    Prepare,
    Store,
}

#[derive(Debug, Clone, PartialEq)]
pub enum Dialog {
    Stop,
    Rename {
        id: String,
        name: String,
    },
    Delete {
        id: String,
        name: String,
    },
    /// What the headphones setting changes (from Settings).
    Headphones,
    /// The mouse and keyboard controls (the sidebar's ? button).
    Controls,
    /// The window was closed while a device is being prepared or added.
    CloseWhileBusy,
    /// Remove an installed app from the running device (from its store page).
    RemoveApp {
        bundle_id: String,
        name: String,
    },
    /// Carrier: ring the running device from a number.
    CarrierCall {
        number: String,
    },
    /// Carrier: a text arrives on the running device.
    CarrierText {
        number: String,
        text: String,
    },
    /// Settings → Storage: what to do with the folder chosen for the devices.
    Library(lighttouch_model::library_move::Choice),
    /// The folder chosen for the devices isn't there (shown at start).
    MissingLibrary,
    /// Save states (states.rs): load one over the running device, delete one.
    LoadState {
        id: String,
        name: String,
    },
    DeleteState {
        id: String,
        name: String,
    },
}

pub struct App {
    pub model: Model,
    pub guest: guest::GuestView,
    pub page: Page,
    pub dialog: Option<Dialog>,
    pub fullscreen: bool,
    /// When full screen was last entered (for the hint on leaving it when its controls are hidden).
    pub fullscreen_at: Instant,
    pub palette: Palette,
    applied: Option<(Theme, bool)>,
    pub setup: setup::SetupState,
    pub prepare: prepare::PrepareState,
    pub licenses: licenses::LicenseState,
    /// The Tools panel beside the device (tools.rs).
    pub tools: tools::ToolsUi,
    pub inspector: Option<inspector::InspectorState>,
    pub controller: controller::ControllerUi,
    pub carrier: carrier::CarrierUi,
    pub location: location::LocationUi,
    pub states_ui: states::StatesUi,
    pub screen_scaling: screen_scaling::ScreenScalingState,
    /// Where the device page last put the device's room within the page: left, top, right and bottom insets in
    /// points. The Screen scaling preview predicts the device view from it.
    pub device_view_insets: Option<[f32; 4]>,
    /// When the window was minimized with the guest running (to resume on return).
    paused_for_hidden: bool,
    /// A Home press that releases itself (waking the screen).
    pulse_release: Option<Instant>,
    /// The window was closed with iOS running: close once it has shut down.
    close_after_stop: bool,
    /// The device shown last frame, to notice a switch.
    shown_device: Option<String>,
    /// Closing was confirmed during a preparation or import: close once it has cancelled.
    close_after_task: bool,
    dev_shot: Option<devshot::DevShot>,
}

/// The GPU the window draws with, read once the window has a GL context (or wgpu adapter).
static GPU: std::sync::OnceLock<String> = std::sync::OnceLock::new();

/// Open this run's app log (docs/LOGS.md) with what Chestnut and this computer are, and send panics to it too.
fn start_logging() {
    let dirs = lighttouch_model::data_dirs();
    let mut header = format!(
        "Chestnut {} (commit {}), desktop, {}\n",
        env!("CARGO_PKG_VERSION"),
        lighttouch_core::COMMIT,
        std::env::consts::OS
    );
    for (label, value) in lighttouch_core::host::describe(&dirs.root, &dirs.library()) {
        header.push_str(&format!("{label}: {value}\n"));
    }
    let t = lighttouch_core::local_time();
    header.push_str(&format!(
        "Opened {:04}-{:02}-{:02} {:02}:{:02}:{:02}",
        t.year, t.month, t.day, t.hour, t.minute, t.second
    ));
    if let Err(e) = lighttouch_core::logs::start_app_log(&dirs.logs(), &header) {
        eprintln!("Chestnut 无法在 {} 中打开日志：{e}", dirs.logs().display());
    }
    let previous = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        let thread = std::thread::current();
        lighttouch_core::app_log!("PANIC in thread {}: {info}", thread.name().unwrap_or("?"));
        previous(info);
    }));
}

/// "Vendor Renderer (version)" from the window's GL context or wgpu adapter.
fn gpu_name(cc: &eframe::CreationContext) -> Option<String> {
    #[cfg(not(target_os = "macos"))]
    if let Some(gl) = &cc.gl {
        use eframe::glow::HasContext;
        // SAFETY: the context is current while the app is created.
        let (vendor, renderer, version) = unsafe {
            (
                gl.get_parameter_string(eframe::glow::VENDOR),
                gl.get_parameter_string(eframe::glow::RENDERER),
                gl.get_parameter_string(eframe::glow::VERSION),
            )
        };
        return Some(format!("{vendor} {renderer} (OpenGL {version})"));
    }
    #[cfg(target_os = "macos")]
    if let Some(state) = &cc.wgpu_render_state {
        let info = state.adapter.get_info();
        return Some(format!("{} ({:?}, {})", info.name, info.backend, info.driver_info));
    }
    None
}

/// Whether the window can take dropped files. Windows: winit registers the drop target through OLE and panics when
/// the UI thread's COM is already multithreaded, so OLE is set up here first; if it refuses, drops are off (Choose
/// files still works) instead of Chestnut failing to open.
#[cfg(windows)]
fn drag_and_drop() -> bool {
    use windows_sys::Win32::System::Ole::OleInitialize;
    // SAFETY: called on the UI thread before the window exists; a later OleInitialize there (winit's) then succeeds.
    let result = unsafe { OleInitialize(std::ptr::null()) };
    let ok = result >= 0;
    if !ok {
        lighttouch_core::app_log!("drag and drop off: OLE refused ({result:#x})");
    }
    ok
}

#[cfg(not(windows))]
fn drag_and_drop() -> bool {
    true
}

pub fn run() -> eframe::Result {
    start_logging();
    let viewport = egui::ViewportBuilder::default()
        .with_title("Chestnut")
        .with_app_id("org.lighttouch.LightTouch")
        .with_icon(
            eframe::icon_data::from_png_bytes(include_bytes!("../../assets/icon/lighttouch.png")).unwrap_or_default(),
        )
        .with_inner_size(devshot::window_size().unwrap_or([1120.0, 780.0]))
        // The sidebar takes 268 points; narrower, the pages' cards get cramped.
        .with_min_inner_size([880.0, 600.0])
        // Files dropped on the window go to the Tools view (import, or the Files tab's folder).
        .with_drag_and_drop(drag_and_drop());
    let options = eframe::NativeOptions {
        viewport,
        centered: true,
        // Metal on macOS, where an OpenGL window is held to 60 Hz on ProMotion panels (Cargo.toml); OpenGL elsewhere.
        #[cfg(target_os = "macos")]
        renderer: eframe::Renderer::Wgpu,
        #[cfg(target_os = "linux")]
        event_loop_builder: linux_backend(),
        ..Default::default()
    };
    eframe::run_native(
        "Chestnut",
        options,
        Box::new(|cc| {
            if let Some(gpu) = gpu_name(cc) {
                lighttouch_core::app_log!("window GPU: {gpu}");
                let _ = GPU.set(gpu);
            }
            #[cfg(target_os = "linux")]
            {
                use raw_window_handle::{HasWindowHandle, RawWindowHandle};
                let backend = match cc.window_handle().map(|h| h.as_raw()) {
                    Ok(RawWindowHandle::Wayland(_)) => "Wayland",
                    Ok(RawWindowHandle::Xlib(_) | RawWindowHandle::Xcb(_)) => "X11",
                    _ => "unknown",
                };
                lighttouch_core::app_log!("window backend: {backend}");
            }
            theme::install_fonts(&cc.egui_ctx);
            egui_extras::install_image_loaders(&cc.egui_ctx);
            // The Windows single-file build unpacks its resources at a version's first start: show it doing so.
            if let Some(embedded) = Resources::pending_unpack() {
                return Ok(Box::new(Root::Unpacking(Unpacking::start(embedded, &cc.egui_ctx))));
            }
            Ok(Box::new(Root::Ready(Box::new(ready_app(&cc.egui_ctx)))))
        }),
    )
}

/// LIGHTTOUCH_BACKEND=x11 or wayland picks the windowing system on Linux; otherwise winit's choice (Wayland when the
/// session has it). On GNOME's Wayland the window draws an Adwaita-style title bar of its own; under X11 (XWayland)
/// the window manager draws its usual one, for those who prefer it.
#[cfg(target_os = "linux")]
fn linux_backend() -> Option<eframe::EventLoopBuilderHook> {
    use winit::platform::{wayland::EventLoopBuilderExtWayland, x11::EventLoopBuilderExtX11};
    match std::env::var("LIGHTTOUCH_BACKEND").ok()?.to_ascii_lowercase().as_str() {
        "x11" => Some(Box::new(|builder| {
            builder.with_x11();
        })),
        "wayland" => Some(Box::new(|builder| {
            builder.with_wayland();
        })),
        other => {
            lighttouch_core::app_log!("LIGHTTOUCH_BACKEND={other} is neither x11 nor wayland; ignored");
            None
        }
    }
}

fn ready_app(ctx: &egui::Context) -> App {
    let ctx = ctx.clone();
    let waker: lighttouch_model::Waker = Arc::new(move || ctx.request_repaint());
    let mut model = Model::new(DataDirs::new(lighttouch_core::paths::data_root()), Resources::locate(), waker);
    model.gpu = GPU.get().cloned();
    let mut app = App::new(model);
    devshot::start(&mut app);
    app
}

/// "1.2 GB", "340 MB": a transfer's sizes.
pub fn transfer_size(bytes: u64) -> String {
    if bytes >= 1_000_000_000 {
        format!("{:.1} GB", bytes as f64 / 1e9)
    } else {
        format!("{:.0} MB", (bytes as f64 / 1e6).max(if bytes > 0 { 1.0 } else { 0.0 }))
    }
}

/// Ask where to save a device file, then export the device there in the background (its right-click menu).
pub fn export_device(app: &mut App, id: &str, name: &str) {
    let file = rfd::FileDialog::new()
        .set_title(format!("导出 {name}"))
        .set_file_name(lighttouch_model::transfer::file_name(name))
        .add_filter("Chestnut 设备", &["zip"])
        .save_file();
    if let Some(file) = file {
        app.model.export_device(id, file);
    }
}

/// Ask for a device file (exported by Chestnut on any computer or phone) and add it as a new device.
pub fn import_device(app: &mut App) {
    let file = rfd::FileDialog::new().set_title("导入设备").add_filter("Chestnut 设备", &["zip"]).pick_file();
    if let Some(file) = file {
        app.model.import_device(file);
    }
}

/// Ask where to save Chestnut's logs, then save them there in the background (Settings › Diagnostics, and the
/// preparation pages).
pub fn save_logs(app: &mut App) {
    let file = rfd::FileDialog::new()
        .set_title("保存 Chestnut 的日志")
        .set_file_name(lighttouch_model::diagnostics::file_name())
        .add_filter("Zip 压缩包", &["zip"])
        .save_file();
    if let Some(file) = file {
        app.model.export_logs(file);
    }
}

/// The window's content: the app, or the first start of a single-file build unpacking its resources.
enum Root {
    Unpacking(Unpacking),
    Ready(Box<App>),
}

struct Unpacking {
    /// Payload bytes processed, of `total`.
    done: Arc<std::sync::atomic::AtomicU64>,
    total: u64,
    result: Arc<std::sync::Mutex<Option<Result<(), String>>>>,
}

impl Unpacking {
    fn start(embedded: lighttouch_core::bundle::Embedded, ctx: &egui::Context) -> Self {
        let done = Arc::new(std::sync::atomic::AtomicU64::new(0));
        let result = Arc::new(std::sync::Mutex::new(None));
        let total = embedded.len().max(1);
        let (d, r, ctx) = (done.clone(), result.clone(), ctx.clone());
        std::thread::spawn(move || {
            let outcome = embedded.unpack(&mut |n, _| {
                d.store(n, std::sync::atomic::Ordering::Relaxed);
                ctx.request_repaint();
            });
            *r.lock().unwrap() = Some(outcome.map(|_| ()));
            ctx.request_repaint();
        });
        Self { done, total, result }
    }
}

impl eframe::App for Root {
    fn logic(&mut self, ctx: &egui::Context, frame: &mut eframe::Frame) {
        if let Root::Unpacking(u) = self {
            if matches!(*u.result.lock().unwrap(), Some(Ok(()))) {
                *self = Root::Ready(Box::new(ready_app(ctx)));
            }
        }
        match self {
            Root::Ready(app) => app.logic(ctx, frame),
            Root::Unpacking(_) => theme::apply(ctx, &theme::DARK),
        }
    }

    fn ui(&mut self, ui: &mut egui::Ui, frame: &mut eframe::Frame) {
        let u = match self {
            Root::Ready(app) => return app.ui(ui, frame),
            Root::Unpacking(u) => u,
        };
        let p = theme::DARK;
        let error = u.result.lock().unwrap().as_ref().and_then(|r| r.as_ref().err().cloned());
        let fraction = u.done.load(std::sync::atomic::Ordering::Relaxed) as f32 / u.total as f32;
        egui::CentralPanel::default().frame(Frame::new().fill(p.background)).show(ui, |ui| {
            ui.vertical_centered(|ui| {
                ui.add_space(ui.available_height() * 0.38);
                ui.label(RichText::new("正在准备 Chestnut").font(theme::headline()));
                ui.add_space(12.0);
                match error {
                    Some(e) => {
                        ui.label(RichText::new(format!("Chestnut 无法解包其文件：{e}")).color(p.error));
                    }
                    None => {
                        ui.label(
                            RichText::new("正在解包此版本所需的文件。每个版本只需一次。").color(p.on_surface_variant),
                        );
                        ui.add_space(16.0);
                        widgets::progress(ui, &p, Some(fraction), 320.0);
                        ui.add_space(8.0);
                        ui.label(RichText::new(format!("{:.0}%", fraction * 100.0)).color(p.on_surface_variant));
                    }
                }
            });
        });
    }

    fn on_exit(&mut self, gl: Option<&eframe::glow::Context>) {
        if let Root::Ready(app) = self {
            app.on_exit(gl);
        }
    }
}

impl App {
    pub fn new(mut model: Model) -> Self {
        let mut page = devshot::start_page().unwrap_or(if model.devices.is_empty() {
            Page::Setup(setup::Step::Welcome)
        } else {
            Page::Device
        });
        // As on Android: a preparation Chestnut closed during comes back ready to run again.
        let mut prepare = prepare::PrepareState::default();
        if let Some(request) = model.interrupted.take() {
            if prepare.resume(request) {
                page = Page::Prepare;
            }
        }
        let dialog = model.missing_library.is_some().then_some(Dialog::MissingLibrary);
        Self {
            model,
            guest: guest::GuestView::default(),
            page,
            dialog,
            fullscreen: false,
            fullscreen_at: Instant::now(),
            palette: theme::DARK,
            applied: None,
            setup: setup::SetupState::default(),
            prepare,
            licenses: licenses::LicenseState::default(),
            tools: tools::ToolsUi::default(),
            inspector: None,
            controller: controller::ControllerUi::default(),
            carrier: carrier::CarrierUi::default(),
            location: Default::default(),
            states_ui: Default::default(),
            screen_scaling: Default::default(),
            device_view_insets: None,
            paused_for_hidden: false,
            pulse_release: None,
            close_after_stop: false,
            shown_device: None,
            close_after_task: false,
            dev_shot: devshot::DevShot::from_env(),
        }
    }

    fn apply_theme(&mut self, ctx: &egui::Context) {
        let dark = match self.model.settings.theme {
            Theme::Dark => true,
            Theme::Light => false,
            Theme::System => ctx.system_theme().is_none_or(|t| t == egui::Theme::Dark),
        };
        let key = (self.model.settings.theme, dark);
        if self.applied != Some(key) {
            self.palette = if dark { theme::DARK } else { theme::LIGHT };
            theme::apply(ctx, &self.palette);
            // The title bar Chestnut draws itself on GNOME's Wayland follows the app's theme too.
            #[cfg(target_os = "linux")]
            if self.applied.is_none_or(|(old, _)| old != self.model.settings.theme) {
                ctx.send_viewport_cmd(egui::ViewportCommand::SetTheme(match self.model.settings.theme {
                    Theme::Dark => egui::SystemTheme::Dark,
                    Theme::Light => egui::SystemTheme::Light,
                    Theme::System => egui::SystemTheme::SystemDefault,
                }));
            }
            self.applied = Some(key);
        }
    }

    /// Press Home briefly (wakes the screen like a tap on the Home button).
    pub fn pulse_home(&mut self) {
        self.guest.set_button(&mut self.model, guest::ButtonControl::Wake, device_frame::HOME, true);
        self.pulse_release = Some(Instant::now() + Duration::from_millis(100));
    }

    /// Closing the window asks first while a device is being prepared or added (closing cancels it), and shuts iOS
    /// down first (like holding the power button), then closes.
    fn handle_close(&mut self, ctx: &egui::Context) {
        let requested = ctx.input(|i| i.viewport().close_requested());
        if self.close_after_task {
            if self.model.busy().is_none() {
                self.close_after_task = false;
                ctx.send_viewport_cmd(egui::ViewportCommand::Close);
            }
            if requested {
                ctx.send_viewport_cmd(egui::ViewportCommand::CancelClose);
            }
            return;
        }
        if requested && self.model.busy().is_some() {
            ctx.send_viewport_cmd(egui::ViewportCommand::CancelClose);
            self.dialog = Some(Dialog::CloseWhileBusy);
            return;
        }
        if requested && self.model.any_running() {
            ctx.send_viewport_cmd(egui::ViewportCommand::CancelClose);
            if !self.close_after_stop {
                // A device installing an app stops once iOS has finished with it.
                self.model.stop_all();
                self.close_after_stop = true;
                {
                    let n = self.model.running().len();
                    let what = match (&self.model.session, n) {
                        (Some(s), 1) => s.name.clone(),
                        _ => format!("{n} 台设备"),
                    };
                    self.model.notice = Some((format!("正在关闭{what}，随后退出…"), Instant::now()));
                }
            }
        }
        if self.close_after_stop && !self.model.any_running() {
            ctx.send_viewport_cmd(egui::ViewportCommand::Close);
        }
    }

    fn background_work(&mut self, ctx: &egui::Context) {
        let was_active = self.model.session_active();
        self.model.tick();
        // Another device shown (selected in the sidebar, which may leave the last one running in the background): its
        // picture is its own, never the last device's.
        let shown = self.model.current().map(|d| d.id.clone());
        let switched = shown != self.shown_device;
        self.shown_device = shown;
        if switched {
            self.guest.clear();
        }
        if was_active && !self.model.session_active() {
            self.guest.clear();
            if self.fullscreen {
                self.set_fullscreen(ctx, false);
            }
        }
        self.guest.update(ctx, &mut self.model);
        // At rest the device stands upright the way it's shown (tilt.rs): sent once it runs and whenever it's turned,
        // while nothing else is moving it.
        let resting = !self.model.gamepads.holds_motion() && !self.model.session.as_ref().is_some_and(|s| s.tilting());
        if resting {
            let rotation = self.model.settings.rotation;
            if let Some(session) = &mut self.model.session {
                session.rest(rotation);
            }
        }
        if let Some(at) = self.pulse_release {
            if Instant::now() >= at {
                self.pulse_release = None;
                self.guest.set_button(&mut self.model, guest::ButtonControl::Wake, device_frame::HOME, false);
            } else {
                ctx.request_repaint_after(Duration::from_millis(20));
            }
        }
        if let Some(finished) = self.model.take_finished() {
            match finished {
                Finished::DeviceAdded { id, name, timings } => {
                    if matches!(self.page, Page::Setup(_) | Page::Prepare) {
                        // Watched to the end: the new device comes on screen to start, and one running there carries
                        // on in the background. Left to run on its own, it doesn't take the screen or the selection
                        // from the device the user moved to.
                        self.model.select(&id);
                        self.setup.added = Some(name);
                        self.setup.timings = timings;
                        self.page = Page::Setup(setup::Step::Done);
                        self.prepare = prepare::PrepareState::default();
                    } else {
                        self.model.notice = Some((format!("{name} 已就绪"), Instant::now()));
                    }
                }
                Finished::DeviceExported { name, path, bytes, .. } => {
                    self.model.notice = Some((
                        format!("已将 {name} 导出到 {}（{}）", path.display(), transfer_size(bytes)),
                        Instant::now(),
                    ));
                }
                Finished::DeviceImported { name, selected, .. } => {
                    if selected {
                        self.page = Page::Device;
                    }
                    let text = if selected { format!("{name} 已就绪") } else { format!("已添加 {name}") };
                    self.model.notice = Some((text, Instant::now()));
                }
                Finished::Failed { activity: activity @ lighttouch_model::Activity::Exporting { .. }, message }
                | Finished::Failed { activity: activity @ lighttouch_model::Activity::Importing(_), message } => {
                    let exporting = matches!(activity, lighttouch_model::Activity::Exporting { .. });
                    if message == "已取消" {
                        let what = if exporting { "导出" } else { "导入" };
                        self.model.notice = Some((format!("{what}已取消"), Instant::now()));
                    } else if exporting {
                        self.model.error = Some(format!("无法导出设备：{message}"));
                    } else {
                        self.model.error = Some(format!("无法导入设备：{message}"));
                    }
                }
                Finished::LibraryMoved { to, .. } => {
                    self.model.notice = Some((format!("你的设备现在位于 {}", to.display()), Instant::now()));
                }
                Finished::Failed { activity: lighttouch_model::Activity::MovingLibrary { .. }, message } => {
                    if message == "已取消" {
                        self.model.notice = Some(("已取消移动；设备仍在原处".into(), Instant::now()));
                    } else {
                        self.model.error = Some(format!("无法移动设备：{message}。它们仍在原处。"));
                    }
                }
                Finished::Failed { activity: lighttouch_model::Activity::Preparing(_), message } => {
                    // Shown on the Prepare page; elsewhere also as a banner, without leaving the page.
                    if self.page != Page::Prepare {
                        self.model.error = Some(message.clone());
                    }
                    self.prepare.error = Some(message);
                    self.prepare.step = prepare::Step::Progress;
                }
            }
        }
        // Pause while minimized, resume on return. As on Android, not while apps install (a paused guest never
        // answers the installer): it pauses once the queue is done.
        let minimized = ctx.input(|i| i.viewport().minimized.unwrap_or(false));
        if self.model.settings.pause_when_hidden {
            if minimized && !self.paused_for_hidden && !self.model.store.installing() {
                self.paused_for_hidden = self.model.set_hidden(true);
            } else if !minimized && self.paused_for_hidden {
                self.paused_for_hidden = false;
                self.model.set_hidden(false);
            }
        }
        // Keep progress and timers moving without a busy loop.
        if self.model.busy().is_some() || self.model.session.is_some() || self.model.notice.is_some() {
            ctx.request_repaint_after(Duration::from_millis(250));
        }
    }

    pub fn set_fullscreen(&mut self, ctx: &egui::Context, on: bool) {
        if on && !self.fullscreen {
            self.fullscreen_at = Instant::now();
        }
        self.fullscreen = on;
        ctx.send_viewport_cmd(egui::ViewportCommand::Fullscreen(on));
    }

    /// An export or import running: its progress, with Cancel. Nothing else can be done meanwhile but wait.
    fn transfer_dialog(&mut self, ctx: &egui::Context) {
        let Some((activity, progress)) = self.model.busy() else { return };
        let Some(title) = lighttouch_model::transfer::title(activity) else { return };
        let exporting = matches!(activity, lighttouch_model::Activity::Exporting { .. });
        let icon = match activity {
            lighttouch_model::Activity::MovingLibrary { .. } => icons::HARD_DRIVES,
            _ if exporting => icons::UPLOAD,
            _ => icons::DOWNLOAD,
        };
        let cancelled = self.model.task_cancelled();
        let p = self.palette;
        let modal =
            egui::Modal::new(egui::Id::unique("transfer")).backdrop_color(Color32::from_black_alpha(140)).frame(
                Frame::new()
                    .fill(p.container_high)
                    .corner_radius(CornerRadius::same(theme::radius::DOCK))
                    .inner_margin(Margin::same(24)),
            );
        modal.show(ctx, |ui| {
            ui.set_width(380.0);
            ui.label(widgets::icon_text(icon, 26.0).color(p.primary));
            ui.add_space(6.0);
            ui.label(RichText::new(title).font(theme::title()));
            ui.add_space(10.0);
            widgets::progress(ui, &p, progress.fraction(), ui.available_width());
            ui.add_space(6.0);
            let status = if cancelled {
                "正在取消…".to_string()
            } else if progress.total > 0 {
                format!("{} · {} / {}", progress.phase, transfer_size(progress.done), transfer_size(progress.total))
            } else if progress.phase.is_empty() {
                "正在启动…".to_string()
            } else {
                format!("{}…", progress.phase)
            };
            ui.label(widgets::muted(&p, status));
            ui.add_space(16.0);
            widgets::dialog_buttons(ui, |ui| {
                if ui.add_enabled_ui(!cancelled, |ui| widgets::text_button(ui, &p, "取消")).inner.clicked() {
                    self.model.cancel_task();
                }
            });
        });
    }

    fn dialogs(&mut self, ctx: &egui::Context) {
        let Some(dialog) = self.dialog.clone() else {
            self.transfer_dialog(ctx);
            return;
        };
        let p = self.palette;
        let mut close = false;
        let modal = egui::Modal::new(egui::Id::unique("dialog")).backdrop_color(Color32::from_black_alpha(140)).frame(
            Frame::new()
                .fill(p.container_high)
                .corner_radius(CornerRadius::same(theme::radius::DOCK))
                .inner_margin(Margin::same(24)),
        );
        let response = modal.show(ctx, |ui| {
            ui.set_width(360.0);
            match dialog {
                // Stop already asked for and iOS hasn't finished: end it now instead of waiting out the deadline.
                Dialog::Stop if self.model.session.as_ref().is_some_and(|s| s.stopping()) => {
                    let name = self.model.session.as_ref().map(|s| s.name.clone()).unwrap_or_default();
                    ui.label(widgets::icon_text(icons::POWER, 26.0).color(theme::DANGER));
                    ui.add_space(6.0);
                    ui.label(RichText::new(format!("强制停止 {name}？")).font(theme::title()));
                    ui.add_space(4.0);
                    ui.label(widgets::muted(
                        &p,
                        "iOS 尚未完成关机。强制停止会立即结束，就像拔掉电池：未保存的内容会丢失，下次启动会先检查设备存储。",
                    ));
                    ui.add_space(16.0);
                    widgets::dialog_buttons(ui, |ui| {
                        if widgets::danger(ui, "强制停止").clicked() {
                            self.model.force_stop();
                            close = true;
                        }
                        if widgets::text_button(ui, &p, "继续等待").clicked() {
                            close = true;
                        }
                    });
                }
                // iOS is installing an app: a shutdown would wait for it, so the only way out now is Force stop.
                Dialog::Stop if self.model.installing_on_screen() => {
                    let name = self.model.session.as_ref().map(|s| s.name.clone()).unwrap_or_default();
                    ui.label(widgets::icon_text(icons::POWER, 26.0).color(theme::DANGER));
                    ui.add_space(6.0);
                    ui.label(RichText::new(format!("强制停止 {name}？")).font(theme::title()));
                    ui.add_space(4.0);
                    ui.label(widgets::muted(
                        &p,
                        "iOS 正在安装应用，安装完成前无法关机。强制停止会立即结束，就像拔掉电池：正在安装的应用会丢失，其他未保存的内容也会丢失，下次启动会先检查设备存储。",
                    ));
                    ui.add_space(16.0);
                    widgets::dialog_buttons(ui, |ui| {
                        if widgets::danger(ui, "强制停止").clicked() {
                            self.model.force_stop();
                            close = true;
                        }
                        if widgets::text_button(ui, &p, "继续安装").clicked() {
                            close = true;
                        }
                    });
                }
                Dialog::Stop => {
                    let name = self.model.session.as_ref().map(|s| s.name.clone()).unwrap_or_default();
                    ui.label(widgets::icon_text(icons::POWER, 26.0).color(p.primary));
                    ui.add_space(6.0);
                    ui.label(RichText::new(format!("停止 {name}？")).font(theme::title()));
                    ui.add_space(4.0);
                    ui.label(widgets::muted(
                        &p,
                        "iOS 会像按住电源键一样关机：应用关闭，设备断电。你的应用和数据都会保留。",
                    ));
                    ui.add_space(16.0);
                    widgets::dialog_buttons(ui, |ui| {
                        if widgets::danger(ui, "关机").clicked() {
                            self.model.stop();
                            close = true;
                        }
                        if widgets::text_button(ui, &p, "取消").clicked() {
                            close = true;
                        }
                    });
                }
                Dialog::Rename { id, mut name } => {
                    ui.label(RichText::new("重命名设备").font(theme::title()));
                    ui.add_space(10.0);
                    let edit = ui.add(egui::TextEdit::singleline(&mut name).desired_width(f32::INFINITY).margin(vec2(10.0, 8.0)));
                    if !edit.has_focus() && !edit.lost_focus() {
                        edit.request_focus();
                    }
                    let fits = lighttouch_catalog::catalog::fits_device_name(&name) && !name.trim().is_empty();
                    let submit = edit.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter));
                    ui.add_space(16.0);
                    let mut save = false;
                    widgets::dialog_buttons(ui, |ui| {
                        save = widgets::primary_enabled(ui, &p, "保存", fits).clicked();
                        if widgets::text_button(ui, &p, "取消").clicked() {
                            close = true;
                        }
                    });
                    if (save || submit) && fits {
                        self.model.rename(&id, &name);
                        close = true;
                    } else if !close {
                        self.dialog = Some(Dialog::Rename { id, name });
                    }
                }
                Dialog::Headphones => {
                    ui.label(widgets::icon_text(icons::HEADPHONES, 26.0).color(p.primary));
                    ui.add_space(6.0);
                    ui.label(RichText::new("耳机或扬声器").font(theme::title()));
                    ui.add_space(4.0);
                    ui.label(widgets::muted(&p, "使用耳机时，iOS 以立体声原样播放游戏和音乐。"));
                    ui.add_space(8.0);
                    ui.label(widgets::muted(
                        &p,
                        "使用扬声器时，iOS 会针对设备的小型内置扬声器重塑声音：单声道、削减低频，并用限幅器加以保护。该处理在模拟的 CPU 上运行，因此游戏会稍慢，声音也更接近老式 iPod 的扬声器，而非你电脑的扬声器。",
                    ));
                    ui.add_space(16.0);
                    widgets::dialog_buttons(ui, |ui| {
                        if widgets::text_button(ui, &p, "好").clicked() {
                            close = true;
                        }
                    });
                }
                Dialog::Controls => {
                    #[cfg(target_os = "macos")]
                    const ALT: &str = "Option";
                    #[cfg(not(target_os = "macos"))]
                    const ALT: &str = "Alt";
                    ui.label(widgets::icon_text(icons::KEYBOARD, 26.0).color(p.primary));
                    ui.add_space(6.0);
                    ui.label(RichText::new("鼠标和键盘").font(theme::title()));
                    ui.add_space(4.0);
                    ui.label(widgets::muted(&p, "鼠标就是设备屏幕上的手指。"));
                    ui.add_space(12.0);
                    // While keys type into iOS the device shortcuts take Ctrl.
                    let m = if keyboard::typing_now(&self.model) { format!("{}+", keyboard::MODIFIER) } else { String::new() };
                    let rows: [(String, &str); 11] = [
                        ("点击".into(), "轻点"),
                        ("拖动".into(), "滑动或滚动"),
                        (format!("{ALT} + 拖动"), "双指捏合或旋转"),
                        (format!("{ALT} + Shift + 拖动"), "双指一起移动"),
                        ("文字输入".into(), "在支持的情况下输入到 iOS 文本框；F2 切换"),
                        (format!("{m}H"), "Home 键"),
                        (format!("{m}P"), "睡眠/唤醒键"),
                        (format!("{m}+  {m}−"), "音量加/减"),
                        (format!("{m}方向键"), "倾斜设备"),
                        ("F11".into(), "全屏（进入/退出）"),
                        ("Esc".into(), "退出全屏"),
                    ];
                    egui::Grid::new("控制").num_columns(2).spacing([16.0, 8.0]).show(ui, |ui| {
                        for (keys, action) in rows {
                            widgets::key_cap(ui, &p, &keys);
                            ui.label(action);
                            ui.end_row();
                        }
                    });
                    ui.add_space(8.0);
                    ui.label(widgets::muted(&p, "也可以使用触摸屏。倾斜可在「设置」中关闭。支持输入的设备默认开启文字输入，此时这些快捷键需加 Ctrl；按 F2 或设备下方的「键盘」按钮可切换。"));
                    ui.add_space(16.0);
                    widgets::dialog_buttons(ui, |ui| {
                        if widgets::text_button(ui, &p, "好").clicked() {
                            close = true;
                        }
                    });
                }
                Dialog::CloseWhileBusy => {
                    let preparing = match self.model.busy() {
                        Some((lighttouch_model::Activity::Preparing(id), _)) => Some(
                            lighttouch_catalog::catalog::Catalog::get()
                                .find(id)
                                .map(|f| format!("{} · iOS {}", f.device_name(), f.label()))
                                .unwrap_or_else(|| id.clone()),
                        ),
                        Some(_) => None,
                        None => {
                            close = true;
                            None
                        }
                    };
                    let transfer = self.model.busy().and_then(|(a, _)| lighttouch_model::transfer::title(a));
                    ui.label(widgets::icon_text(icons::WARNING, 26.0).color(theme::WARNING));
                    ui.add_space(6.0);
                    let (title, body) = match (&preparing, transfer) {
                        (Some(what), _) => (
                            format!("仍在准备{what}"),
                            "关闭 Chestnut 会中止。之后可以重新准备，下载会从中断处继续。",
                        ),
                        (None, Some(what)) if matches!(self.model.busy(), Some((lighttouch_model::Activity::MovingLibrary { .. }, _))) => (
                            format!("仍在{}", what[..1].to_lowercase() + &what[1..]),
                            "关闭 Chestnut 会中止，设备会保持原样：之后可以再次移动。",
                        ),
                        (None, Some(what)) => (
                            format!("仍在{}", what[..1].to_lowercase() + &what[1..]),
                            "关闭 Chestnut 会中止，且不会保留任何内容：之后可以重新开始。",
                        ),
                        (None, None) => ("仍在准备设备".to_string(), "关闭 Chestnut 会中止。"),
                    };
                    ui.label(RichText::new(title).font(theme::title()));
                    ui.add_space(4.0);
                    ui.label(widgets::muted(&p, body));
                    ui.add_space(16.0);
                    widgets::dialog_buttons(ui, |ui| {
                        if widgets::danger(ui, "停止并关闭").clicked() {
                            self.model.cancel_task();
                            self.close_after_task = true;
                            close = true;
                        }
                        if widgets::text_button(ui, &p, "继续").clicked() {
                            close = true;
                        }
                    });
                }
                Dialog::Delete { id, name } => {
                    ui.label(widgets::icon_text(icons::TRASH, 26.0).color(theme::DANGER));
                    ui.add_space(6.0);
                    ui.label(RichText::new(format!("删除 {name}？")).font(theme::title()));
                    ui.add_space(4.0);
                    ui.label(widgets::muted(&p, "它的应用、设置和数据将从此电脑上移除，且无法撤销。"));
                    ui.add_space(16.0);
                    widgets::dialog_buttons(ui, |ui| {
                        if widgets::danger(ui, "删除").clicked() {
                            self.model.remove(&id);
                            close = true;
                            // As on Android: straight to adding another, past the welcome.
                            if self.model.devices.is_empty() {
                                prepare::open(self);
                            }
                        }
                        if widgets::text_button(ui, &p, "取消").clicked() {
                            close = true;
                        }
                    });
                }
                Dialog::LoadState { id, name } => close = states::load_dialog(self, ui, &id, &name),
                Dialog::DeleteState { id, name } => close = states::delete_dialog(self, ui, &id, &name),
                Dialog::CarrierCall { mut number } => {
                    if carrier::call_dialog(self, ui, &mut number) {
                        close = true;
                    } else if matches!(self.dialog, Some(Dialog::CarrierCall { .. })) {
                        self.dialog = Some(Dialog::CarrierCall { number });
                    }
                }
                Dialog::CarrierText { mut number, mut text } => {
                    if carrier::text_dialog(self, ui, &mut number, &mut text) {
                        close = true;
                    } else if matches!(self.dialog, Some(Dialog::CarrierText { .. })) {
                        self.dialog = Some(Dialog::CarrierText { number, text });
                    }
                }
                Dialog::Library(choice) => {
                    close = storage::choice_dialog(self, ui, &choice);
                }
                Dialog::MissingLibrary => {
                    // "选择其他" puts the next question in its place.
                    close = storage::missing_dialog(self, ui) && matches!(self.dialog, Some(Dialog::MissingLibrary));
                }
                Dialog::RemoveApp { bundle_id, name } => {
                    ui.label(widgets::icon_text(icons::TRASH, 26.0).color(theme::DANGER));
                    ui.add_space(6.0);
                    ui.label(RichText::new(format!("移除 {name}？")).font(theme::title()));
                    ui.add_space(4.0);
                    ui.label(widgets::muted(
                        &p,
                        "该应用及其数据将从设备上删除。你可以从经典商店重新安装。",
                    ));
                    ui.add_space(16.0);
                    widgets::dialog_buttons(ui, |ui| {
                        if widgets::danger(ui, "移除").clicked() {
                            self.model.store.remove(&bundle_id);
                            close = true;
                        }
                        if widgets::text_button(ui, &p, "取消").clicked() {
                            close = true;
                        }
                    });
                }
            }
        });
        if close || response.should_close() {
            self.dialog = None;
        }
    }

    fn notices(&mut self, ctx: &egui::Context) {
        let p = self.palette;
        if let Some((text, _)) = &self.model.notice {
            egui::Area::new(egui::Id::unique("notice"))
                .anchor(Align2::CENTER_BOTTOM, vec2(0.0, -28.0))
                .order(egui::Order::Tooltip)
                .show(ctx, |ui| {
                    Frame::new()
                        .fill(p.container_highest)
                        .corner_radius(CornerRadius::same(theme::radius::ROW))
                        .inner_margin(Margin::symmetric(16, 10))
                        .shadow(ctx.global_style().visuals.popup_shadow)
                        .show(ui, |ui| ui.label(RichText::new(text.as_str()).color(p.on_surface)));
                });
        }
        // The device page shows errors in its header (home.rs).
        let in_header = !self.fullscreen && matches!(self.page, Page::Device);
        if let Some(error) = self.model.error.clone().filter(|_| !in_header) {
            let mut dismiss = false;
            egui::Area::new(egui::Id::unique("error"))
                .anchor(Align2::CENTER_TOP, vec2(if self.fullscreen { 0.0 } else { 140.0 }, 72.0))
                .order(egui::Order::Foreground)
                .show(ctx, |ui| {
                    Frame::new()
                        .fill(p.error_container)
                        .corner_radius(CornerRadius::same(theme::radius::ROW))
                        .inner_margin(Margin::symmetric(14, 10))
                        .show(ui, |ui| {
                            ui.set_max_width(560.0);
                            ui.horizontal(|ui| {
                                ui.label(widgets::icon_text(icons::WARNING, 18.0).color(p.on_error_container));
                                ui.add(egui::Label::new(RichText::new(&error).color(p.on_error_container)).wrap());
                                if widgets::icon_button_sized(ui, &p, icons::CLOSE, "忽略", 28.0, true).clicked() {
                                    dismiss = true;
                                }
                            });
                        });
                });
            if dismiss {
                self.model.dismiss_error();
            }
        }
    }
}

impl eframe::App for App {
    fn logic(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        // Before the frame's root Ui exists, so it picks up a changed theme.
        self.apply_theme(ctx);
        self.background_work(ctx);
        self.handle_close(ctx);
        devshot::tick(self, ctx);
    }

    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        // F11 goes in and out of full screen (in only with a device on, like the dock's button). Key bindings can't
        // take it, so it always leaves, even with the controls hidden and a mouse-look preset holding Esc.
        let f11 = ctx.input(|i| {
            i.events.iter().any(|e| {
                matches!(e, egui::Event::Key { key: egui::Key::F11, pressed: true, repeat: false, modifiers, .. }
                    if modifiers.is_none())
            })
        });
        // F2 switches the keyboard between typing into iOS and the device shortcuts.
        let f2 = ctx.input(|i| {
            i.events.iter().any(|e| {
                matches!(e, egui::Event::Key { key: egui::Key::F2, pressed: true, repeat: false, modifiers, .. }
                    if modifiers.is_none())
            })
        });
        if f2 && self.model.session.is_some() && !self.controller.listening() {
            keyboard::toggle(self);
        }
        if f11 && !self.controller.listening() && (self.fullscreen || self.model.session.is_some()) {
            self.set_fullscreen(&ctx, !self.fullscreen);
        }
        if self.fullscreen {
            fullscreen::show(self, ui);
        } else {
            sidebar::show(self, ui);
            // Files dropped on the window: imported into the device on screen (or copied into the Files tab's folder).
            let dropped: Vec<std::path::PathBuf> =
                ctx.input(|i| i.raw.dropped_files.iter().map(|f| f.path().to_path_buf()).collect());
            if !dropped.is_empty() && matches!(self.page, Page::Device) {
                tools::dropped(self, dropped);
            }
            if let Some(tab) = self.tools.pending.take() {
                tools::toggle(self, &ctx, Some(tab));
            }
            if self.tools.open && matches!(self.page, Page::Device) {
                tools::panel(self, ui);
            }
            let p = self.palette;
            egui::CentralPanel::default().frame(Frame::new().fill(p.background)).show(ui, |ui| {
                match self.page.clone() {
                    Page::Device => home::show(self, ui),
                    Page::Settings => settings::show(self, ui),
                    Page::Licenses => licenses::show(self, ui),
                    Page::Network => network::show(self, ui),
                    Page::Location => location::show(self, ui),
                    Page::Carrier => carrier::show(self, ui),
                    Page::ScreenScaling => screen_scaling::show(self, ui),
                    Page::Inspector => inspector::show(self, ui),
                    Page::Setup(step) => setup::show(self, ui, step),
                    Page::Prepare => prepare::show(self, ui),
                    Page::Store => store::show(self, ui),
                }
            });
        }
        states::panel(self, &ctx);
        self.dialogs(&ctx);
        self.notices(&ctx);
        controller::window(self, &ctx);
    }

    fn on_exit(&mut self, _gl: Option<&eframe::glow::Context>) {
        // Ask a running iOS to shut down cleanly; its worker finishes on its own.
        self.model.stop();
    }
}
