//! LLM-клиент с tool calling и vision: OpenAI-совместимый (OpenAI / Polza.ai / OpenRouter / локальный), Claude, Gemini.
use serde_json::{json, Value};
use std::error::Error;
use std::sync::OnceLock;
use std::time::Duration;

#[derive(Clone, Default)]
pub struct Cfg { pub provider: String, pub key: String, pub model: String, pub base: String, pub sanitize: bool }
#[derive(Clone)]
pub struct Call { pub id: String, pub name: String, pub args: Value, pub raw: Option<Value> }
#[derive(Clone)]
pub enum Turn {
    User(String),
    UserImage { text: String, b64: String, mime: String },
    Assistant { text: String, calls: Vec<Call> },
    Tool { id: String, name: String, text: String },
}
pub struct Reply { pub text: String, pub calls: Vec<Call> }

pub fn has_image(turns: &[Turn]) -> bool { turns.iter().any(|t| matches!(t, Turn::UserImage { .. })) }
fn img_idx(turns: &[Turn]) -> Option<usize> { turns.iter().rposition(|t| matches!(t, Turn::UserImage { .. })) }

// ───────────── Нормализация и проверка настроек ─────────────
pub fn default_base(provider: &str) -> &'static str {
    match provider {
        "openai" => "https://api.openai.com/v1",
        "polza" => "https://api.polza.ai/api/v1",
        "local" => "http://127.0.0.1:11434/v1",
        _ => "",
    }
}

/// Приводит Base URL к виду `scheme://host[/path]` без хвостового слэша и без /chat/completions.
pub fn normalize_base(raw: &str, provider: &str) -> Result<String, String> {
    let mut s = raw.trim().to_string();
    // Если вставили markdown-ссылку «[url](url)» или «<url>» — берём первый http(s)://…
    if let Some(i) = s.find("http://").into_iter().chain(s.find("https://")).min() {
        let tail = &s[i..];
        let end = tail.find(|c: char| c.is_whitespace() || matches!(c, ')' | ']' | '>' | '"' | '\'' | '<' | '(' | '[')).unwrap_or(tail.len());
        let cut = tail[..end].to_string();
        s = cut;
    }
    if s.is_empty() { return Err("Base URL пустой".into()); }
    let lower = s.to_lowercase();
    for sch in ["https", "http"] {
        let pre = format!("{sch}:");
        if lower.starts_with(&pre) && !lower.starts_with(&format!("{sch}://")) {
            s = format!("{sch}://{}", s[pre.len()..].trim_start_matches('/'));
            break;
        }
    }
    if !s.contains("://") {
        let host = s.trim_start_matches('/').split('/').next().unwrap_or("").to_lowercase();
        let local = host.starts_with("localhost") || host.starts_with("127.") || host.starts_with("10.")
            || host.starts_with("192.168.") || host.starts_with("172.") || host.ends_with(".local");
        s = format!("{}://{}", if local { "http" } else { "https" }, s.trim_start_matches('/'));
    }
    let (scheme, rest) = s.split_once("://").ok_or("некорректный URL")?;
    let scheme = scheme.to_lowercase();
    if scheme != "http" && scheme != "https" { return Err(format!("схема «{scheme}» не поддерживается, нужен http или https")); }
    let mut segs: Vec<String> = rest.split('/').map(|p| p.trim()).filter(|p| !p.is_empty()).map(String::from).collect();
    if segs.is_empty() { return Err("в Base URL нет адреса сервера".into()); }
    let host = segs.remove(0);
    let l = segs.len();
    if l >= 2 && segs[l - 2].eq_ignore_ascii_case("chat") && segs[l - 1].eq_ignore_ascii_case("completions") { segs.truncate(l - 2); }
    else if l >= 1 && segs[l - 1].eq_ignore_ascii_case("completions") { segs.truncate(l - 1); }
    let mut out: Vec<String> = vec![];
    for sg in segs {
        let is_ver = sg.len() > 1 && sg.is_ascii() && sg[..1].eq_ignore_ascii_case("v") && sg[1..].chars().all(|c| c.is_ascii_digit());
        if is_ver && out.last().map_or(false, |p| p.eq_ignore_ascii_case(&sg)) { continue; } // /v1/v1 -> /v1
        out.push(sg);
    }
    if provider == "openai" && out.is_empty() { out.push("v1".into()); }
    let mut url = format!("{scheme}://{host}");
    for p in out { url.push('/'); url.push_str(&p); }
    Ok(url)
}

fn clean_key(k: &str) -> Result<String, String> {
    let mut k = k.trim().trim_matches(|c| c == '"' || c == '\'' || c == '`').trim().to_string();
    if k.get(..7).map_or(false, |h| h.eq_ignore_ascii_case("bearer ")) { k = k[7..].trim().to_string(); }
    if k.chars().any(|c| !c.is_ascii_graphic()) {
        return Err("API-ключ содержит пробелы, переводы строк или не-ASCII символы. Вставьте ключ заново, без пробелов и кавычек.".into());
    }
    Ok(k)
}

pub fn prepare(cfg: &Cfg) -> Result<Cfg, String> {
    let provider = cfg.provider.trim().to_lowercase();
    let mut c = cfg.clone();
    c.provider = provider.clone();
    c.model = cfg.model.trim().to_string();
    c.key = if cfg.key.trim().is_empty() { String::new() } else { clean_key(&cfg.key)? };
    if c.model.is_empty() {
        return Err(if provider == "polza" { "Не указана модель. Для Polza.ai вставьте ID модели из каталога (Настройки → Модель).".into() }
                   else { "Не указана модель (Настройки → Модель).".to_string() });
    }
    if provider == "claude" || provider == "gemini" {
        if c.key.is_empty() { return Err("Не указан API-ключ (Настройки).".into()); }
    } else {
        if c.key.is_empty() && provider != "local" { return Err("Не указан API-ключ (Настройки).".into()); }
        let base = if cfg.base.trim().is_empty() { default_base(&provider).to_string() } else { cfg.base.clone() };
        if base.is_empty() { return Err("Не указан Base URL (Настройки).".into()); }
        c.base = normalize_base(&base, &provider)?;
    }
    Ok(c)
}

// ───────────── HTTP ─────────────
fn client() -> &'static reqwest::Client {
    static C: OnceLock<reqwest::Client> = OnceLock::new();
    C.get_or_init(|| reqwest::Client::builder().timeout(Duration::from_secs(180)).build().unwrap())
}

fn explain(e: &reqwest::Error, url: &str) -> String {
    let kind = if e.is_builder() { "Ошибка формирования запроса (builder): некорректный URL или заголовок" }
        else if e.is_connect() { "Нет соединения с сервером (проверьте интернет, адрес и порт)" }
        else if e.is_timeout() { "Таймаут ожидания ответа" }
        else if e.is_request() { "Не удалось отправить запрос" }
        else { "Ошибка сети" };
    let mut chain = e.to_string();
    let mut src = e.source();
    while let Some(x) = src { chain.push_str(&format!(" ← {x}")); src = x.source(); }
    format!("{kind}.\nURL: {url}\nПодробности: {chain}")
}

async fn post(url: &str, headers: &[(&'static str, String)], body: Value) -> Result<Value, String> {
    reqwest::Url::parse(url).map_err(|e| format!("Некорректный URL «{url}»: {e}"))?;
    let mut rb = client().post(url).json(&body);
    for (k, v) in headers {
        let hv = reqwest::header::HeaderValue::from_str(v).map_err(|_| format!("Недопустимое значение заголовка {k} (проверьте ключ на пробелы и спецсимволы)"))?;
        rb = rb.header(*k, hv);
    }
    let r = rb.send().await.map_err(|e| explain(&e, url))?;
    let st = r.status();
    let t = r.text().await.map_err(|e| explain(&e, url))?;
    if !st.is_success() {
        let hint = match st.as_u16() {
            401 | 403 => "Ключ неверный или без доступа к модели.",
            404 => "Адрес не найден: проверьте Base URL (не должно быть лишнего /v1 или неверного пути) и название модели.",
            400 | 422 => "Сервер отклонил запрос: проверьте название модели, поддержку инструментов (tools) и изображений.",
            429 => "Лимит запросов или недостаточно средств на счёте.",
            _ => "",
        };
        return Err(format!("HTTP {} от {url}\n{hint}\nОтвет сервера: {}", st.as_u16(), t.chars().take(500).collect::<String>()));
    }
    serde_json::from_str(&t).map_err(|e| format!("Ответ сервера не JSON ({e}). URL: {url}. Начало ответа: {}", t.chars().take(200).collect::<String>()))
}

fn uid() -> String {
    static N: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
    format!("c{}", N.fetch_add(1, std::sync::atomic::Ordering::Relaxed))
}

pub async fn chat(cfg: &Cfg, system: &str, turns: &[Turn], tools: &[Value]) -> Result<Reply, String> {
    let cfg = &prepare(cfg)?;
    match cfg.provider.as_str() {
        "claude" => claude(cfg, system, turns, tools).await,
        "gemini" => gemini(cfg, system, turns, tools).await,
        _ => openai(cfg, system, turns, tools).await,
    }
}

async fn openai(cfg: &Cfg, system: &str, turns: &[Turn], tools: &[Value]) -> Result<Reply, String> {
    let keep = img_idx(turns);
    let mut msgs = vec![json!({"role": "system", "content": system})];
    for (i, t) in turns.iter().enumerate() {
        match t {
            Turn::User(x) => msgs.push(json!({"role": "user", "content": x})),
            Turn::UserImage { text, b64, mime } => {
                if Some(i) == keep {
                    msgs.push(json!({"role": "user", "content": [
                        {"type": "text", "text": text},
                        {"type": "image_url", "image_url": {"url": format!("data:{mime};base64,{b64}")}}]}));
                } else { msgs.push(json!({"role": "user", "content": format!("{text}\n[старый скриншот опущен]")})); }
            }
            Turn::Assistant { text, calls } => {
                let mut m = json!({"role": "assistant", "content": if text.is_empty() { Value::Null } else { json!(text) }});
                if !calls.is_empty() {
                    m["tool_calls"] = json!(calls.iter().map(|c| json!({"id": c.id, "type": "function",
                        "function": {"name": c.name, "arguments": c.args.to_string()}})).collect::<Vec<_>>());
                }
                msgs.push(m);
            }
            Turn::Tool { id, text, .. } => msgs.push(json!({"role": "tool", "tool_call_id": id, "content": text})),
        }
    }
    let mut body = json!({"model": cfg.model, "messages": msgs});
    if !tools.is_empty() { body["tools"] = json!(tools.iter().map(|t| json!({"type": "function", "function": t})).collect::<Vec<_>>()); }
    let mut h: Vec<(&'static str, String)> = vec![];
    if !cfg.key.is_empty() { h.push(("Authorization", format!("Bearer {}", cfg.key))); }
    let r = post(&format!("{}/chat/completions", cfg.base), &h, body).await?;
    let m = &r["choices"][0]["message"];
    if m.is_null() { return Err(format!("Неожиданный ответ сервера: {}", r.to_string().chars().take(300).collect::<String>())); }
    let text = m["content"].as_str().unwrap_or("").to_string();
    let mut calls = vec![];
    for c in m["tool_calls"].as_array().into_iter().flatten() {
        let a = c["function"]["arguments"].as_str().unwrap_or("{}");
        calls.push(Call { id: c["id"].as_str().map(String::from).unwrap_or_else(uid), name: c["function"]["name"].as_str().unwrap_or("").into(),
            args: serde_json::from_str(if a.trim().is_empty() { "{}" } else { a }).unwrap_or(json!({})), raw: None });
    }
    Ok(Reply { text, calls })
}

async fn claude(cfg: &Cfg, system: &str, turns: &[Turn], tools: &[Value]) -> Result<Reply, String> {
    let keep = img_idx(turns);
    let mut msgs: Vec<Value> = vec![];
    let mut pending: Vec<Value> = vec![];
    for (i, t) in turns.iter().enumerate() {
        match t {
            Turn::Tool { id, text, .. } => { pending.push(json!({"type": "tool_result", "tool_use_id": id, "content": text})); continue; }
            Turn::UserImage { text, b64, mime } => {
                let blocks = if Some(i) == keep {
                    vec![json!({"type": "image", "source": {"type": "base64", "media_type": mime, "data": b64}}), json!({"type": "text", "text": text})]
                } else { vec![json!({"type": "text", "text": format!("{text}\n[старый скриншот опущен]")})] };
                if pending.is_empty() { msgs.push(json!({"role": "user", "content": blocks})); }
                else { pending.extend(blocks); msgs.push(json!({"role": "user", "content": std::mem::take(&mut pending)})); }
                continue;
            }
            _ => {}
        }
        if !pending.is_empty() { msgs.push(json!({"role": "user", "content": std::mem::take(&mut pending)})); }
        match t {
            Turn::User(x) => msgs.push(json!({"role": "user", "content": x})),
            Turn::Assistant { text, calls } => {
                let mut b: Vec<Value> = vec![];
                if !text.trim().is_empty() { b.push(json!({"type": "text", "text": text})); }
                for c in calls { b.push(json!({"type": "tool_use", "id": c.id, "name": c.name, "input": c.args})); }
                if b.is_empty() { b.push(json!({"type": "text", "text": " "})); }
                msgs.push(json!({"role": "assistant", "content": b}));
            }
            _ => {}
        }
    }
    if !pending.is_empty() { msgs.push(json!({"role": "user", "content": pending})); }
    let mut body = json!({"model": cfg.model, "max_tokens": 4096, "system": system, "messages": msgs});
    if !tools.is_empty() {
        body["tools"] = json!(tools.iter().map(|t| json!({"name": t["name"], "description": t["description"], "input_schema": t["parameters"]})).collect::<Vec<_>>());
    }
    let r = post("https://api.anthropic.com/v1/messages",
        &[("x-api-key", cfg.key.clone()), ("anthropic-version", "2023-06-01".into())], body).await?;
    let (mut text, mut calls) = (String::new(), vec![]);
    for b in r["content"].as_array().into_iter().flatten() {
        match b["type"].as_str() {
            Some("text") => text.push_str(b["text"].as_str().unwrap_or("")),
            Some("tool_use") => calls.push(Call { id: b["id"].as_str().unwrap_or("").into(), name: b["name"].as_str().unwrap_or("").into(), args: b["input"].clone(), raw: None }),
            _ => {}
        }
    }
    Ok(Reply { text, calls })
}

async fn gemini(cfg: &Cfg, system: &str, turns: &[Turn], tools: &[Value]) -> Result<Reply, String> {
    let keep = img_idx(turns);
    let mut contents: Vec<Value> = vec![];
    let mut pending: Vec<Value> = vec![];
    for (i, t) in turns.iter().enumerate() {
        match t {
            Turn::Tool { name, text, .. } => { pending.push(json!({"functionResponse": {"name": name, "response": {"result": text}}})); continue; }
            Turn::UserImage { text, b64, mime } => {
                let parts = if Some(i) == keep { vec![json!({"inline_data": {"mime_type": mime, "data": b64}}), json!({"text": text})] }
                            else { vec![json!({"text": format!("{text}\n[старый скриншот опущен]")})] };
                if pending.is_empty() { contents.push(json!({"role": "user", "parts": parts})); }
                else { pending.extend(parts); contents.push(json!({"role": "user", "parts": std::mem::take(&mut pending)})); }
                continue;
            }
            _ => {}
        }
        if !pending.is_empty() { contents.push(json!({"role": "user", "parts": std::mem::take(&mut pending)})); }
        match t {
            Turn::User(x) => contents.push(json!({"role": "user", "parts": [{"text": x}]})),
            Turn::Assistant { text, calls } => {
                let mut p: Vec<Value> = vec![];
                if !text.trim().is_empty() { p.push(json!({"text": text})); }
                for c in calls { p.push(c.raw.clone().unwrap_or_else(|| json!({"functionCall": {"name": c.name, "args": c.args}}))); }
                if p.is_empty() { p.push(json!({"text": " "})); }
                contents.push(json!({"role": "model", "parts": p}));
            }
            _ => {}
        }
    }
    if !pending.is_empty() { contents.push(json!({"role": "user", "parts": pending})); }
    let mut body = json!({"contents": contents, "systemInstruction": {"parts": [{"text": system}]}});
    if !tools.is_empty() {
        let decls: Vec<Value> = tools.iter().map(|t| {
            let mut d = json!({"name": t["name"], "description": t["description"]});
            if t["parameters"]["properties"].as_object().map_or(false, |o| !o.is_empty()) { d["parameters"] = t["parameters"].clone(); }
            d
        }).collect();
        body["tools"] = json!([{"functionDeclarations": decls}]);
    }
    let r = post(&format!("https://generativelanguage.googleapis.com/v1beta/models/{}:generateContent", cfg.model),
        &[("x-goog-api-key", cfg.key.clone())], body).await?;
    let parts = match r["candidates"][0]["content"]["parts"].as_array() {
        Some(p) => p.clone(),
        None => return Ok(Reply { text: format!("(пустой ответ: {})", r.to_string().chars().take(300).collect::<String>()), calls: vec![] }),
    };
    let (mut text, mut calls) = (String::new(), vec![]);
    for p in parts {
        if p["thought"].as_bool().unwrap_or(false) { continue; }
        if let Some(t) = p["text"].as_str() { text.push_str(t); }
        if let Some(fc) = p.get("functionCall") {
            calls.push(Call { id: uid(), name: fc["name"].as_str().unwrap_or("").into(),
                args: if fc["args"].is_object() { fc["args"].clone() } else { json!({}) }, raw: Some(p.clone()) });
        }
    }
    Ok(Reply { text, calls })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn base_urls() {
        let t = |i: &str, p: &str| normalize_base(i, p).unwrap();
        assert_eq!(t("https://api.polza.ai/api/v1", "polza"), "https://api.polza.ai/api/v1");
        assert_eq!(t("  [https://api.polza.ai/api/v1](https://api.polza.ai/api/v1)  ", "polza"), "https://api.polza.ai/api/v1");
        assert_eq!(t("api.polza.ai/api/v1/", "polza"), "https://api.polza.ai/api/v1");
        assert_eq!(t("https:///api.polza.ai//api//v1//", "polza"), "https://api.polza.ai/api/v1");
        assert_eq!(t("https://api.openai.com/v1/v1", "openai"), "https://api.openai.com/v1");
        assert_eq!(t("https://api.openai.com", "openai"), "https://api.openai.com/v1");
        assert_eq!(t("https://api.openai.com/v1/chat/completions", "openai"), "https://api.openai.com/v1");
        assert_eq!(t("https:/api.openai.com/v1", "openai"), "https://api.openai.com/v1");
        assert_eq!(t("127.0.0.1:11434/v1", "local"), "http://127.0.0.1:11434/v1");
        assert_eq!(t("HTTPS://Example.com/V1/", "x"), "https://Example.com/V1");
        assert!(normalize_base("   ", "x").is_err());
        assert!(normalize_base("ftp://x.y", "x").is_err());
    }
    #[test]
    fn keys_and_prepare() {
        assert_eq!(clean_key("  Bearer sk-abc123 \n").unwrap(), "sk-abc123");
        assert_eq!(clean_key("\"sk-abc\"").unwrap(), "sk-abc");
        assert!(clean_key("sk abc").is_err());
        assert!(clean_key("ключ").is_err());
        assert!(clean_key("ключключ").is_err());
        assert!(normalize_base("https://хост.рф/вер1/v1", "x").is_ok());
        let mut c = Cfg { provider: "polza".into(), key: " k1 ".into(), model: "".into(), base: "".into(), sanitize: true };
        assert!(prepare(&c).err().unwrap().contains("модел"));
        c.model = " m ".into();
        let p = prepare(&c).unwrap();
        assert_eq!((p.key.as_str(), p.model.as_str(), p.base.as_str()), ("k1", "m", "https://api.polza.ai/api/v1"));
        c.key = "".into();
        assert!(prepare(&c).err().unwrap().contains("ключ"));
    }
}
