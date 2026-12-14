//! Settings → Network, like Android's network screen: whether the guest can reach the internet, directly or through
//! the Wayback Machine at a chosen date, local network access, and what the running session is doing. It only
//! renders the model's settings and the session's reported status; changes go through `Model::set_network`.
use super::{App, Page, icons, theme, widgets};
use eframe::egui::{self, Color32, CornerRadius, Frame, Margin, RichText, Ui};
use lighttouch_core::protocol::NetworkStatus;
use lighttouch_core::runtime::NetworkMode;
use lighttouch_model::network::{Day, Route, days_in_month, month_name};

pub fn show(app: &mut App, ui: &mut Ui) {
    let p = app.palette;
    let saved = app.model.settings.network.clone();
    let mut edited = saved.clone();
    let active = app.model.session_active();
    let status = app.model.session.as_ref().filter(|s| s.phase.active()).and_then(|s| s.network.clone());
    let today = Day::today();
    let https_id = egui::Id::unique("network-https-info");
    let mut show_https = ui.ctx().data(|d| d.get_temp::<bool>(https_id)).unwrap_or(false);
    egui::ScrollArea::vertical().auto_shrink([false, false]).show(ui, |ui| {
        ui.add_space(18.0);
        let width = (ui.available_width() - 48.0).clamp(200.0, 640.0);
        let margin = ((ui.available_width() - width) / 2.0).max(24.0);
        egui::Frame::new().inner_margin(egui::Margin::symmetric(margin as i8, 0)).show(ui, |ui| {
            ui.set_max_width(width);
            ui.horizontal(|ui| {
                if widgets::icon_button(ui, &p, icons::BACK, "返回设置").clicked() {
                    app.page = Page::Settings;
                }
                ui.label(RichText::new("网络").font(theme::headline()));
            });
            ui.scope(|ui| {
                widgets::section(ui, &p, "连接");
                widgets::card(ui, &p, |ui| {
                    widgets::setting_row(
                        ui,
                        &p,
                        icons::GLOBE,
                        "启用网络",
                        "让模拟设备通过这台电脑的网络连接上网",
                        |ui| {
                            widgets::switch(ui, &p, &mut edited.enabled);
                        },
                    );
                });
                note(
                    ui,
                    &p,
                    "更改会立即生效，即使设备正在运行；重新加载页面即可使用。每次会话中第一次开启网络时，设备需要几秒钟完成配置。",
                );

                widgets::section(ui, &p, "浏览方式");
                widgets::card(ui, &p, |ui| {
                    route_row(
                        ui,
                        &p,
                        &mut edited.route,
                        Route::Direct,
                        icons::GLOBE,
                        "连接现在的网站",
                    );
                    route_row(
                        ui,
                        &p,
                        &mut edited.route,
                        Route::Archive,
                        icons::CLOCK_COUNTER,
                        "访问互联网档案馆保存的页面",
                    );
                    if edited.route == Route::Archive {
                        let date = edited.date();
                        widgets::setting_row(ui, &p, icons::CLOCK, "存档日期", "", |ui| {
                            if let Some(day) = date_picker(ui, date, today) {
                                edited.archive_date = day.compact();
                            }
                        });
                        const HELP: &str = "使用最接近的可用存档快照。部分页面、图片和在线服务未被存档。表单和登录需要使用「直连」方式。";
                        Frame::new().inner_margin(Margin { left: 30, right: 0, top: 0, bottom: 4 }).show(ui, |ui| {
                            ui.label(widgets::muted(&p, HELP).size(12.5));
                        });
                    }
                });

                widgets::section(ui, &p, "兼容性");
                widgets::card(ui, &p, |ui| {
                    widgets::setting_row(
                        ui,
                        &p,
                        icons::INFO,
                        "HTTPS 兼容",
                        "让旧版 iOS 连接现代的 HTTPS 网站",
                        |ui| {
                            if widgets::tonal(ui, &p, "了解更多").clicked() {
                                show_https = true;
                            }
                        },
                    );
                    if edited.route == Route::Direct {
                        widgets::setting_row(
                            ui,
                            &p,
                            icons::WIFI,
                            "允许访问局域网",
                            "访问你所在网络中的其他设备。默认关闭",
                            |ui| {
                                widgets::switch(ui, &p, &mut edited.local_network);
                            },
                        );
                    }
                });
            });

            if active {
                widgets::section(ui, &p, "当前会话");
                widgets::card(ui, &p, |ui| session_info(ui, &p, status.as_ref()));
            }
            ui.add_space(28.0);
        });
    });
    if edited != saved {
        app.model.set_network(edited);
    }
    if show_https {
        show_https = https_dialog(ui.ctx(), &p);
    }
    ui.ctx().data_mut(|d| d.insert_temp(https_id, show_https));
}

fn note(ui: &mut Ui, p: &theme::Palette, text: &str) {
    Frame::new().inner_margin(Margin { left: 18, right: 18, top: 8, bottom: 0 }).show(ui, |ui| {
        ui.label(widgets::muted(p, text).size(12.5));
    });
}

fn route_row(ui: &mut Ui, p: &theme::Palette, route: &mut Route, this: Route, icon: &str, subtitle: &str) {
    widgets::setting_row(ui, p, icon, this.label(), subtitle, |ui| {
        if radio(ui, p, *route == this).clicked() {
            *route = this;
        }
    });
}

/// A radio button in the palette's colours (egui's own is faint on these cards).
fn radio(ui: &mut Ui, p: &theme::Palette, selected: bool) -> egui::Response {
    let (rect, response) = ui.allocate_exact_size(egui::vec2(22.0, 22.0), egui::Sense::click());
    let painter = ui.painter();
    let color = if selected { p.primary } else { p.outline };
    painter.circle_stroke(rect.center(), 9.0, egui::Stroke::new(2.0, color));
    if selected {
        painter.circle_filled(rect.center(), 5.0, color);
    }
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

/// Day, month and year, kept to a real day from 1996 through today. Laid out right to left (the row's trailing
/// side), so the year goes first.
fn date_picker(ui: &mut Ui, date: Day, today: Day) -> Option<Day> {
    let (mut year, mut month, mut day) = (date.year, date.month, date.day);
    let mut changed = ui.add(egui::DragValue::new(&mut year).range(Day::FIRST.year..=today.year)).changed();
    egui::ComboBox::from_id_salt("network-archive-month").selected_text(month_name(month)).width(110.0).show_ui(
        ui,
        |ui| {
            for m in 1..=12 {
                changed |= ui.selectable_value(&mut month, m, month_name(m)).changed();
            }
        },
    );
    changed |= ui.add(egui::DragValue::new(&mut day).range(1..=days_in_month(year, month))).changed();
    changed.then(|| Day::clamped(year, month, day, today)).filter(|d| *d != date)
}

/// What the running session applied and is doing, apart from the saved settings.
fn session_info(ui: &mut Ui, p: &theme::Palette, status: Option<&NetworkStatus>) {
    ui.spacing_mut().item_spacing.y = 12.0;
    ui.horizontal(|ui| {
        ui.label(widgets::icon_text(icons::INFO, 18.0).color(p.on_surface_variant));
        ui.label(widgets::muted(p, "本次会话的连接信息").size(12.5));
    });
    let Some(status) = status else {
        info_line(ui, p, "连接", "正在等待网络状态…", false);
        return;
    };
    let mode = status.applied.mode;
    let connection = match mode {
        NetworkMode::Off => "网络已关闭",
        NetworkMode::Direct => Route::Direct.label(),
        NetworkMode::Archive => Route::Archive.label(),
    };
    info_line(ui, p, "连接", connection, false);
    if mode == NetworkMode::Archive {
        let date = Day::parse(&status.applied.archive_date).map_or(status.applied.archive_date.clone(), Day::long);
        info_line(ui, p, "存档日期", &date, false);
    }
    if mode != NetworkMode::Off || status.setup_error {
        let label = if status.setup_error { "客户机配置需要处理" } else { "客户机配置" };
        let setup = if status.setup == "Ready" { "就绪 — 证书与代理设置已安装" } else { &status.setup };
        info_line(ui, p, label, setup, status.setup_error);
    }
    if mode != NetworkMode::Off {
        info_line(ui, p, "网络活动", &status.activity, false);
        if status.connections > 0 {
            let totals = format!(
                "收到的连接：{}
已完成：{} · 错误：{}",
                status.connections, status.completed, status.failed
            );
            info_line(ui, p, "会话总计", &totals, false);
        }
        if !status.last_result.is_empty() {
            let label = if status.last_result_error { "最近结果（错误）" } else { "最近结果" };
            info_line(ui, p, label, &status.last_result, status.last_result_error);
        }
        if status.setup == "Ready" && status.connections == 0 {
            ui.label(
                widgets::muted(
                    p,
                    "配置已完成。在 Safari 中打开一个页面以检查连接。显示就绪并不代表某个网站一定能加载。",
                )
                .size(12.5),
            );
        }
    }
    if !status.notice.is_empty() {
        info_line(ui, p, "设置更新", &status.notice, false);
    }
}

fn info_line(ui: &mut Ui, p: &theme::Palette, label: &str, value: &str, error: bool) {
    ui.vertical(|ui| {
        ui.spacing_mut().item_spacing.y = 3.0;
        ui.label(widgets::muted(p, label).size(12.5));
        ui.label(RichText::new(value).size(14.0).color(if error { theme::DANGER } else { p.on_surface }));
    });
}

/// Returns whether it stays open.
fn https_dialog(ctx: &egui::Context, p: &theme::Palette) -> bool {
    let mut open = true;
    let modal = egui::Modal::new(egui::Id::unique("network-https-dialog"))
        .backdrop_color(Color32::from_black_alpha(140))
        .frame(
            Frame::new()
                .fill(p.container_high)
                .corner_radius(CornerRadius::same(theme::radius::DOCK))
                .inner_margin(Margin::same(24)),
        );
    let response = modal.show(ctx, |ui| {
        ui.set_width(400.0);
        ui.label(widgets::icon_text(icons::INFO, 26.0).color(p.primary));
        ui.add_space(6.0);
        ui.label(RichText::new("HTTPS 兼容").font(theme::title()));
        ui.add_space(4.0);
        for text in [
            "旧版 iOS 如今无法连接许多 HTTPS 网站。Chestnut 会为模拟设备提供一张自己的代理证书，然后用现代 TLS 和这台电脑信任的证书连接网站。",
            "该证书只在模拟设备内部受信任，这台电脑的证书设置保持不变。固定证书的应用仍可能拒绝连接。",
            "客户机工具可用后，配置会在启动时或开启网络时进行。如果配置失败，请更新客户机工具并重启设备。",
        ] {
            ui.label(widgets::muted(p, text));
            ui.add_space(6.0);
        }
        ui.add_space(10.0);
        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            if widgets::text_button(ui, p, "知道了").clicked() {
                open = false;
            }
        });
    });
    open && !response.should_close()
}
