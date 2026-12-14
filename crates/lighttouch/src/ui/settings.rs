//! Settings: grouped cards like the Android app's settings screen.
use super::{App, Dialog, Page, icons, overlay, theme, widgets};
use eframe::egui::{self, RichText, Ui};
use lighttouch_model::session::Phase;
use lighttouch_model::settings::{Corner, OverlayGraph, OverlayLevel, Theme};
use lighttouch_model::typing::KeyboardMode;

pub fn show(app: &mut App, ui: &mut Ui) {
    let p = app.palette;
    egui::ScrollArea::vertical().auto_shrink([false, false]).show(ui, |ui| {
        ui.add_space(18.0);
        let width = (ui.available_width() - 48.0).clamp(200.0, 640.0);
        let margin = ((ui.available_width() - width) / 2.0).max(24.0);
        egui::Frame::new().inner_margin(egui::Margin::symmetric(margin as i8, 0)).show(ui, |ui| {
            ui.set_max_width(width);
            ui.horizontal(|ui| {
                if widgets::icon_button(ui, &p, icons::BACK, "返回").clicked() {
                    app.page = Page::Device;
                }
                ui.label(RichText::new("设置").font(theme::headline()));
            });
            let before = app.model.settings.clone();
            let recording = app.model.recording_status();
            let running = app.model.session.as_ref().is_some_and(|s| matches!(s.phase, Phase::Running));
            let mut toggle_recording = false;
            let exporting = app.model.exporting_logs();
            let mut export_logs = false;
            let mut open_scaling = false;
            let scaling_summary = super::screen_scaling::summary(app);
            let settings = &mut app.model.settings;

            widgets::section(ui, &p, "显示");
            widgets::card(ui, &p, |ui| {
                widgets::setting_row(ui, &p, icons::SUN, "主题", "", |ui| {
                    widgets::segmented(
                        ui,
                        &p,
                        &mut settings.theme,
                        &[(Theme::System, "跟随系统"), (Theme::Dark, "深色"), (Theme::Light, "浅色")],
                    );
                });
                widgets::setting_row(ui, &p, icons::MONITOR, "屏幕缩放", &scaling_summary, |ui| {
                    if widgets::tonal(ui, &p, "打开").clicked() {
                        open_scaling = true;
                    }
                });
                widgets::setting_row(
                    ui,
                    &p,
                    icons::PHONE,
                    "显示设备外观",
                    "在屏幕外画出 iPod、iPhone 或 iPad 的机身",
                    |ui| {
                        widgets::switch(ui, &p, &mut settings.device_frame);
                    },
                );
                widgets::setting_row(
                    ui,
                    &p,
                    icons::FULLSCREEN,
                    "全屏时显示控制条",
                    "底部显示音量、主屏幕、睡眠/唤醒和更多按钮。关闭后按 Esc 或 F11 退出全屏",
                    |ui| {
                        widgets::switch(ui, &p, &mut settings.fullscreen_controls);
                    },
                );
            });

            widgets::section(ui, &p, "控制");
            widgets::card(ui, &p, |ui| {
                #[cfg(target_os = "macos")]
                const MOUSE: &str = "单击即轻点；按住 Option 拖动可捏合或旋转，加按 Shift 可双指平移。F11 切换全屏；下方键盘设置决定其他按键的作用";
                #[cfg(not(target_os = "macos"))]
                const MOUSE: &str = "单击即轻点；按住 Alt 拖动可捏合或旋转，加按 Shift 可双指平移。F11 切换全屏；下方键盘设置决定其他按键的作用";
                widgets::setting_row(ui, &p, icons::INFO, "鼠标与键盘", MOUSE, |_| {});
                let mut open_controller = false;
                widgets::setting_row(
                    ui,
                    &p,
                    super::controller::GAME_CONTROLLER,
                    "手柄与按键映射",
                    "用游戏手柄或键盘游玩：轻点、屏幕摇杆、指针、倾斜以及手柄体感",
                    |ui| {
                        if widgets::tonal(ui, &p, "打开").clicked() {
                            open_controller = true;
                        }
                    },
                );
                if open_controller {
                    app.controller.open = true;
                }
                widgets::setting_row(
                    ui,
                    &p,
                    icons::KEYBOARD,
                    "键盘",
                    "文字输入会进入 iOS 中当前获得焦点的输入框（iPod touch 2G、4G，iPhone 4，iPad），快捷键则使用 Ctrl。按 F2 切换。当它作为 USB 键盘使用时，iOS 会暂时隐藏屏幕键盘",
                    |ui| {
                        widgets::segmented(
                            ui,
                            &p,
                            &mut settings.keyboard_mode,
                            &[(KeyboardMode::Typing, "文字输入"), (KeyboardMode::Shortcuts, "快捷键")],
                        );
                    },
                );
                widgets::setting_row(
                    ui,
                    &p,
                    icons::KEYBOARD,
                    "用方向键控制倾斜",
                    "让设备向左或向右倾斜，并用上、下键前后俯仰，适合靠倾斜操控的游戏",
                    |ui| {
                        widgets::switch(ui, &p, &mut settings.tilt);
                    },
                );
                widgets::setting_row(
                    ui,
                    &p,
                    icons::CAMERA,
                    "截图按钮",
                    "在设备下方的控制条中加入截图按钮。全屏的“更多”菜单里始终有它",
                    |ui| {
                        widgets::switch(ui, &p, &mut settings.screenshot_button);
                    },
                );
                widgets::setting_row(
                    ui,
                    &p,
                    icons::FLOPPY,
                    "快照按钮",
                    "在设备名称旁和全屏的“更多”菜单中显示快照按钮：可保存正在运行的设备，之后载入快照即可从那一刻继续",
                    |ui| {
                        widgets::switch(ui, &p, &mut settings.states_button);
                    },
                );
            });

            widgets::section(ui, &p, "音频");
            widgets::card(ui, &p, |ui| {
                widgets::setting_row(
                    ui,
                    &p,
                    icons::HEADPHONES,
                    "已插入耳机",
                    "像插着耳机一样输出立体声；关闭则通过设备扬声器播放。下次启动设备时生效",
                    |ui| {
                        widgets::switch(ui, &p, &mut settings.headphones);
                        if widgets::icon_button(ui, &p, icons::INFO, "关于此设置").clicked() {
                            app.dialog = Some(Dialog::Headphones);
                        }
                    },
                );
                widgets::setting_row(ui, &p, icons::VOLUME_UP, "静音", "让设备静音但不暂停", |ui| {
                    widgets::switch(ui, &p, &mut settings.muted);
                });
                widgets::setting_row(
                    ui,
                    &p,
                    icons::MICROPHONE,
                    "麦克风",
                    "iOS 应用可以从这台电脑的麦克风录音，只在应用录音时开启。支持 iPhone 3GS、iPhone 4、iPod touch 4G 和 iPad",
                    |ui| {
                        widgets::switch(ui, &p, &mut settings.microphone);
                    },
                );
            });

            widgets::section(ui, &p, "连接");
            let network = app.model.settings.network.summary();
            widgets::card(ui, &p, |ui| {
                widgets::setting_row(ui, &p, icons::GLOBE, "网络", &network, |ui| {
                    if widgets::tonal(ui, &p, "打开").clicked() {
                        app.page = Page::Network;
                    }
                });
                let location = super::location::summary(app.model.settings.location);
                widgets::setting_row(ui, &p, icons::MAP_PIN, "位置", &location, |ui| {
                    if widgets::tonal(ui, &p, "打开").clicked() {
                        super::location::open(app);
                    }
                });
                super::carrier::settings_row(app, ui);
            });
            let settings = &mut app.model.settings;

            // Pausing and how the emulator trades speed for fewer stalls.
            widgets::section(ui, &p, "运行");
            widgets::card(ui, &p, |ui| {
                widgets::setting_row(
                    ui,
                    &p,
                    icons::PAUSE,
                    "最小化时暂停",
                    "窗口恢复时自动继续",
                    |ui| {
                        widgets::switch(ui, &p, &mut settings.pause_when_hidden);
                    },
                );
                widgets::setting_row(
                    ui,
                    &p,
                    icons::GAUGE,
                    "打开应用时减少卡顿",
                    "打开 iOS 应用时保留已翻译的代码而不清空，应用启动更顺畅。游戏可能慢约 5%。下次启动设备时生效",
                    |ui| {
                        widgets::switch(ui, &p, &mut settings.fewer_app_pauses);
                    },
                );
            });


            widgets::section(ui, &p, "性能浮层");
            widgets::card(ui, &p, |ui| {
                widgets::setting_row(ui, &p, icons::CHART, "详细程度", "", |ui| {
                    widgets::segmented(
                        ui,
                        &p,
                        &mut settings.overlay,
                        &[
                            (OverlayLevel::Off, "关闭"),
                            (OverlayLevel::Fps, "FPS"),
                            (OverlayLevel::Basic, "基础"),
                            (OverlayLevel::Full, "完整"),
                        ],
                    );
                });
                if settings.overlay != OverlayLevel::Off {
                    egui::Frame::new().inner_margin(egui::Margin { left: 30, right: 4, top: 4, bottom: 8 }).show(ui, |ui| {
                        overlay::preview(ui, settings, app.model.session.as_ref());
                    });
                    widgets::setting_row(ui, &p, icons::CHART, "图表", "", |ui| {
                        widgets::segmented(
                            ui,
                            &p,
                            &mut settings.overlay_graph,
                            &[(OverlayGraph::FrameTime, "帧耗时"), (OverlayGraph::FrameRate, "帧率")],
                        );
                    });
                    widgets::setting_row(ui, &p, icons::MONITOR, "位置", "", |ui| {
                        widgets::segmented(
                            ui,
                            &p,
                            &mut settings.overlay_corner,
                            &[
                                (Corner::TopLeft, "↖"),
                                (Corner::TopRight, "↗"),
                                (Corner::BottomLeft, "↙"),
                                (Corner::BottomRight, "↘"),
                            ],
                        );
                    });
                    widgets::setting_row(ui, &p, icons::SUN, "背景", "", |ui| {
                        ui.add(egui::Slider::new(&mut settings.overlay_opacity, 0.0..=0.9).show_value(false));
                    });
                    widgets::setting_row(
                        ui,
                        &p,
                        icons::PHONE,
                        "在设备视图中显示",
                        "否则仅在全屏中显示",
                        |ui| {
                            widgets::switch(ui, &p, &mut settings.overlay_in_device_view);
                        },
                    );
                }
            });

            widgets::section(ui, &p, "诊断");
            widgets::card(ui, &p, |ui| {
                widgets::setting_row(
                    ui,
                    &p,
                    icons::CHART,
                    "检查按钮",
                    "在控制条中加入帧检查器",
                    |ui| {
                        widgets::switch(ui, &p, &mut settings.inspect_button);
                    },
                );
                widgets::setting_row(
                    ui,
                    &p,
                    icons::CPU,
                    "详细帧耗时",
                    "在帧检查器中显示每一帧的时间去向。会损失几个百分点的速度。",
                    |ui| {
                        widgets::switch(ui, &p, &mut settings.detailed_timing);
                    },
                );
                if !settings.detailed_timing {
                    let status = &recording;
                    let (title, detail) = match status {
                        Some(s) => ("停止录制性能分析", s.as_str()),
                        None => (
                            "录制性能分析",
                            "捕获当前屏幕上应用的引擎计时数据，供 tools/perf/profile.py 使用",
                        ),
                    };
                    widgets::setting_row(ui, &p, icons::CLOCK, title, detail, |ui| {
                        let label = if status.is_some() { "停止" } else { "录制" };
                        if widgets::tonal_enabled(ui, &p, label, running || status.is_some()).clicked() {
                            toggle_recording = true;
                        }
                    });
                    if status.is_some() {
                        ui.ctx().request_repaint_after(std::time::Duration::from_millis(500));
                    }
                }
                widgets::setting_row(
                    ui,
                    &p,
                    icons::DOWNLOAD,
                    "导出日志",
                    "把 Chestnut 的日志和这台电脑的概况保存为 zip，便于附在问题报告中",
                    |ui| {
                        export_logs = widgets::tonal_enabled(
                            ui,
                            &p,
                            if exporting { "正在保存…" } else { "导出" },
                            !exporting,
                        )
                        .clicked();
                    },
                );
                widgets::setting_row(ui, &p, icons::FILE, "日志文件夹", "Chestnut 保存日志的位置", |ui| {
                    if widgets::tonal(ui, &p, "打开文件夹").clicked() {
                        let dir = app.model.dirs.logs();
                        let _ = std::fs::create_dir_all(&dir);
                        open_path(&dir);
                    }
                });
            });

            let session_active = app.model.session_active();
            let selected = app.model.selected().cloned();
            widgets::section(ui, &p, "设备");
            widgets::card(ui, &p, |ui| {
                if let Some(device) = &selected {
                    widgets::setting_row(
                        ui,
                        &p,
                        icons::RECOVER,
                        "恢复保留的状态",
                        "用上次保留的数据冷启动所选设备",
                        |ui| {
                            if widgets::tonal_enabled(ui, &p, "恢复", !session_active).clicked() {
                                app.model.start(true);
                                app.page = Page::Device;
                            }
                        },
                    );
                    widgets::setting_row(
                        ui,
                        &p,
                        icons::PACKAGE,
                        "更新客户机工具",
                        &format!("为 {} 安装较新的 .itpack；下次启动时生效", device.name),
                        |ui| {
                            if widgets::tonal_enabled(ui, &p, "选择", !session_active).clicked() {
                                if let Some(file) = rfd::FileDialog::new()
                                    .set_title("选择客户机工具")
                                    .add_filter("客户机工具", &["itpack"])
                                    .pick_file()
                                {
                                    app.model.update_guest_tools(&file);
                                }
                            }
                        },
                    );
                }
            });

            widgets::section(ui, &p, "存储");
            widgets::card(ui, &p, |ui| super::storage::rows(app, ui));

            widgets::section(ui, &p, "关于");
            widgets::card(ui, &p, |ui| {
                widgets::setting_row(
                    ui,
                    &p,
                    icons::INFO,
                    &format!("Chestnut {}", env!("CARGO_PKG_VERSION")),
                    "GNU GPL 第 2 版或更高版本的自由软件",
                    |ui| {
                        if widgets::tonal(ui, &p, "源代码").clicked() {
                            open_path(std::path::Path::new("https://github.com/blake-lucas/Chestnut"));
                        }
                    },
                );
                widgets::setting_row(
                    ui,
                    &p,
                    icons::FILE,
                    "开源许可",
                    "Chestnut 包含的组件及其许可",
                    |ui| {
                        if widgets::tonal(ui, &p, "查看").clicked() {
                            app.page = Page::Licenses;
                        }
                    },
                );
            });
            ui.add_space(28.0);

            if open_scaling {
                super::screen_scaling::open(app);
            }
            if export_logs {
                super::save_logs(app);
            }
            if toggle_recording {
                app.model.toggle_recording();
            }
            if app.model.settings != before {
                let muted_changed = app.model.settings.muted != before.muted;
                let microphone_changed = app.model.settings.microphone != before.microphone;
                app.model.save_settings();
                if muted_changed {
                    let muted = app.model.settings.muted;
                    app.model.set_muted(muted);
                }
                if microphone_changed {
                    let on = app.model.settings.microphone;
                    app.model.set_microphone(on);
                }
            }
        });
    });
}

/// Open a folder or link with the desktop's default handler.
pub fn open_path(path: &std::path::Path) {
    #[cfg(target_os = "linux")]
    let program = "xdg-open";
    #[cfg(target_os = "macos")]
    let program = "open";
    #[cfg(windows)]
    let program = "explorer";
    let _ = std::process::Command::new(program).arg(path).spawn();
}
