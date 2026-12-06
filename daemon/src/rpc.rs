//! JSON-RPC 2.0 по строкам (NDJSON) поверх UDS или stdio.
use crate::{agent, backup, llm, modgen, tools};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::os::unix::fs::MetadataExt;
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};
use std::sync::{Arc, Mutex};
use tokio::io::{AsyncBufReadExt, AsyncRead, AsyncWrite, AsyncWriteExt, BufReader};
use tokio::sync::{mpsc, oneshot};

type R = Result<Value, (i32, String)>;

pub struct Conn {
    tx: mpsc::UnboundedSender<String>,
    pub cfg: Mutex<llm::Cfg>,
    pub turns: Mutex<Vec<llm::Turn>>,
    pub prompt: Mutex<Option<String>>,
    pub pending: Mutex<HashMap<String, oneshot::Sender<bool>>>,
    pub cancel: AtomicBool,
    pub running: AtomicBool,
}

impl Conn {
    fn send(&self, v: Value) { let _ = self.tx.send(v.to_string()); }
    pub fn event(&self, p: Value) { self.send(json!({"jsonrpc": "2.0", "method": "agent.event", "params": p})); }
    pub fn stage(&self, t: &str) { self.event(json!({"t": "stage", "text": t})); }

    fn deny_all(&self) {
        self.cancel.store(true, SeqCst);
        for (_, tx) in self.pending.lock().unwrap().drain() { let _ = tx.send(false); }
    }

    async fn handle(self: &Arc<Self>, line: String) {
        let v: Value = match serde_json::from_str(&line) { Ok(v) => v, Err(_) => return };
        let id = v.get("id").cloned();
        let method = v["method"].as_str().unwrap_or("").to_string();
        let res = self.dispatch(&method, v.get("params").cloned().unwrap_or(json!({}))).await;
        if let Some(id) = id {
            self.send(match res {
                Ok(r) => json!({"jsonrpc": "2.0", "id": id, "result": r}),
                Err((c, m)) => json!({"jsonrpc": "2.0", "id": id, "error": {"code": c, "message": m}}),
            });
        }
    }

    async fn dispatch(self: &Arc<Self>, m: &str, p: Value) -> R {
        match m {
            "ping" => Ok(json!({"pong": true})),
            "hello" => {
                let uid = std::fs::metadata("/proc/self").map(|m| m.uid()).unwrap_or(u32::MAX);
                Ok(json!({"version": env!("CARGO_PKG_VERSION"), "euid": uid, "root": uid == 0}))
            }
            "config.set" => {
                let mut c = self.cfg.lock().unwrap();
                let g = |k: &str| p[k].as_str().unwrap_or("").to_string();
                *c = llm::Cfg { provider: g("provider"), key: g("key"), model: g("model"), base: g("base"), sanitize: p["sanitize"].as_bool().unwrap_or(true) };
                Ok(json!({"ok": true}))
            }
            "agent.send" => {
                let t = p["text"].as_str().unwrap_or("").to_string();
                if t.trim().is_empty() { return Err((-32602, "пустой текст".into())); }
                let c = self.clone();
                let scr = p["screen"].as_bool().unwrap_or(false);
                tokio::spawn(async move { agent::run(c, t, scr).await });
                Ok(json!({"ok": true}))
            }
            "agent.confirm" => {
                let id = p["id"].as_str().unwrap_or("");
                match self.pending.lock().unwrap().remove(id) {
                    Some(tx) => { let _ = tx.send(p["approve"].as_bool().unwrap_or(false)); Ok(json!({"ok": true})) }
                    None => Err((-32004, "нет ожидающего подтверждения".into())),
                }
            }
            "agent.cancel" => { self.deny_all(); Ok(json!({"ok": true})) }
            "agent.reset" => { self.turns.lock().unwrap().clear(); *self.prompt.lock().unwrap() = None; Ok(json!({"ok": true})) }
            "agent.prompt" => Ok(json!({"text": agent::build_prompt().await})),
            "module.generate" => {
                let req = p["request"].as_str().unwrap_or("").trim().to_string();
                if req.is_empty() { return Err((-32602, "опишите, какой модуль нужен".into())); }
                let cfg = self.cfg.lock().unwrap().clone();
                let info = agent::device_info().await;
                modgen::generate(&cfg, &req, p["previous"].as_str(), &info).await.map_err(|e| (-32000, e))
            }
            "sys.snapshot" => tools::exec("sys_snapshot", &json!({})).await.map(|t| json!({"ok": true, "text": t})).map_err(|e| (-32000, e)),
            "tool.call" => {
                let name = p["name"].as_str().unwrap_or("");
                let args = p.get("args").cloned().unwrap_or(json!({}));
                if tools::classify(name, &args).is_some() && !p["confirmed"].as_bool().unwrap_or(false) {
                    return Err((-32001, "требуется подтверждение пользователя".into()));
                }
                Ok(match tools::exec(name, &args).await { Ok(t) => json!({"ok": true, "text": t}), Err(e) => json!({"ok": false, "text": e}) })
            }
            "backup.list" => Ok(Value::Array(backup::list())),
            "backup.rollback" => Ok(match backup::rollback(p["id"].as_str().unwrap_or("")).await { Ok(t) => json!({"ok": true, "text": t}), Err(e) => json!({"ok": false, "text": e}) }),
            _ => Err((-32601, format!("метод не найден: {m}"))),
        }
    }
}

pub async fn serve<IO>(io: IO)
where IO: AsyncRead + AsyncWrite + Send + 'static {
    let (r, mut w) = tokio::io::split(io);
    let (tx, mut rx) = mpsc::unbounded_channel::<String>();
    tokio::spawn(async move {
        while let Some(l) = rx.recv().await {
            if w.write_all(l.as_bytes()).await.is_err() || w.write_all(b"\n").await.is_err() || w.flush().await.is_err() { break; }
        }
    });
    let conn = Arc::new(Conn {
        tx, cfg: Mutex::new(llm::Cfg::default()), turns: Mutex::new(vec![]), prompt: Mutex::new(None),
        pending: Mutex::new(HashMap::new()), cancel: AtomicBool::new(false), running: AtomicBool::new(false),
    });
    let mut lines = BufReader::new(r).lines();
    while let Ok(Some(line)) = lines.next_line().await {
        let c = conn.clone();
        tokio::spawn(async move { c.handle(line).await });
    }
    conn.deny_all();
}
