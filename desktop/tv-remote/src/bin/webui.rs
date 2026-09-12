// 网页版遥控器(备选入口): 本进程用 std::net 伺候一个静态遥控页。
// 主界面是 GUI 版(src/main.rs), 这个只在想用浏览器遥控时手启:
//   cargo run --release --bin webui

use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::process::{Child, Command, Stdio};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

use tv_remote::{spawn_keeper, ConnState};

const LISTEN: &str = "127.0.0.1:18799";

struct State {
    conn: Arc<Mutex<ConnState>>,
    scrcpy: Option<Child>,
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let conn = Arc::new(Mutex::new(ConnState::default()));
    spawn_keeper(conn.clone());
    let state = Arc::new(Mutex::new(State { conn, scrcpy: None }));

    let listener = match TcpListener::bind(LISTEN) {
        Ok(listener) => listener,
        Err(_) => {
            if !args.iter().any(|a| a == "--no-open") {
                let _ = Command::new("xdg-open").arg(format!("http://{LISTEN}")).spawn();
            }
            return;
        }
    };
    eprintln!("网页版遥控器: http://{LISTEN}");

    if !args.iter().any(|a| a == "--no-open") {
        let url = format!("http://{LISTEN}");
        thread::spawn(move || {
            thread::sleep(Duration::from_millis(600));
            let _ = Command::new("xdg-open").arg(url).spawn();
        });
    }

    for stream in listener.incoming() {
        if let Ok(stream) = stream {
            let state = state.clone();
            thread::spawn(move || handle_conn(stream, state));
        }
    }
}

fn handle_conn(mut stream: TcpStream, state: Arc<Mutex<State>>) {
    let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
    let mut buf = [0u8; 4096];
    let n = stream.read(&mut buf).unwrap_or(0);
    if n == 0 {
        return;
    }
    let req = String::from_utf8_lossy(&buf[..n]);
    let first = req.lines().next().unwrap_or("");
    let mut parts = first.split_whitespace();
    let method = parts.next().unwrap_or("");
    let target = parts.next().unwrap_or("/");
    let (path, query) = match target.find('?') {
        Some(i) => (&target[..i], &target[i + 1..]),
        None => (target, ""),
    };
    let params = parse_query(query);
    let (body, content_type) = route(method, path, &params, &state);
    respond(&mut stream, &body, content_type);
}

fn route(
    method: &str,
    path: &str,
    params: &HashMap<String, String>,
    state: &Arc<Mutex<State>>,
) -> (String, &'static str) {
    if path == "/" {
        return (PAGE.to_string(), "text/html; charset=utf-8");
    }
    if path == "/status" {
        let (serial, note) = {
            let st = state.lock().unwrap();
            let conn = st.conn.lock().unwrap();
            (
                conn.serial.clone().unwrap_or_else(|| "未连接".to_string()),
                conn.note.clone(),
            )
        };
        let mut st = state.lock().unwrap();
        let mut scrcpy = "未启动";
        if let Some(child) = &mut st.scrcpy {
            if child.try_wait().ok().flatten().is_none() {
                scrcpy = "运行中";
            }
        }
        return (
            format!("serial={serial}\nscrcpy={scrcpy}\nnote={note}\n"),
            "text/plain; charset=utf-8",
        );
    }
    if path == "/key" && method == "GET" {
        let code = params.get("code").cloned().unwrap_or_default();
        if code.is_empty() || !code.chars().all(|c| c.is_ascii_digit()) {
            return ("err 参数不对\n".to_string(), "text/plain; charset=utf-8");
        }
        let serial = state.lock().unwrap().conn.lock().unwrap().serial.clone();
        return match serial {
            Some(serial) => match tv_remote::send_key(&serial, code.parse().unwrap_or(0)) {
                Ok(()) => ("ok\n".to_string(), "text/plain; charset=utf-8"),
                Err(e) => (format!("err {e}\n"), "text/plain; charset=utf-8"),
            },
            None => ("err 电视未连接\n".to_string(), "text/plain; charset=utf-8"),
        };
    }
    if path == "/scrcpy" {
        return (start_scrcpy(state), "text/plain; charset=utf-8");
    }
    if path == "/wake" {
        let conn = state.lock().unwrap().conn.clone();
        thread::spawn(move || tv_remote::ensure_connected(&conn));
        return ("ok\n".to_string(), "text/plain; charset=utf-8");
    }
    ("not_found\n".to_string(), "text/plain; charset=utf-8")
}

fn start_scrcpy(state: &Arc<Mutex<State>>) -> String {
    let serial = state.lock().unwrap().conn.lock().unwrap().serial.clone();
    let Some(serial) = serial else {
        return "err 电视未连接\n".to_string();
    };
    let mut st = state.lock().unwrap();
    if let Some(child) = &mut st.scrcpy {
        if child.try_wait().ok().flatten().is_none() {
            return "已在运行\n".to_string();
        }
    }
    match Command::new("scrcpy")
        .args(["-s", &serial, "--no-audio"])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
    {
        Ok(child) => {
            st.scrcpy = Some(child);
            "ok\n".to_string()
        }
        Err(e) => format!("err 启动 scrcpy 失败: {e}\n"),
    }
}

fn parse_query(query: &str) -> HashMap<String, String> {
    let mut map = HashMap::new();
    for pair in query.split('&') {
        if pair.is_empty() {
            continue;
        }
        match pair.find('=') {
            Some(i) => map.insert(pair[..i].to_string(), pair[i + 1..].to_string()),
            None => map.insert(pair.to_string(), String::new()),
        };
    }
    map
}

fn respond(stream: &mut TcpStream, body: &str, content_type: &str) {
    let bytes = body.as_bytes();
    let head = format!(
        "HTTP/1.1 200 OK\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
        bytes.len()
    );
    let _ = stream.write_all(head.as_bytes());
    let _ = stream.write_all(bytes);
}

/// 遥控器页面: 按键 + 键盘映射 + 长按连发, 全部经 fetch('/key?code=N') 发出。
const PAGE: &str = r#"<!doctype html>
<html lang="zh">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>电视遥控器</title>
<style>
body{background:#0d1117;color:#f0f6fc;font-family:sans-serif;margin:0;
     display:flex;flex-direction:column;align-items:center;min-height:100vh;
     user-select:none;-webkit-user-select:none}
h1{font-size:18px;color:#8b949e;margin:14px 0 8px}
.row{display:flex;gap:10px;margin:5px;flex-wrap:wrap;justify-content:center}
button{background:#161b22;border:1px solid #30363d;color:#f0f6fc;border-radius:12px;
       font-size:20px;min-width:78px;height:54px;cursor:pointer;touch-action:none}
button:active{background:#1f6feb;transform:scale(.95)}
.pad{display:grid;grid-template-columns:repeat(3,78px);gap:10px;margin:8px}
.pad button{height:64px;font-size:26px}
.ok{background:#1f883d}
#digits button{min-width:52px;font-size:18px}
#status{white-space:pre;color:#8b949e;font-size:13px;margin:10px 0 24px}
.big{min-width:150px}
</style>
</head>
<body oncontextmenu="return false">
<h1>电视遥控器</h1>
<div class="row">
  <button onclick="k(26)">⏻ 电源</button>
  <button onclick="k(3)">主页</button>
  <button onclick="k(4)">返回</button>
  <button onclick="k(82)">菜单</button>
</div>
<div class="pad">
  <span></span><button onmousedown="h(19)" onmouseup="u()" onmouseleave="u()">↑</button><span></span>
  <button onmousedown="h(21)" onmouseup="u()" onmouseleave="u()">←</button><button class="ok" onmousedown="h(23)" onmouseup="u()" onmouseleave="u()">OK</button><button onmousedown="h(22)" onmouseup="u()" onmouseleave="u()">→</button>
  <span></span><button onmousedown="h(20)" onmouseup="u()" onmouseleave="u()">↓</button><span></span>
</div>
<div class="row">
  <button onmousedown="h(25)" onmouseup="u()" onmouseleave="u()">音量−</button>
  <button onclick="k(164)">静音</button>
  <button onmousedown="h(24)" onmouseup="u()" onmouseleave="u()">音量＋</button>
</div>
<div class="row">
  <button onclick="k(167)">频道−</button>
  <button onclick="k(166)">频道＋</button>
</div>
<div class="row" id="digits"></div>
<div class="row">
  <button class="big" onclick="fetch('/scrcpy')">打开投屏 (scrcpy)</button>
  <button class="big" onclick="fetch('/wake')">唤醒电视 (WOL)</button>
</div>
<div id="status">…</div>
<script>
function k(c){fetch('/key?code='+c).catch(()=>{})}
let t=null,iv=null;
function h(c){u();k(c);t=setTimeout(()=>{iv=setInterval(()=>k(c),140)},450)}
function u(){clearTimeout(t);clearInterval(iv)}
let d=document.getElementById('digits');
for(let i=1;i<=9;i++){let b=document.createElement('button');b.textContent=i;b.onclick=()=>k(7+i);d.appendChild(b)}
let b0=document.createElement('button');b0.textContent='0';b0.onclick=()=>k(7);d.appendChild(b0);
const map={ArrowUp:19,ArrowDown:20,ArrowLeft:21,ArrowRight:22,Enter:23,Backspace:4,Escape:4,'+':24,'-':25};
addEventListener('keydown',e=>{const c=map[e.key];if(c!=null){e.preventDefault();if(!e.repeat)k(c)}});
async function s(){try{const r=await fetch('/status');document.getElementById('status').textContent=await r.text()}catch(e){document.getElementById('status').textContent='本机服务没响应'}setTimeout(s,2000)}
s();
</script>
</body>
</html>"#;
