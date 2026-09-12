// 电视遥控器(GUI 单窗口版): 左侧实时画面, 右侧遥控按键。
//
// 画面通路: 把 scrcpy-server 当独立推流器用(官方支持的 standalone 模式,
// raw_stream=true -> 裸 H.264 流), 经 adb forward 的 TCP 口进本机, ffmpeg
// 解成 RGBA 帧喂给 egui 纹理。不需要 v4l2loopback 内核模块, 也不用 scrcpy
// 客户端的窗口 —— 参考: scrcpy 仓库 doc/develop.md "Standalone server"。
// 按键通路: `adb shell input keyevent`, 和网页版一致。
//
// 依赖: 系统 scrcpy(提供 /usr/share/scrcpy/scrcpy-server, 版本号要匹配)、
// ffmpeg、adb。

use std::io::Read;
use std::process::{Child, Command, Stdio};
use std::sync::{mpsc, Arc, Mutex};
use std::time::{Duration, Instant};

use eframe::egui;
use tv_remote::{
    send_key_async, spawn_keeper, ConnState, KEY_BACK, KEY_CHANNEL_DOWN, KEY_CHANNEL_UP,
    KEY_DPAD_CENTER, KEY_DPAD_DOWN, KEY_DPAD_LEFT, KEY_DPAD_RIGHT, KEY_DPAD_UP, KEY_HOME,
    KEY_MEDIA_FAST_FORWARD, KEY_MEDIA_NEXT, KEY_MEDIA_PLAY_PAUSE, KEY_MEDIA_PREVIOUS,
    KEY_MEDIA_REWIND, KEY_MENU, KEY_MUTE, KEY_POWER, KEY_VOLUME_DOWN, KEY_VOLUME_UP,
};

const VIDEO_W: usize = 1024;
const VIDEO_H: usize = 576;
/// 投屏用 adb forward 的本地端口。socket 用固定名 "scrcpy": scrcpy 官方客户端
/// 每次都用随机 scid, 这个固定名正好没人占
const STREAM_PORT: u16 = 27184;
/// 长按多少毫秒后开始连发
const REPEAT_DELAY: Duration = Duration::from_millis(450);
const REPEAT_EVERY: Duration = Duration::from_millis(140);

fn main() -> eframe::Result<()> {
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("电视遥控器")
            .with_inner_size([1180.0, 760.0]),
        ..Default::default()
    };
    eframe::run_native("电视遥控器", options, Box::new(|cc| Ok(Box::new(TvApp::new(cc)))))
}

struct VideoPipe {
    server: Child,
    ffmpeg: Child,
    rx: mpsc::Receiver<Vec<u8>>,
}

struct TvApp {
    conn: Arc<Mutex<ConnState>>,
    video: Option<VideoPipe>,
    texture: Option<egui::TextureHandle>,
    held: Option<(i32, Instant, Instant)>, // 键值, 按下时刻, 上次发出
    auto_cast: bool,
    cast_attempted: bool,
    status: String,
    prev_keys: [bool; 7],
}

impl TvApp {
    fn new(cc: &eframe::CreationContext<'_>) -> Self {
        load_cjk_font(&cc.egui_ctx);
        let conn = Arc::new(Mutex::new(ConnState::default()));
        spawn_keeper(conn.clone());
        Self {
            conn,
            video: None,
            texture: None,
            held: None,
            auto_cast: true,
            cast_attempted: false,
            status: String::new(),
            prev_keys: [false; 7],
        }
    }

    fn serial(&self) -> Option<String> {
        self.conn.lock().unwrap().serial.clone()
    }

    /// 启动直连投屏: scrcpy-server(standalone/raw_stream) -> adb forward ->
    /// ffmpeg 解码 -> RGBA 帧。
    fn start_video(&mut self, ctx: &egui::Context) {
        if self.video.is_some() {
            return;
        }
        let Some(serial) = self.serial() else {
            self.status = "电视未连接, 无法投屏".to_string();
            return;
        };
        // 1) 推服务端上电视(几百 KB)。adb 偶尔会无声失败, 推完校验大小, 不行重试
        if !push_server_checked(&serial) {
            self.status = "推送 scrcpy-server 到电视失败(adb 异常)".to_string();
            return;
        }
        // 2) 本机端口 -> 设备抽象 socket
        let fwd = format!("tcp:{STREAM_PORT}");
        let _ = adb_ok(&serial, &["forward", "--remove", &fwd]);
        if !adb_ok(&serial, &["forward", &fwd, "localabstract:scrcpy"]) {
            self.status = "建立 adb forward 失败".to_string();
            return;
        }
        // 3) 设备侧跑服务端: 纯视频流, 无音频无控制(控制走 adb keyevent)。
        // stderr 落盘, 起不来时能看到原因
        let version = scrcpy_version();
        let shell = format!(
            "CLASSPATH=/data/local/tmp/scrcpy-server.jar app_process / \
             com.genymobile.scrcpy.Server {version} tunnel_forward=true control=false \
             audio=false cleanup=false raw_stream=true max_size=1024 max_fps=30 \
             stay_awake=true log_level=error"
        );
        let Ok(server) = Command::new("adb")
            .args(["-s", &serial, "shell", &shell])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(std::fs::File::create("/tmp/tv-scr-server.log").map(Stdio::from).unwrap_or_else(|_| Stdio::null()))
            .spawn()
        else {
            self.status = "启动电视端推流失败".to_string();
            return;
        };
        // 4) 服务端起来要一两秒。ffmpeg 连接被拒就立刻重试, 直到它能活着
        let mut ffmpeg = None;
        for _ in 0..15 {
            match spawn_ffmpeg() {
                Ok(child) => {
                    thread_sleep(800);
                    let mut child = child;
                    if child.try_wait().ok().flatten().is_none() {
                        ffmpeg = Some(child);
                        break;
                    }
                }
                Err(_) => thread_sleep(500),
            }
        }
        let Some(mut ffmpeg) = ffmpeg else {
            let mut server = server;
            let _ = server.kill();
            self.status = "电视端推流没起来(ffmpeg 连不上)".to_string();
            return;
        };
        let mut out = ffmpeg.stdout.take().unwrap();
        let (tx, rx) = mpsc::channel();
        let frame_bytes = VIDEO_W * VIDEO_H * 4;
        std::thread::spawn(move || {
            let mut buf = vec![0u8; frame_bytes];
            loop {
                match out.read_exact(&mut buf) {
                    Ok(()) => {
                        if tx.send(buf.clone()).is_err() {
                            break;
                        }
                    }
                    Err(_) => break,
                }
            }
        });
        ctx.request_repaint();
        self.video = Some(VideoPipe { server, ffmpeg, rx });
        self.status = format!("投屏中 ({serial})");
    }

    fn stop_video(&mut self) {
        if let Some(mut pipe) = self.video.take() {
            let _ = pipe.ffmpeg.kill();
            let _ = pipe.server.kill();
        }
        if let Some(serial) = self.serial() {
            let _ = adb_ok(&serial, &["forward", "--remove", &format!("tcp:{STREAM_PORT}")]);
        }
        self.texture = None;
        self.status = "投屏已停止".to_string();
    }

    /// 带长按连发的按钮。可连发的键按住会重复发。
    fn key_button(&mut self, ui: &mut egui::Ui, label: &str, code: i32, repeatable: bool) {
        let resp = ui.add(egui::Button::new(label).min_size(egui::vec2(76.0, 46.0)));
        let now = Instant::now();
        if resp.clicked() {
            if let Some(serial) = self.serial() {
                send_key_async(serial, code);
            }
        }
        if repeatable && resp.is_pointer_button_down_on() {
            match self.held {
                Some((held, at, last)) if held == code => {
                    if now.saturating_duration_since(at) > REPEAT_DELAY
                        && now.saturating_duration_since(last) > REPEAT_EVERY
                    {
                        if let Some(serial) = self.serial() {
                            send_key_async(serial, code);
                        }
                        self.held = Some((code, at, now));
                    }
                }
                _ => self.held = Some((code, now, now)),
            }
        } else if let Some((held, _, _)) = self.held {
            if held == code {
                self.held = None;
            }
        }
    }

    /// 键盘直控: 方向/回车/退格/Esc, 按下沿触发一次。
    fn keyboard_keys(&mut self, ctx: &egui::Context) {
        let keys = [
            (egui::Key::ArrowUp, KEY_DPAD_UP),
            (egui::Key::ArrowDown, KEY_DPAD_DOWN),
            (egui::Key::ArrowLeft, KEY_DPAD_LEFT),
            (egui::Key::ArrowRight, KEY_DPAD_RIGHT),
            (egui::Key::Enter, KEY_DPAD_CENTER),
            (egui::Key::Backspace, KEY_BACK),
            (egui::Key::Escape, KEY_BACK),
        ];
        let mut down = [false; 7];
        for (i, (key, _)) in keys.iter().enumerate() {
            down[i] = ctx.input(|i| i.key_down(*key));
        }
        for (i, (_, code)) in keys.iter().enumerate() {
            if down[i] && !self.prev_keys[i] {
                if let Some(serial) = self.serial() {
                    send_key_async(serial, *code);
                }
            }
        }
        self.prev_keys = down;
    }
}

impl eframe::App for TvApp {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        self.keyboard_keys(ctx);

        // 取最新一帧, 旧的丢掉(落后太多没有意义)
        if let Some(pipe) = &mut self.video {
            let mut latest = None;
            while let Ok(frame) = pipe.rx.try_recv() {
                latest = Some(frame);
            }
            if let Some(frame) = latest {
                let image = egui::ColorImage::from_rgba_unmultiplied([VIDEO_W, VIDEO_H], &frame);
                match &mut self.texture {
                    Some(tex) => tex.set(image, egui::TextureOptions::LINEAR),
                    None => self.texture = Some(ctx.load_texture("tv", image, egui::TextureOptions::LINEAR)),
                }
            }
            // ffmpeg/服务端退出 = 投屏结束
            let dead = {
                let pipe = self.video.as_mut().unwrap();
                pipe.ffmpeg.try_wait().ok().flatten().is_some()
                    || pipe.server.try_wait().ok().flatten().is_some()
            };
            if dead {
                self.stop_video();
            }
        }

        // 连上后自动投屏(只自动试一次)
        if self.auto_cast && !self.cast_attempted && self.serial().is_some() {
            self.cast_attempted = true;
            self.start_video(ctx);
        }

        egui::TopBottomPanel::bottom("status").show(ctx, |ui| {
            let (serial, note) = {
                let st = self.conn.lock().unwrap();
                (st.serial.clone().unwrap_or_else(|| "未连接".into()), st.note.clone())
            };
            ui.horizontal(|ui| {
                ui.label(format!("电视: {serial}"));
                ui.separator();
                ui.label(&note);
                ui.separator();
                if ui.button("唤醒 (WOL)").clicked() {
                    let conn = self.conn.clone();
                    std::thread::spawn(move || tv_remote::ensure_connected(&conn));
                }
                if self.video.is_some() {
                    if ui.button("停止投屏").clicked() {
                        self.stop_video();
                    }
                } else if ui.button("投屏").clicked() {
                    self.start_video(ctx);
                }
            });
            if !self.status.is_empty() {
                ui.label(&self.status);
            }
        });

        egui::SidePanel::right("remote").resizable(false).show(ctx, |ui| {
            ui.add_space(6.0);
            ui.checkbox(&mut self.auto_cast, "连上后自动投屏");
            ui.add_space(4.0);

            self.key_button(ui, "⏻ 电源", KEY_POWER, false);
            ui.horizontal(|ui| {
                self.key_button(ui, "主页", KEY_HOME, false);
                self.key_button(ui, "返回", KEY_BACK, false);
                self.key_button(ui, "菜单", KEY_MENU, false);
            });

            ui.add_space(6.0);
            let btn = |ui: &mut egui::Ui, app: &mut TvApp, label: &str, code: i32| {
                app.key_button(ui, label, code, true)
            };
            ui.horizontal(|ui| {
                ui.add_space(82.0);
                btn(ui, self, "↑", KEY_DPAD_UP);
            });
            ui.horizontal(|ui| {
                btn(ui, self, "←", KEY_DPAD_LEFT);
                btn(ui, self, "OK", KEY_DPAD_CENTER);
                btn(ui, self, "→", KEY_DPAD_RIGHT);
            });
            ui.horizontal(|ui| {
                ui.add_space(82.0);
                btn(ui, self, "↓", KEY_DPAD_DOWN);
            });

            ui.add_space(6.0);
            ui.horizontal(|ui| {
                self.key_button(ui, "音量−", KEY_VOLUME_DOWN, true);
                self.key_button(ui, "静音", KEY_MUTE, false);
                self.key_button(ui, "音量＋", KEY_VOLUME_UP, true);
            });
            ui.horizontal(|ui| {
                self.key_button(ui, "频道−", KEY_CHANNEL_DOWN, false);
                self.key_button(ui, "频道＋", KEY_CHANNEL_UP, false);
            });

            ui.add_space(6.0);
            ui.horizontal(|ui| {
                self.key_button(ui, "⏯ 播放/暂停", KEY_MEDIA_PLAY_PAUSE, false);
                self.key_button(ui, "⏪", KEY_MEDIA_REWIND, false);
                self.key_button(ui, "⏩", KEY_MEDIA_FAST_FORWARD, false);
            });
            ui.horizontal(|ui| {
                self.key_button(ui, "上一集", KEY_MEDIA_PREVIOUS, false);
                self.key_button(ui, "下一集", KEY_MEDIA_NEXT, false);
            });

            ui.add_space(6.0);
            for row in 0..3 {
                ui.horizontal(|ui| {
                    for col in 1..=3 {
                        let digit = row * 3 + col;
                        let code = tv_remote::KEY_DIGIT0 + digit;
                        self.key_button(ui, &digit.to_string(), code, false);
                    }
                });
            }
            ui.horizontal(|ui| {
                ui.add_space(82.0);
                self.key_button(ui, "0", tv_remote::KEY_DIGIT0, false);
            });
            ui.add_space(8.0);
            ui.label(
                egui::RichText::new("键盘: 方向键/回车/退格(=返回)\n直接生效")
                    .small()
                    .color(egui::Color32::GRAY),
            );
        });

        egui::CentralPanel::default().show(ctx, |ui| {
            if let Some(tex) = &self.texture {
                let rect = ui.available_rect_before_wrap();
                let tex_size = tex.size_vec2();
                let scale = (rect.width() / tex_size.x).min(rect.height() / tex_size.y);
                let size = tex_size * scale;
                let pos = rect.center() - size / 2.0;
                ui.painter().image(
                    tex.id(),
                    egui::Rect::from_min_size(pos, size),
                    egui::Rect::from_min_max(egui::pos2(0.0, 0.0), egui::pos2(1.0, 1.0)),
                    egui::Color32::WHITE,
                );
            } else {
                ui.centered_and_justified(|ui| {
                    ui.label(
                        egui::RichText::new(
                            if self.video.is_some() {
                                "已连接, 等电视画面变化…(静止画面编码器不发帧, 属正常)"
                            } else {
                                "点右侧「投屏」或等自动投屏"
                            },
                        )
                        .size(20.0)
                        .color(egui::Color32::GRAY),
                    );
                });
            }
        });
    }
}

impl Drop for TvApp {
    fn drop(&mut self) {
        if let Some(mut pipe) = self.video.take() {
            let _ = pipe.ffmpeg.kill();
            let _ = pipe.server.kill();
        }
    }
}

/// 运行一条 adb 命令并等它结束, 返回是否成功
fn adb_ok(serial: &str, args: &[&str]) -> bool {
    Command::new("adb")
        .arg("-s")
        .arg(serial)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map(|s| s.success())
        .unwrap_or(false)
}

/// 推送 scrcpy-server 到电视并校验落地大小(和本机文件一致才算成功)
fn push_server_checked(serial: &str) -> bool {
    let local_size = std::fs::metadata("/usr/share/scrcpy/scrcpy-server")
        .map(|m| m.len())
        .unwrap_or(0);
    for _ in 0..3 {
        if adb_ok(serial, &[
            "push",
            "/usr/share/scrcpy/scrcpy-server",
            "/data/local/tmp/scrcpy-server.jar",
        ]) {
            let out = Command::new("adb")
                .args(["-s", serial, "shell", "stat", "-c", "%s", "/data/local/tmp/scrcpy-server.jar"])
                .output();
            if let Ok(out) = out {
                let size: u64 = String::from_utf8_lossy(&out.stdout).trim().parse().unwrap_or(0);
                if size == local_size && local_size > 0 {
                    return true;
                }
            }
        }
        thread_sleep(600);
    }
    false
}

/// 本机 scrcpy 的版本号(设备上的服务端要求版本一致)
fn scrcpy_version() -> String {
    Command::new("scrcpy")
        .arg("--version")
        .output()
        .ok()
        .and_then(|o| String::from_utf8(o.stdout).ok())
        .and_then(|s| s.lines().next().map(str::to_string))
        .and_then(|line| line.split_whitespace().last().map(str::to_string))
        .filter(|v| v.chars().next().is_some_and(|c| c.is_ascii_digit()))
        .unwrap_or_else(|| "4.1".to_string())
}

fn spawn_ffmpeg() -> std::io::Result<Child> {
    Command::new("ffmpeg")
        .args([
            "-hide_banner",
            "-loglevel",
            "error",
            "-fflags",
            "nobuffer",
            "-f",
            "h264",
            "-framerate",
            "30",
            "-i",
            &format!("tcp://127.0.0.1:{STREAM_PORT}"),
            "-vf",
            &format!("scale={VIDEO_W}:{VIDEO_H}"),
            "-f",
            "rawvideo",
            "-pix_fmt",
            "rgba",
            "-",
        ])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
}

fn thread_sleep(ms: u64) {
    std::thread::sleep(Duration::from_millis(ms));
}

/// egui 自带字体不含中文, 从系统 Noto Sans CJK 加载(TTC 取第一个 face)。
fn load_cjk_font(ctx: &egui::Context) {
    let candidates = [
        "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc",
        "/usr/share/fonts/noto-cjk/NotoSansCJK-Bold.ttc",
        "/usr/share/fonts/noto-cjk/NotoSansCJK-Light.ttc",
    ];
    for path in candidates {
        if let Ok(bytes) = std::fs::read(path) {
            let mut fonts = egui::FontDefinitions::default();
            fonts
                .font_data
                .insert("cjk".into(), egui::FontData::from_owned(bytes).into());
            if let Some(family) = fonts.families.get_mut(&egui::FontFamily::Proportional) {
                family.insert(0, "cjk".to_owned());
            }
            ctx.set_fonts(fonts);
            return;
        }
    }
    eprintln!("[警告] 没找到 Noto Sans CJK, 中文会显示成方框");
}
