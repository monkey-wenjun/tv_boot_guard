// 电视遥控器公共部分: adb 连接保持 / WOL 唤醒 / 按键转发。
// GUI(src/main.rs) 和网页版(src/bin/webui.rs) 共用。

use std::process::Command;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

/// 电视的两个网络身份(有线优先), 与 tools/tv-common.sh 保持一致
pub const TV_ETH: &str = "192.168.1.162:5555";
pub const TV_WIFI: &str = "192.168.1.168:5555";
pub const MAC_ETH: &str = "90:3c:1d:29:c1:2c";
pub const MAC_WIFI: &str = "bc:5c:17:06:55:5c";

/// 唤醒后等电视网络/adb 起来的总时长。测试时把时间放宽: 冷启动 + NTP 校时
/// 可能要好几分钟, 别 30 秒就放弃
pub const WAKE_WAIT: Duration = Duration::from_secs(300);
pub const RETRY_EVERY: Duration = Duration::from_secs(5);
/// 连接断开后多久重新尝试一轮
pub const RECHECK_EVERY: Duration = Duration::from_secs(30);

/// Android KeyEvent 键值(常用的一部分)
pub const KEY_HOME: i32 = 3;
pub const KEY_BACK: i32 = 4;
pub const KEY_DIGIT0: i32 = 7; // 0-9 连续: KEYCODE_0=7 ... KEYCODE_9=16
pub const KEY_DPAD_UP: i32 = 19;
pub const KEY_DPAD_DOWN: i32 = 20;
pub const KEY_DPAD_LEFT: i32 = 21;
pub const KEY_DPAD_RIGHT: i32 = 22;
pub const KEY_DPAD_CENTER: i32 = 23;
pub const KEY_POWER: i32 = 26;
pub const KEY_VOLUME_UP: i32 = 24;
pub const KEY_VOLUME_DOWN: i32 = 25;
pub const KEY_MENU: i32 = 82;
pub const KEY_MUTE: i32 = 164;
pub const KEY_CHANNEL_UP: i32 = 166;
pub const KEY_CHANNEL_DOWN: i32 = 167;
/// 媒体控制(播放暂停/上下集/快进快退), 哔哩哔哩电视版都认这些键
pub const KEY_MEDIA_PLAY_PAUSE: i32 = 85;
pub const KEY_MEDIA_NEXT: i32 = 87;
pub const KEY_MEDIA_PREVIOUS: i32 = 88;
pub const KEY_MEDIA_FAST_FORWARD: i32 = 96;
pub const KEY_MEDIA_REWIND: i32 = 97;

#[derive(Default)]
pub struct ConnState {
    pub serial: Option<String>,
    pub note: String,
}

pub fn set_serial(state: &Arc<Mutex<ConnState>>, serial: Option<String>) {
    state.lock().unwrap().serial = serial;
}

pub fn set_note(state: &Arc<Mutex<ConnState>>, note: &str) {
    let mut st = state.lock().unwrap();
    if st.note != note {
        eprintln!("[状态] {note}");
        st.note = note.to_string();
    }
}

/// 常驻后台线程: 保持 adb 连接可用, 掉了就重连, 睡着就唤醒。
pub fn spawn_keeper(state: Arc<Mutex<ConnState>>) {
    thread::spawn(move || loop {
        ensure_connected(&state);
        thread::sleep(RECHECK_EVERY);
    });
}

pub fn ensure_connected(state: &Arc<Mutex<ConnState>>) {
    {
        let st = state.lock().unwrap();
        if let Some(serial) = &st.serial {
            if adb_ready(serial) {
                return;
            }
        }
    }
    set_serial(state, None);
    set_note(state, "正在连接电视…");

    for addr in [TV_ETH, TV_WIFI] {
        if adb_ready(addr) {
            set_serial(state, Some(addr.to_string()));
            set_note(state, "已连接");
            return;
        }
    }
    for addr in [TV_ETH, TV_WIFI] {
        adb_connect(addr);
        if adb_ready(addr) {
            set_serial(state, Some(addr.to_string()));
            set_note(state, "已连接");
            return;
        }
    }

    // 没连上: 多半是睡着了。发 WOL 后耐心等 —— 冷启动到 adbd 可用可能要几分钟
    set_note(state, "电视未响应, 已发唤醒包, 最长等 5 分钟…");
    send_wol();
    let deadline = Instant::now() + WAKE_WAIT;
    while Instant::now() < deadline {
        thread::sleep(RETRY_EVERY);
        for addr in [TV_ETH, TV_WIFI] {
            adb_connect(addr);
            if adb_ready(addr) {
                set_serial(state, Some(addr.to_string()));
                set_note(state, "已连接(唤醒后)");
                return;
            }
        }
    }
    set_note(state, "等待唤醒超时, 稍后会再试");
}

pub fn adb_ready(addr: &str) -> bool {
    let output = Command::new("adb").args(["-s", addr, "get-state"]).output();
    match output {
        Ok(out) => out.status.success() && String::from_utf8_lossy(&out.stdout).trim() == "device",
        Err(_) => false,
    }
}

pub fn adb_connect(addr: &str) {
    let _ = Command::new("adb")
        .args(["connect", addr])
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .status();
}

/// 给两块网卡都发 WOL 魔法包(全局广播 + 本网段定向广播)。
pub fn send_wol() {
    for mac in [MAC_ETH, MAC_WIFI] {
        let bytes: Vec<u8> = mac
            .split(':')
            .filter_map(|part| u8::from_str_radix(part, 16).ok())
            .collect();
        if bytes.len() != 6 {
            continue;
        }
        let mut packet = vec![0xFFu8; 6];
        for _ in 0..16 {
            packet.extend_from_slice(&bytes);
        }
        for dest in [("255.255.255.255", 9), ("192.168.1.255", 9)] {
            if let Ok(sock) = std::net::UdpSocket::bind("0.0.0.0:0") {
                let _ = sock.set_broadcast(true);
                let _ = sock.send_to(&packet, dest);
            }
        }
    }
}

pub fn send_key(serial: &str, code: i32) -> Result<(), String> {
    let out = Command::new("adb")
        .args(["-s", serial, "shell", "input", "keyevent", &code.to_string()])
        .output()
        .map_err(|e| format!("adb 启动失败: {e}"))?;
    if out.status.success() {
        Ok(())
    } else {
        Err(format!(
            "adb 退出码 {:?}, {}",
            out.status.code(),
            String::from_utf8_lossy(&out.stderr).trim()
        ))
    }
}

/// 后台线程发键, GUI 里直接调免得卡界面。
pub fn send_key_async(serial: String, code: i32) {
    thread::spawn(move || {
        if let Err(e) = send_key(&serial, code) {
            eprintln!("[按键] {code} 失败: {e}");
        }
    });
}
