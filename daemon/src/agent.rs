//! Цикл агента: LLM -> tool calls -> (подтверждение для записи) -> результат -> LLM.
use crate::{llm::*, rpc::Conn, screen, tools, util};
use base64::{engine::general_purpose::STANDARD as B64, Engine};
use serde_json::json;
use std::sync::atomic::Ordering::SeqCst;
use std::sync::Arc;
use tokio::sync::oneshot;

pub async fn device_info() -> String {
    let props = util::run("getprop", &[], 10).await.1;
    let p = |k: &str| -> String {
        let pre = format!("[{k}]: [");
        props.lines().find_map(|l| l.strip_prefix(pre.as_str()).map(|x| x.trim_end_matches(']').to_string())).unwrap_or_default()
    };
    let magisk = util::run("magisk", &["-v"], 5).await.1;
    let mods = std::fs::read_dir(tools::moddir()).map(|r| r.flatten().map(|e| e.file_name().to_string_lossy().into_owned()).collect::<Vec<_>>().join(" ")).unwrap_or_default();
    format!(
        "Производитель/модель: {} {} ({})\nAndroid: {}, SDK {}, патч {}\nСборка: {}\nЯдро: {}\nSELinux enforce: {}\nVerified boot: {}, слот: {}\nMagisk: {}\nМодули: {}",
        p("ro.product.manufacturer"), p("ro.product.model"), p("ro.product.device"), p("ro.build.version.release"), p("ro.build.version.sdk"),
        p("ro.build.version.security_patch"), p("ro.build.fingerprint"), util::rd("/proc/version").unwrap_or_default().chars().take(120).collect::<String>(),
        util::rd("/sys/fs/selinux/enforce").unwrap_or("?".into()), p("ro.boot.verifiedbootstate"), p("ro.boot.slot_suffix"), magisk.trim(), mods)
}

pub async fn build_prompt() -> String {
    let info = device_info().await;
    format!("Ты — ИИ-агент, встроенный в root-приложение RootAI. Ты работаешь ВНУТРИ телефона пользователя через инструменты (function calling).\n\n\
УСТРОЙСТВО:\n{}\n\n\
ПРАВИЛА:\n\
1. Сам выбирай инструмент. Не гадай: сначала факты (sys_snapshot, logcat, dumpsys, read_file /proc и /sys, getprop).\n\
2. Чтение выполняется автоматически. Любое изменение (write_file, sysctl_set, setprop, kill_process, pm, module_*, run_shell) приложение блокирует до явного подтверждения пользователя в карточке. Перед изменением оно само делает бэкап для отката.\n\
3. Предпочитай минимальные и обратимые изменения. Для системных разделов лучше Magisk-модуль (create_module).\n\
4. Опасное не запрещено: один раз чётко предупреди о риске и дай решать пользователю.\n\
5. ПОСЛЕ КАЖДОГО действия (успех, ошибка или отказ) дай короткое человеческое объяснение: что сделано, зачем, результат, как откатить. Если действие не выполнено — объясни почему и что делать дальше.\n\
6. Не выдумывай результаты. Не опрашивай систему по кругу: бери минимум данных.\n\
7. [скрыто] в выводе — замаскированные приватные данные.\n\
7а. ЭКРАН: screen_look (скриншот, ты увидишь его на следующем сообщении), ui_dump (текст и координаты элементов), ui_input (tap/swipe/text/back/home/key). Действуй пошагово: посмотри → одно действие → проверь результат. Координаты бери из ui_dump или по скриншоту.\n\
8. Отвечай на языке пользователя, простыми словами.", info)
}

pub async fn run(c: Arc<Conn>, text: String, with_screen: bool) {
    if c.running.swap(true, SeqCst) { c.event(json!({"t": "error", "text": "Агент уже работает"})); return; }
    c.cancel.store(false, SeqCst);
    if let Err(e) = inner(&c, text, with_screen).await { c.event(json!({"t": "error", "text": e})); }
    c.event(json!({"t": "done"}));
    c.running.store(false, SeqCst);
}

async fn inner(c: &Arc<Conn>, text: String, with_screen: bool) -> Result<(), String> {
    let cfg = c.cfg.lock().unwrap().clone();
    prepare(&cfg)?; // понятная ошибка настроек до любых действий
    if with_screen {
        c.stage("Делаю снимок экрана…");
        match screen::capture().await {
            Ok(img) => {
                let b64 = B64.encode(&img.bytes);
                c.event(json!({"t": "screenshot", "b64": b64, "w": img.w, "h": img.h}));
                c.turns.lock().unwrap().push(Turn::UserImage { text, b64, mime: img.mime.into() });
            }
            Err(e) => {
                let dump = screen::ui_dump().await.unwrap_or_default();
                c.event(json!({"t": "text", "text": format!("Снимок экрана недоступен ({e}). Использую текстовое описание интерфейса.")}));
                c.turns.lock().unwrap().push(Turn::User(format!("{text}\n\n[Скриншот недоступен]\n[Элементы экрана]\n{dump}")));
            }
        }
    } else {
        c.turns.lock().unwrap().push(Turn::User(text));
    }
    c.stage("Готовлю контекст…");
    let cached = c.prompt.lock().unwrap().clone();
    let system = match cached { Some(s) => s, None => { let s = build_prompt().await; *c.prompt.lock().unwrap() = Some(s.clone()); s } };
    let defs = tools::defs();
    for _ in 0..15 {
        if c.cancel.load(SeqCst) { return Ok(()); }
        c.stage("Думаю…");
        let turns = c.turns.lock().unwrap().clone();
        let reply = match chat(&cfg, &system, &turns, &defs).await {
            Ok(r) => r,
            Err(e) if has_image(&turns) => {
                // Модель, возможно, не поддерживает изображения: повторяем с текстовым деревом интерфейса.
                c.event(json!({"t": "text", "text": format!("Модель не приняла изображение ({}). Повторяю с текстовым описанием экрана.", e.lines().next().unwrap_or(""))}));
                let dump = screen::ui_dump().await.unwrap_or_default();
                for t in c.turns.lock().unwrap().iter_mut() {
                    let new = if let Turn::UserImage { text, .. } = &*t { Some(Turn::User(format!("{text}\n[Элементы экрана]\n{dump}"))) } else { None };
                    if let Some(n) = new { *t = n; }
                }
                let turns = c.turns.lock().unwrap().clone();
                chat(&cfg, &system, &turns, &defs).await?
            }
            Err(e) => return Err(e),
        };
        c.turns.lock().unwrap().push(Turn::Assistant { text: reply.text.clone(), calls: reply.calls.clone() });
        if !reply.text.trim().is_empty() { c.event(json!({"t": "text", "text": reply.text})); }
        if reply.calls.is_empty() { return Ok(()); }
        let mut shot: Option<screen::Img> = None;
        for call in reply.calls {
            let risk = tools::classify(&call.name, &call.args);
            let summary = tools::summary(&call.name, &call.args);
            let rk = risk.unwrap_or("low");
            let ev = |status: &str, out: &str| json!({"t": "tool", "id": call.id, "name": call.name, "summary": summary, "risk": rk, "status": status, "output": out});
            let mut result: String;
            let mut allowed = true;
            if risk.is_some() {
                c.event(ev("pending", ""));
                let (tx, rx) = oneshot::channel();
                c.pending.lock().unwrap().insert(call.id.clone(), tx);
                c.event(json!({"t": "confirm", "id": call.id, "name": call.name, "summary": summary, "risk": rk}));
                allowed = rx.await.unwrap_or(false);
            }
            if !allowed {
                c.event(ev("denied", ""));
                result = "Пользователь отказался. Ничего не изменено. Объясни, что ты хотел сделать и зачем, и предложи альтернативу.".into();
            } else {
                c.stage(&format!("Выполняю: {}", call.name));
                c.event(ev("running", ""));
                let res = if call.name == "screen_look" {
                    match screen::capture().await {
                        Ok(img) => {
                            c.event(json!({"t": "screenshot", "b64": B64.encode(&img.bytes), "w": img.w, "h": img.h}));
                            shot = Some(img);
                            Ok("Скриншот сделан, изображение в следующем сообщении.".to_string())
                        }
                        Err(e) => Err(e),
                    }
                } else { tools::exec(&call.name, &call.args).await };
                match res {
                    Ok(o) => { c.event(ev("done", &util::trunc(o.clone(), 3000))); result = o; }
                    Err(e) => { c.event(ev("error", &e)); result = format!("Ошибка: {e}"); }
                }
            }
            if cfg.sanitize { result = util::sanitize(&result); }
            c.turns.lock().unwrap().push(Turn::Tool { id: call.id.clone(), name: call.name.clone(), text: util::trunc(result, 12000) });
        }
        if let Some(img) = shot {
            c.turns.lock().unwrap().push(Turn::UserImage { text: "Скриншот экрана, который ты запросил.".into(), b64: B64.encode(&img.bytes), mime: img.mime.into() });
        }
    }
    Err("Достигнут лимит шагов (15). Напишите «продолжай».".into())
}
