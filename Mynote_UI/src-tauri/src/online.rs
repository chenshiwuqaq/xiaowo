use crate::*;
use std::io::{BufRead, BufReader, Read};
use std::sync::atomic::{AtomicBool, Ordering};
use tauri::ipc::Channel;

// Only first-party, fixed navigation. No query parameters, local paths or authorization tokens.
pub fn web(q: &Value) -> Result<Value> {
    use windows_sys::Win32::UI::Shell::ShellExecuteW;
    let plugin_path;
    let path = match q["page"].as_str() {
        Some("plugin") => {
            let nonce = uuid::Uuid::parse_str(q["nonce"].as_str().ok_or("无效授权链接")?)?;
            plugin_path = format!("/api/auth/plugin-start/{nonce}");
            &plugin_path
        }
        Some("market") => "/market",
        Some("settings") => "/settings",
        Some("notes") => "/notes",
        Some("login") => "/login",
        _ => return Err("页面不可用".into()),
    };
    let url: Vec<u16> = format!("https://47.121.202.205{path}\0")
        .encode_utf16()
        .collect();
    let null = std::ptr::null();
    let code =
        unsafe { ShellExecuteW(std::ptr::null_mut(), null, url.as_ptr(), null, null, 1) } as isize;
    if code <= 32 {
        return Err("无法打开默认浏览器".into());
    }
    Ok(Value::Null)
}
fn read_stream(
    reader: impl Read,
    stop: &AtomicBool,
    mut emit: impl FnMut(Value) -> bool,
) -> Result<()> {
    for line in BufReader::new(reader.take(8 * 1024 * 1024)).lines() {
        if stop.load(Ordering::Acquire) {
            return Ok(());
        }
        let line = line.map_err(|_| "连接中断，已保留收到的部分回答")?;
        let Some(frame) = line.strip_prefix("data:") else {
            continue;
        };
        let data: Value = serde_json::from_str(frame.trim()).map_err(|_| "无法解析助手响应")?;
        if data["error"] == true {
            return Err("模型请求失败，请检查服务设置".into());
        }
        if data["delta"].is_string() || data["sessionId"].is_number() {
            if !emit(json!({"delta":data["delta"],"sessionId":data["sessionId"]})) {
                return Ok(());
            }
        }
        if data["done"] == true {
            return Ok(());
        }
    }
    Err("模型未返回完成标记，已停止接收".into())
}
#[tauri::command]
pub async fn chat(
    state: tauri::State<'_, Shared>,
    session: String,
    question: String,
    note_id: Option<i64>,
    session_id: Option<i64>,
    channel: Channel<Value>,
) -> std::result::Result<(), String> {
    let shared = state.inner().clone();
    tauri::async_runtime::spawn_blocking(move || -> Result<()> {
        if question.trim().is_empty() || question.encode_utf16().count() > 2000 {
            return Err("提问长度应为 1 到 2000 字".into());
        }
        let flag = Arc::new(AtomicBool::new(false));
        let api = {
            let mut w = shared.lock().map_err(|_| "工作区已锁定")?;
            if w.generation != session {
                return Err("会话已切换".into());
            }
            let db = w.db.as_ref().ok_or("请先登录")?;
            cloud::online(db)?;
            services::check_ids(db, &json!({"data":{"noteId":note_id}}))?;
            let api = w.cloud.clone().ok_or("请登录云端账号")?;
            if w.stream
                .as_ref()
                .is_some_and(|v| !v.load(Ordering::Acquire))
            {
                return Err("已有对话进行中".into());
            }
            w.stream = Some(flag.clone());
            api
        };
        let run = (|| -> Result<()> {
            if flag.load(Ordering::Acquire) {
                return Ok(());
            }
            let response = api
                .request("POST", "/ai/chat/stream")?
                .header("Accept", "text/event-stream")
                .timeout(std::time::Duration::from_secs(180))
                .json(&json!({"question":question,"noteId":note_id,"sessionId":session_id}))
                .send()
                .map_err(|_| "助手连接失败，不会自动重发")?;
            if !response
                .headers()
                .get("content-type")
                .and_then(|v| v.to_str().ok())
                .is_some_and(|s| s.starts_with("text/event-stream"))
            {
                let v: Value =
                    serde_json::from_slice(&https::bytes(response, 65536)?).unwrap_or(Value::Null);
                if v["code"] == 401 {
                    return Err(https::EXPIRED.into());
                }
                return Err("服务未提供对话，请检查网页端模型配置".into());
            }
            read_stream(response, &flag, |s| channel.send(s).is_ok())
        })();
        flag.store(true, Ordering::Release);
        run
    })
    .await
    .map_err(|_| "对话任务中断".to_owned())?
    .map_err(|e| e.to_string())
}

#[test]
fn stream_order_error_cancel() -> Result<()> {
    let input =
        "data: {\"delta\":\"春\"}\n\ndata:{\"delta\":\"日\"}\r\n\r\ndata:{\"done\":true,\"sessionId\":45}\n\n";
    let stop = AtomicBool::new(false);
    let mut s = String::new();
    let mut session_id = None;
    read_stream(input.as_bytes(), &stop, |v| {
        if let Some(id) = v["sessionId"].as_i64() {
            session_id = Some(id);
        }
        s.push_str(v["delta"].as_str().unwrap_or_default());
        true
    })?;
    assert_eq!(s, "春日");
    assert_eq!(session_id, Some(45));
    assert!(read_stream("data:{\"error\":true}\n".as_bytes(), &stop, |_| true).is_err());
    assert!(read_stream("data:{\"delta\":\"未完\"}\n".as_bytes(), &stop, |_| true).is_err());
    stop.store(true, Ordering::Release);
    read_stream(input.as_bytes(), &stop, |_| panic!("cancelled stream"))?;
    Ok(())
}
