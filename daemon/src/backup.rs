//! Бэкапы: перед любым изменением сохраняем исходное состояние. Нет бэкапа — нет изменения.
use crate::util::*;
use serde_json::{json, Value};
use std::fs;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};

static CTR: AtomicU64 = AtomicU64::new(0);

pub fn dir() -> PathBuf {
    let d = std::env::var("ROOTAI_DIR").unwrap_or_else(|_| "/data/adb/rootai/backups".into());
    let p = PathBuf::from(d);
    let _ = fs::create_dir_all(&p);
    p
}

fn now_ms() -> u128 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0)
}

pub fn record(kind: &str, target: &str, data: Value) -> Result<String, String> {
    let id = format!("{}-{}", now_ms(), CTR.fetch_add(1, Ordering::Relaxed));
    let e = json!({"id": id, "ts": now_ms() as u64, "kind": kind, "target": target, "data": data});
    fs::write(dir().join(format!("{id}.json")), e.to_string()).map_err(|e| format!("не удалось создать бэкап: {e}"))?;
    Ok(id)
}

pub fn snapshot_file(path: &str) -> Result<String, String> {
    if std::path::Path::new(path).is_file() {
        let id = format!("{}-{}", now_ms(), CTR.fetch_add(1, Ordering::Relaxed));
        let bak = dir().join(format!("{id}.bak"));
        fs::copy(path, &bak).map_err(|e| format!("не удалось создать бэкап: {e}"))?;
        let e = json!({"id": id, "ts": now_ms() as u64, "kind": "file", "target": path, "data": {"bak": bak.to_string_lossy()}});
        fs::write(dir().join(format!("{id}.json")), e.to_string()).map_err(|e| format!("бэкап: {e}"))?;
        Ok(id)
    } else {
        record("file_new", path, json!({}))
    }
}

pub fn list() -> Vec<Value> {
    let mut v: Vec<Value> = vec![];
    if let Ok(rd) = fs::read_dir(dir()) {
        for e in rd.flatten() {
            if e.path().extension().and_then(|x| x.to_str()) == Some("json") {
                if let Ok(t) = fs::read_to_string(e.path()) {
                    if let Ok(j) = serde_json::from_str::<Value>(&t) { v.push(j); }
                }
            }
        }
    }
    v.sort_by(|a, b| b["ts"].as_u64().cmp(&a["ts"].as_u64()));
    v
}

fn sv<'a>(v: &'a Value, k: &str) -> &'a str { v.get(k).and_then(|x| x.as_str()).unwrap_or("") }

pub async fn rollback(id: &str) -> Result<String, String> {
    if !id.chars().all(|c| c.is_ascii_digit() || c == '-') { return Err("плохой id".into()); }
    let jp = dir().join(format!("{id}.json"));
    let e: Value = serde_json::from_str(&fs::read_to_string(&jp).map_err(|_| "бэкап не найден".to_string())?)
        .map_err(|e| e.to_string())?;
    let kind = sv(&e, "kind");
    let target = sv(&e, "target");
    let d = &e["data"];
    let msg: String = match kind {
        "file" => {
            fs::copy(sv(d, "bak"), target).map_err(|e| format!("восстановление: {e}"))?;
            let _ = fs::remove_file(sv(d, "bak"));
            format!("Файл {target} восстановлен")
        }
        "file_new" => { let _ = fs::remove_file(target); format!("Файл {target} удалён (его не было до изменения)") }
        "sysctl" => {
            fs::write(sv(d, "path"), sv(d, "old")).map_err(|e| format!("sysctl: {e}"))?;
            format!("sysctl {target} = {}", sv(d, "old"))
        }
        "prop" => {
            let (c, o) = run("setprop", &[target, sv(d, "old")], 10).await;
            if c != 0 { return Err(format!("setprop: {o}")); }
            format!("prop {target} возвращён")
        }
        "pm_state" => {
            let (c, o) = if sv(d, "prev") == "enabled" { run("pm", &["enable", target], 20).await }
                         else { run("pm", &["disable-user", "--user", "0", target], 20).await };
            if c != 0 { return Err(o); }
            format!("Состояние {target} возвращено")
        }
        "pm_uninstall" => {
            let (c, o) = run("cmd", &["package", "install-existing", target], 30).await;
            if c != 0 { return Err(format!("не удалось восстановить пакет: {o}")); }
            format!("Пакет {target} восстановлен")
        }
        "module_flag" => {
            crate::tools::module_flag(target, sv(d, "undo"))?;
            format!("Модуль {target}: {}", sv(d, "undo"))
        }
        "module_created" => {
            let dir = sv(d, "dir");
            if !dir.starts_with(&crate::tools::moddir()) || dir.contains("..") { return Err("недопустимый путь".into()); }
            fs::remove_dir_all(dir).map_err(|e| e.to_string())?;
            format!("Модуль {target} удалён")
        }
        _ => return Err("откат для этого действия невозможен".into()),
    };
    let _ = fs::remove_file(jp);
    Ok(msg)
}
