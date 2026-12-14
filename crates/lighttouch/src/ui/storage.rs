//! Settings → Storage: which folder the devices are kept in, and the dialogs for changing it (move them, switch
//! to devices already there) or finding it missing (a drive that isn't connected).
use super::{App, Dialog, icons, theme, widgets};
use eframe::egui::{RichText, Ui};
use lighttouch_model::library_move::Choice;
use std::path::Path;

/// The Storage card's rows.
pub fn rows(app: &mut App, ui: &mut Ui) {
    let p = app.palette;
    let library = app.model.dirs.library();
    let missing = app.model.missing_library.is_some();
    let locked = app.model.library_locked();
    let mut subtitle =
        if missing { format!("未找到：{}", library.display()) } else { library.display().to_string() };
    if let Some(reason) = &locked {
        subtitle.push_str(&format!("。{reason}，之后才能更改"));
    }
    let mut open = false;
    let mut change = false;
    widgets::setting_row(ui, &p, icons::HARD_DRIVES, "设备文件夹", &subtitle, |ui| {
        change = widgets::tonal_enabled(ui, &p, "更改", locked.is_none()).clicked();
        if !missing {
            open = widgets::tonal(ui, &p, "打开").clicked();
        }
    });
    let mut reset = false;
    if app.model.dirs.custom_library().is_some() {
        let default = app.model.dirs.default_library();
        widgets::setting_row(
            ui,
            &p,
            icons::FOLDER,
            "默认文件夹",
            &format!("把设备重新放回 Chestnut 的设置文件夹：{}", default.display()),
            |ui| reset = widgets::tonal_enabled(ui, &p, "使用", locked.is_none()).clicked(),
        );
    }
    if open {
        super::settings::open_path(&library);
    }
    if change {
        choose(app);
    }
    if reset {
        let default = app.model.dirs.default_library();
        offer(app, &default);
    }
}

/// Ask for a folder, then what to do with it.
pub fn choose(app: &mut App) {
    if let Some(dir) = rfd::FileDialog::new().set_title("为设备选择文件夹").pick_folder() {
        offer(app, &dir);
    }
}

/// What to do with `dir` as the devices' folder: the next dialog, or why not.
pub fn offer(app: &mut App, dir: &Path) {
    match app.model.library_choice(dir) {
        Ok(choice) => app.dialog = Some(Dialog::Library(choice)),
        Err(e) => app.model.error = Some(e),
    }
}

/// Off the welcome page once devices are found.
fn settle_page(app: &mut App) {
    if !app.model.devices.is_empty() && matches!(app.page, super::Page::Setup(_)) {
        app.page = super::Page::Device;
    }
}

/// A folder on a line of its own, so a long path doesn't bury the sentence around it.
fn path_line(ui: &mut Ui, p: &super::theme::Palette, path: &Path) {
    ui.add_space(4.0);
    ui.label(RichText::new(path.display().to_string()).size(13.0).color(p.on_surface));
    ui.add_space(4.0);
}

fn plural(n: usize) -> String {
    if n == 1 { "1 台设备".into() } else { format!("{n} 台设备") }
}

/// Move, start over in, or switch to the chosen folder. Whether the dialog is done.
pub fn choice_dialog(app: &mut App, ui: &mut Ui, choice: &Choice) -> bool {
    let p = app.palette;
    let current_missing = app.model.missing_library.is_some();
    let target = choice.target().to_path_buf();
    let mut close = false;
    ui.label(widgets::icon_text(icons::HARD_DRIVES, 26.0).color(p.primary));
    ui.add_space(6.0);
    match choice {
        Choice::New { devices, bytes, .. } if *devices > 0 && !current_missing => {
            ui.label(RichText::new("移动你的设备？").font(theme::title()));
            ui.add_space(4.0);
            ui.label(widgets::muted(
                &p,
                format!(
                    "{}（{}）将被移动到：",
                    if *devices == 1 { "你的设备".to_string() } else { format!("你的 {devices} 台设备") },
                    super::transfer_size(*bytes)
                ),
            ));
            path_line(ui, &p, &target);
            ui.label(widgets::muted(&p, "新设备也会保存在那里。设置和日志不会被移动。"));
            ui.add_space(6.0);
            ui.label(widgets::muted(
                &p,
                "如果不移动，新文件夹会从空开始，你的设备仍留在原文件夹中。你可以随时在设置里切换回来。",
            ));
            ui.add_space(16.0);
            widgets::dialog_buttons(ui, |ui| {
                if widgets::primary(ui, &p, "移动").clicked() {
                    app.model.move_library(target.clone());
                    close = true;
                }
                if widgets::text_button(ui, &p, "不移动").clicked() {
                    app.model.use_library(Some(target.clone()));
                    close = true;
                }
                if widgets::text_button(ui, &p, "取消").clicked() {
                    close = true;
                }
            });
        }
        Choice::New { .. } => {
            ui.label(RichText::new("把设备保存在此文件夹？").font(theme::title()));
            ui.add_space(4.0);
            path_line(ui, &p, &target);
            ui.label(widgets::muted(&p, "新设备将保存在那里。设置和日志不会被移动。"));
            ui.add_space(16.0);
            widgets::dialog_buttons(ui, |ui| {
                if widgets::primary(ui, &p, "使用此文件夹").clicked() {
                    app.model.move_library(target.clone());
                    close = true;
                }
                if widgets::text_button(ui, &p, "取消").clicked() {
                    close = true;
                }
            });
        }
        Choice::Existing { devices, .. } => {
            ui.label(RichText::new("切换到这些设备？").font(theme::title()));
            ui.add_space(4.0);
            ui.label(widgets::muted(&p, format!("此文件夹中已有来自 Chestnut 的 {}：", plural(*devices))));
            path_line(ui, &p, &target);
            let mut text = "Chestnut 从现在起会使用它们。".to_string();
            if !app.model.devices.is_empty() && !current_missing {
                text.push_str("你当前的设备仍留在原文件夹中，你可以在设置里切换回来。");
            }
            ui.label(widgets::muted(&p, text));
            ui.add_space(16.0);
            widgets::dialog_buttons(ui, |ui| {
                if widgets::primary(ui, &p, "切换").clicked() {
                    app.model.use_library(Some(target.clone()));
                    settle_page(app);
                    close = true;
                }
                if widgets::text_button(ui, &p, "取消").clicked() {
                    close = true;
                }
            });
        }
    }
    close
}

/// The chosen folder isn't there. Whether the dialog is done.
pub fn missing_dialog(app: &mut App, ui: &mut Ui) -> bool {
    let p = app.palette;
    let Some(missing) = app.model.missing_library.clone() else { return true };
    let mut close = false;
    ui.label(widgets::icon_text(icons::WARNING, 26.0).color(theme::WARNING));
    ui.add_space(6.0);
    ui.label(RichText::new("找不到你的设备").font(theme::title()));
    ui.add_space(4.0);
    ui.label(widgets::muted(&p, "Chestnut 把设备保存在："));
    path_line(ui, &p, &missing);
    ui.label(widgets::muted(&p, "该文件夹不存在。如果它位于尚未连接的磁盘上，请连接后再试。"));
    ui.add_space(16.0);
    widgets::dialog_buttons(ui, |ui| {
        if widgets::primary(ui, &p, "重试").clicked() {
            app.model.retry_library();
            close = app.model.missing_library.is_none();
            settle_page(app);
        }
        if widgets::text_button(ui, &p, "选择其他").clicked() {
            close = true;
            choose(app);
        }
        if widgets::text_button(ui, &p, "使用默认").clicked() {
            app.model.use_library(None);
            settle_page(app);
            close = true;
        }
    });
    close
}
