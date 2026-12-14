//! Carrier (Settings → Carrier, and the dock's Carrier button): the fake cellular network of a device with a modem,
//! its calls and its texts, like Light Touch for Mac's Carrier panel. It renders the model's carrier settings and the
//! session's modem state; changes go through `Model::set_carrier`, calls and texts through `Model::ring`/`text`.
use super::{App, Dialog, Page, icons, theme, widgets};
use eframe::egui::{self, Frame, Margin, RichText, Ui, vec2};
use lighttouch_core::carrier::{self, CarrierSettings};

/// The page's text fields as typed, for the device they were filled from.
#[derive(Default)]
pub struct CarrierUi {
    form: Option<Form>,
    /// Where the page's Back goes.
    pub back: Option<Page>,
}

struct Form {
    id: String,
    name: String,
    mcc: String,
    mnc: String,
}

impl Form {
    fn of(id: &str, s: &CarrierSettings) -> Self {
        Self { id: id.to_string(), name: s.carrier.clone(), mcc: s.mcc().to_string(), mnc: s.mnc().to_string() }
    }
}

/// Open the Carrier page, coming back to `from`.
pub fn open(app: &mut App, from: Page) {
    app.carrier.back = Some(from);
    app.carrier.form = None;
    app.page = Page::Carrier;
}

pub fn show(app: &mut App, ui: &mut Ui) {
    let p = app.palette;
    let back = app.carrier.back.clone().unwrap_or(Page::Settings);
    let (Some(device), Some(saved)) = (app.model.carrier_device().cloned(), app.model.carrier_settings()) else {
        app.page = back;
        return;
    };
    if app.carrier.form.as_ref().is_none_or(|f| f.id != device.id) {
        app.carrier.form = Some(Form::of(&device.id, &saved));
    }
    let live = app.model.carrier_live();
    let status = app.model.modem_status().cloned();
    let modem_error = app.model.modem_error().map(str::to_string);
    let sent = app.model.session.as_ref().map(|s| s.sent_texts.clone()).unwrap_or_default();
    let mut edited = saved.clone();
    let mut button = app.model.settings.carrier_button;
    let mut problem: Option<String> = None;
    egui::ScrollArea::vertical().id_salt("carrier-page").auto_shrink([false, false]).show(ui, |ui| {
        ui.add_space(18.0);
        let width = (ui.available_width() - 48.0).clamp(200.0, 640.0);
        let margin = ((ui.available_width() - width) / 2.0).max(24.0);
        Frame::new().inner_margin(Margin::symmetric(margin as i8, 0)).show(ui, |ui| {
            ui.set_max_width(width);
            ui.horizontal(|ui| {
                if widgets::icon_button(ui, &p, icons::BACK, "返回").clicked() {
                    app.page = back.clone();
                }
                ui.vertical(|ui| {
                    ui.label(RichText::new("运营商").font(theme::headline()));
                    ui.label(widgets::muted(&p, &device.name).size(12.5));
                });
            });
            let form = app.carrier.form.as_mut().expect("filled above");

            widgets::section(ui, &p, "网络");
            widgets::card(ui, &p, |ui| {
                widgets::setting_row(ui, &p, icons::CELL_TOWER, "运营商名称", "显示在状态栏中", |ui| {
                    ui.add(egui::TextEdit::singleline(&mut form.name).desired_width(170.0).margin(vec2(8.0, 6.0)));
                });
                widgets::setting_row(
                    ui,
                    &p,
                    icons::GLOBE,
                    "网络代码",
                    "MCC 和 MNC。001 01 是测试网络",
                    |ui| {
                        ui.add(
                            egui::TextEdit::singleline(&mut form.mnc)
                                .desired_width(44.0)
                                .char_limit(3)
                                .hint_text("01")
                                .margin(vec2(8.0, 6.0)),
                        );
                        ui.label(widgets::muted(&p, "/"));
                        ui.add(
                            egui::TextEdit::singleline(&mut form.mcc)
                                .desired_width(44.0)
                                .char_limit(3)
                                .hint_text("001")
                                .margin(vec2(8.0, 6.0)),
                        );
                    },
                );
                let typed = (form.name.clone(), format!("{}{}", form.mcc.trim(), form.mnc.trim()));
                if typed.0 != saved.carrier || typed.1 != saved.mcc_mnc {
                    let mut candidate = saved.clone();
                    candidate.carrier = typed.0;
                    candidate.mcc_mnc = typed.1;
                    let valid = form.mcc.trim().len() == 3 && candidate.check().is_ok();
                    ui.horizontal(|ui| {
                        ui.add_space(32.0);
                        ui.label(
                            widgets::muted(
                                &p,
                                if valid {
                                    "点击应用以更改网络"
                                } else {
                                    "名称 1 至 32 个字符且不含引号；MCC 为 3 位数字，MNC 为 2 或 3 位"
                                },
                            )
                            .size(12.5),
                        );
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            if widgets::tonal_enabled(ui, &p, "应用", valid).clicked() {
                                edited.carrier = candidate.carrier.clone();
                                edited.mcc_mnc = candidate.mcc_mnc.clone();
                            }
                        });
                    });
                }
                widgets::setting_row(ui, &p, icons::CELL_SIGNAL, "信号", &format!("{} 格", edited.bars), |ui| {
                    widgets::segmented(
                        ui,
                        &p,
                        &mut edited.bars,
                        &[(0, "0"), (1, "1"), (2, "2"), (3, "3"), (4, "4"), (5, "5")],
                    );
                });
                widgets::setting_row(
                    ui,
                    &p,
                    icons::CELL_TOWER,
                    "已注册",
                    "已接入网络。关闭后，iOS 显示“无服务”",
                    |ui| {
                        widgets::switch(ui, &p, &mut edited.registered);
                    },
                );
                widgets::setting_row(
                    ui,
                    &p,
                    icons::SIM_CARD,
                    "SIM 卡",
                    "关闭后，iOS 显示“无 SIM 卡”",
                    |ui| {
                        widgets::switch(ui, &p, &mut edited.sim_present);
                    },
                );
            });
            note(
                ui,
                &p,
                "随该设备保存，每次启动都会使用。更改会立即作用于正在运行的设备；iOS 更新状态栏可能需要几秒钟。",
            );

            widgets::section(ui, &p, "会话停靠栏");
            widgets::card(ui, &p, |ui| {
                widgets::setting_row(
                    ui,
                    &p,
                    icons::PHONE_CALL,
                    "显示运营商按钮",
                    "在每个 iPhone 上：用停靠栏按钮呼叫设备、发送短信以及打开这些设置",
                    |ui| {
                        widgets::switch(ui, &p, &mut button);
                    },
                );
            });

            // The calls and texts themselves are the dock button's (one control per action): this shows how they stand.
            widgets::section(ui, &p, "本次会话");
            widgets::card(ui, &p, |ui| {
                if !live {
                    ui.label(widgets::muted(&p, "启动设备后，这里会显示它的通话和短信。"));
                    return;
                }
                let call = status.as_ref().map_or("无通话", |s| s.call_label());
                let detail = status
                    .as_ref()
                    .filter(|s| s.in_call() && !s.last_dialed.is_empty() && s.can_answer())
                    .map(|s| format!("{call}: {}", s.last_dialed))
                    .unwrap_or_else(|| call.to_string());
                let how = if button {
                    "停靠栏的运营商按钮可呼叫设备、发送短信、接听和挂断"
                } else {
                    "开启「显示运营商按钮」即可从停靠栏呼叫设备、发送短信"
                };
                widgets::setting_row(ui, &p, icons::PHONE_INCOMING, &detail, how, |_| {});
                if sent.is_empty() {
                    ui.label(widgets::muted(&p, "设备发出的短信会显示在这里。").size(12.5));
                } else {
                    ui.label(widgets::muted(&p, "设备发出的短信").size(12.5));
                    for (number, text) in sent.iter().rev().take(5) {
                        ui.horizontal_wrapped(|ui| {
                            ui.add_space(32.0);
                            ui.label(RichText::new(format!("发送至 {number}")).size(12.5).color(p.on_surface_variant));
                            ui.label(RichText::new(text).size(13.5));
                        });
                    }
                }
            });
            if let Some(message) = problem.as_ref().or(modem_error.as_ref()) {
                note(ui, &p, message);
            }
            ui.add_space(28.0);
        });
    });
    if button != app.model.settings.carrier_button {
        app.model.settings.carrier_button = button;
        app.model.save_settings();
    }
    if edited != saved {
        if let Err(e) = app.model.set_carrier(edited) {
            problem = Some(e);
        }
    }
    if let Some(problem) = problem {
        app.model.error = Some(problem);
    }
}

/// The menu's actions (the dock's and full screen's).
fn act(app: &mut App, open_call: bool, open_text: bool, answer: bool, hang_up: bool) {
    let saved = app.model.carrier_settings().unwrap_or_default();
    if open_call {
        app.dialog = Some(Dialog::CarrierCall { number: saved.last_caller.clone() });
    }
    if open_text {
        app.dialog = Some(Dialog::CarrierText { number: saved.last_sender.clone(), text: String::new() });
    }
    let result = if answer {
        app.model.remote_answer()
    } else if hang_up {
        app.model.remote_hangup()
    } else {
        Ok(())
    };
    if let Err(e) = result {
        app.model.error = Some(e);
    }
}

fn note(ui: &mut Ui, p: &theme::Palette, text: &str) {
    Frame::new().inner_margin(Margin { left: 18, right: 18, top: 8, bottom: 0 }).show(ui, |ui| {
        ui.label(widgets::muted(p, text).size(12.5));
    });
}

/// Whether the session dock shows the Carrier button: the running device has a modem and the setting is on.
pub fn wants_dock_button(app: &mut App) -> bool {
    app.model.settings.carrier_button && app.model.carrier_live()
}

/// The dock's Carrier button and its menu.
pub fn dock_button(app: &mut App, ui: &mut Ui) {
    let p = app.palette;
    let in_call = app.model.modem_status().is_some_and(|s| s.in_call());
    let r = widgets::dock_button(ui, &p, icons::CELL_SIGNAL, "运营商", true, in_call.then_some(p.primary));
    let r = if in_call {
        let label = app.model.modem_status().map(|s| s.call_label()).unwrap_or_default();
        r.on_hover_text(label)
    } else {
        r
    };
    egui::Popup::menu(&r).show(|ui| menu_items(app, ui));
}

/// The Carrier menu: the call's state and controls, Call…, Send text… and the settings.
pub fn menu_items(app: &mut App, ui: &mut Ui) {
    let status = app.model.modem_status().cloned();
    let saved = app.model.carrier_settings().unwrap_or_default();
    let on_network = saved.registered && saved.sim_present;
    let (mut open_call, mut open_text, mut answer, mut hang_up) = (false, false, false, false);
    let state = status.as_ref().map_or("无通话", |s| s.call_label());
    ui.label(widgets::muted(&app.palette, state).size(12.5));
    if let Some(s) = &status {
        if s.can_answer() && ui.button(widgets::icon_label(icons::PHONE_CALL, "接听", None)).clicked() {
            answer = true;
        }
        if s.in_call() && ui.button(widgets::icon_label(icons::PHONE_HANG_UP, "挂断", Some(theme::DANGER))).clicked()
        {
            hang_up = true;
        }
    }
    let idle = !status.as_ref().is_some_and(|s| s.in_call());
    if ui
        .add_enabled(idle && on_network, egui::Button::new(widgets::icon_label(icons::PHONE_INCOMING, "呼叫…", None)))
        .clicked()
    {
        open_call = true;
    }
    if ui.add_enabled(on_network, egui::Button::new(widgets::icon_label(icons::CHAT_TEXT, "发送短信…", None))).clicked()
    {
        open_text = true;
    }
    ui.separator();
    if ui.button(widgets::icon_label(icons::GEAR, "运营商设置…", None)).clicked() {
        let ctx = ui.ctx().clone();
        let from = if app.fullscreen { Page::Device } else { app.page.clone() };
        if app.fullscreen {
            app.set_fullscreen(&ctx, false);
        }
        open(app, from);
    }
    act(app, open_call, open_text, answer, hang_up);
}

/// The Call… dialog's body. Returns whether it closes.
pub fn call_dialog(app: &mut App, ui: &mut Ui, number: &mut String) -> bool {
    let p = app.palette;
    ui.label(widgets::icon_text(icons::PHONE_INCOMING, 26.0).color(p.primary));
    ui.add_space(6.0);
    ui.label(RichText::new("呼叫设备").font(theme::title()));
    ui.add_space(4.0);
    ui.label(widgets::muted(&p, "设备会从这个号码收到来电；请在设备上接听。"));
    ui.add_space(10.0);
    let edit = ui.add(
        egui::TextEdit::singleline(number)
            .desired_width(f32::INFINITY)
            .hint_text("+15555550100")
            .margin(vec2(10.0, 8.0)),
    );
    if !edit.has_focus() && !edit.lost_focus() {
        edit.request_focus();
    }
    let valid = carrier::number_ok(number.trim());
    if !valid && !number.trim().is_empty() {
        ui.label(widgets::muted(&p, "1 到 20 位数字，可跟在 + 之后").size(12.5));
    }
    let submit = edit.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter));
    ui.add_space(16.0);
    let mut close = false;
    let mut call = false;
    widgets::dialog_buttons(ui, |ui| {
        call = widgets::primary_enabled(ui, &p, "呼叫", valid).clicked();
        if widgets::text_button(ui, &p, "取消").clicked() {
            close = true;
        }
    });
    if (call || submit) && valid {
        if let Err(e) = app.model.ring(number) {
            app.model.error = Some(e);
        }
        close = true;
    }
    close
}

/// The Send text… dialog's body. Returns whether it closes.
pub fn text_dialog(app: &mut App, ui: &mut Ui, number: &mut String, text: &mut String) -> bool {
    let p = app.palette;
    ui.label(widgets::icon_text(icons::CHAT_TEXT, 26.0).color(p.primary));
    ui.add_space(6.0);
    ui.label(RichText::new("向设备发送短信").font(theme::title()));
    ui.add_space(10.0);
    ui.label(RichText::new("发送方").size(12.5).color(p.on_surface_variant));
    ui.add(
        egui::TextEdit::singleline(number)
            .desired_width(f32::INFINITY)
            .hint_text("+15555550100")
            .margin(vec2(10.0, 8.0)),
    );
    ui.add_space(8.0);
    ui.label(RichText::new("内容").size(12.5).color(p.on_surface_variant));
    let edit = ui.add(
        egui::TextEdit::multiline(text)
            .desired_width(f32::INFINITY)
            .desired_rows(3)
            .hint_text("输入短信内容")
            .margin(vec2(10.0, 8.0)),
    );
    // Only while nothing else has focus, so a click into From keeps it there.
    if text.is_empty() && ui.memory(|m| m.focused().is_none()) {
        edit.request_focus();
    }
    let (used, limit) = carrier::sms_length(text);
    let number_ok = carrier::number_ok(number.trim());
    let text_ok = !text.is_empty() && used <= limit;
    let hint = if !number_ok && !number.trim().is_empty() {
        "发送方为 1 到 20 位数字，可跟在 + 之后".to_string()
    } else if limit == 0 {
        "这种老式短信无法发送表情符号".to_string()
    } else {
        format!("{used} / {limit}")
    };
    ui.label(widgets::muted(&p, hint).size(12.5));
    ui.add_space(12.0);
    let mut close = false;
    let mut send = false;
    widgets::dialog_buttons(ui, |ui| {
        send = widgets::primary_enabled(ui, &p, "发送", number_ok && text_ok).clicked();
        if widgets::text_button(ui, &p, "取消").clicked() {
            close = true;
        }
    });
    if send {
        if let Err(e) = app.model.text(number, text) {
            app.model.error = Some(e);
        }
        close = true;
    }
    close
}

/// Why the device Settings is about has no carrier settings: none selected, or a board without a modem we drive.
fn unavailable_reason(app: &App) -> String {
    match app.model.current() {
        None => "选择一个 iPhone 以更改其运营商、通话和短信。".to_string(),
        Some(d) => format!("{} 没有手机基带。运营商设置适用于初代 iPhone、iPhone 3GS、iPhone 4 和 iPhone 5。", d.model),
    }
}

/// Settings' Carrier row: always shown, so Settings keeps its shape; greyed out with the reason when the device
/// has no modem Chestnut drives.
pub fn settings_row(app: &mut App, ui: &mut Ui) {
    let p = app.palette;
    let Some(settings) = app.model.carrier_settings() else {
        let reason = unavailable_reason(app);
        ui.add_enabled_ui(false, |ui| {
            widgets::setting_row(ui, &p, icons::CELL_SIGNAL, "运营商", "此设备不支持", |ui| {
                widgets::tonal(ui, &p, "打开")
            });
        });
        Frame::new().inner_margin(Margin { left: 38, right: 18, top: 0, bottom: 8 }).show(ui, |ui| {
            ui.label(widgets::muted(&p, reason).size(12.5));
        });
        return;
    };
    let summary = if !settings.sim_present {
        "无 SIM 卡".to_string()
    } else if !settings.registered {
        "无服务".to_string()
    } else {
        format!("{} · {} 格", settings.carrier, settings.bars)
    };
    let mut open_page = false;
    widgets::setting_row(ui, &p, icons::CELL_SIGNAL, "运营商", &summary, |ui| {
        if widgets::tonal(ui, &p, "打开").clicked() {
            open_page = true;
        }
    });
    if open_page {
        open(app, Page::Settings);
    }
}
