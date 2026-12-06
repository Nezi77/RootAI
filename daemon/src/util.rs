use regex_lite::Regex;
use std::process::Stdio;
use std::sync::OnceLock;
use std::time::Duration;
use tokio::process::Command;

pub fn trunc(mut s: String, max: usize) -> String {
    if s.len() > max {
        let mut i = max;
        while !s.is_char_boundary(i) { i -= 1; }
        s.truncate(i);
        s.push_str("\n…[обрезано]");
    }
    s
}

/// Запуск процесса БЕЗ shell (аргументы не интерпретируются). Возвращает (код, stdout+stderr).
pub async fn run(cmd: &str, args: &[&str], secs: u64) -> (i32, String) {
    let fut = Command::new(cmd).args(args).stdin(Stdio::null()).kill_on_drop(true).output();
    match tokio::time::timeout(Duration::from_secs(secs), fut).await {
        Ok(Ok(o)) => {
            let mut s = String::from_utf8_lossy(&o.stdout).into_owned();
            s.push_str(&String::from_utf8_lossy(&o.stderr));
            (o.status.code().unwrap_or(-1), trunc(s, 16000))
        }
        Ok(Err(e)) => (-1, format!("не удалось запустить {cmd}: {e}")),
        Err(_) => (-1, format!("таймаут {secs} с")),
    }
}

pub fn rd(p: &str) -> Option<String> {
    std::fs::read_to_string(p).ok().map(|s| s.trim().to_string())
}

pub fn valid_name(s: &str) -> bool {
    !s.is_empty() && s.len() <= 128 && s.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-'))
}

pub fn sanitize(s: &str) -> String {
    static R: OnceLock<Vec<(Regex, &'static str)>> = OnceLock::new();
    let rs = R.get_or_init(|| {
        vec![
            (Regex::new(r"\b\d{15}\b").unwrap(), "[скрыто]"),
            (Regex::new(r"\b(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\b").unwrap(), "[скрыто]"),
            (Regex::new(r"[\w.+-]+@[\w-]+\.[\w.]+").unwrap(), "[скрыто]"),
            (Regex::new(r"(?i)(serialno\]?[:=\s\[]+)\S+").unwrap(), "${1}[скрыто]"),
        ]
    });
    let mut out = s.to_string();
    for (re, rep) in rs { out = re.replace_all(&out, *rep).into_owned(); }
    out
}

/// Запуск процесса и возврат сырых байт stdout (для screencap).
pub async fn run_bytes(cmd: &str, args: &[&str], secs: u64) -> Result<Vec<u8>, String> {
    let fut = Command::new(cmd).args(args).stdin(Stdio::null()).kill_on_drop(true).output();
    match tokio::time::timeout(Duration::from_secs(secs), fut).await {
        Ok(Ok(o)) if o.status.success() => Ok(o.stdout),
        Ok(Ok(o)) => Err(format!("{cmd}: {}", String::from_utf8_lossy(&o.stderr).trim())),
        Ok(Err(e)) => Err(format!("не удалось запустить {cmd}: {e}")),
        Err(_) => Err(format!("{cmd}: таймаут {secs} с")),
    }
}
