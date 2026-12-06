//! Системные инструменты. Чтение — автоматически; запись — только после подтверждения (classify != None).
use crate::{backup, util::*};
use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::fs;

pub fn moddir() -> String {
    std::env::var("ROOTAI_MODDIR").unwrap_or_else(|_| "/data/adb/modules".into())
}

fn s<'a>(a: &'a Value, k: &str) -> &'a str { a.get(k).and_then(|v| v.as_str()).unwrap_or("") }
fn n(a: &Value, k: &str, d: u64) -> u64 { a.get(k).and_then(|v| v.as_u64().or_else(|| v.as_str().and_then(|x| x.parse().ok()))).unwrap_or(d) }

fn def(name: &str, desc: &str, props: &[(&str, &str)], req: &[&str]) -> Value {
    let mut p = Map::new();
    for (k, d) in props { p.insert(k.to_string(), json!({"type": "string", "description": d})); }
    let mut params = json!({"type": "object", "properties": p});
    if !req.is_empty() { params["required"] = json!(req); }
    json!({"name": name, "description": desc, "parameters": params})
}

pub fn defs() -> Vec<Value> {
    let mut v = vec![
        def("sys_snapshot", "Снимок системы: CPU (нагрузка, частоты), RAM, zRAM, температуры, батарея, топ wakelock'ов.", &[], &[]),
        def("read_file", "Прочитать текстовый файл (в т.ч. /proc, /sys), до 200 КБ.", &[("path", "Абсолютный путь")], &["path"]),
        def("list_dir", "Содержимое каталога (d/f, имя, размер).", &[("path", "Абсолютный путь")], &["path"]),
        def("getprop", "Системные свойства. Без name — список (можно filter).", &[("name", "Имя свойства"), ("filter", "Подстрока для фильтра")], &[]),
        def("selinux", "Режим SELinux; с path — ещё и контекст файла.", &[("path", "Необязательно")], &[]),
        def("processes", "Топ процессов по RSS.", &[("limit", "Сколько показать (по умолчанию 20)")], &[]),
        def("services", "Системные сервисы (service list), с фильтром.", &[("filter", "Подстрока")], &[]),
        def("logcat", "Разбор logcat. mode=summary (ошибки по тегам, по умолчанию) или grep (строки с filter).",
            &[("mode", "summary | grep"), ("lines", "Сколько последних строк буфера читать"), ("buffer", "main|system|crash|radio|events|all"), ("filter", "Подстрока для grep")], &[]),
        def("dumpsys", "dumpsys <service> [arg] с необязательным grep по строкам.", &[("service", "Имя сервиса"), ("arg", "Аргумент"), ("grep", "Подстрока")], &["service"]),
        def("perms", "Права, владелец и SELinux-контекст пути (ls -ldZ).", &[("path", "Путь")], &["path"]),
        def("modules_list", "Список Magisk-модулей (JSON).", &[], &[]),
        def("backups_list", "Список бэкапов для отката (JSON).", &[], &[]),
        def("screen_look", "Сделать скриншот экрана телефона: изображение придёт тебе следующим сообщением.", &[], &[]),
        def("ui_dump", "Текстовое дерево элементов экрана: подписи, кликабельность и координаты центра (x,y) для тапа.", &[], &[]),
        def("ui_input", "Управление экраном: action = tap(x,y) | swipe(x,y,x2,y2,duration) | text(text) | back | home | key(key=KEYCODE_...).",
            &[("action", "tap|swipe|text|back|home|key"), ("x", "X"), ("y", "Y"), ("x2", "X конца"), ("y2", "Y конца"), ("duration", "мс"), ("text", "Текст (латиница)"), ("key", "KEYCODE_*"), ("reason", "Зачем")], &["action", "reason"]),
        // ---- требуют подтверждения ----
        def("write_file", "Записать файл целиком. Исходник автоматически сохраняется в бэкап.", &[("path", "Абсолютный путь"), ("content", "Содержимое"), ("reason", "Зачем")], &["path", "content", "reason"]),
        def("sysctl_set", "Изменить параметр ядра (/proc/sys), со старым значением в бэкап.", &[("key", "например vm.swappiness"), ("value", "Значение"), ("reason", "Зачем")], &["key", "value", "reason"]),
        def("setprop", "setprop с бэкапом старого значения.", &[("name", "Имя"), ("value", "Значение"), ("reason", "Зачем")], &["name", "value", "reason"]),
        def("kill_process", "Завершить процесс: pid (kill -9) или package (am force-stop).", &[("pid", "PID"), ("package", "Пакет"), ("reason", "Зачем")], &["reason"]),
        def("pm", "Управление пакетом: action = disable | enable | uninstall | clear.", &[("action", "disable|enable|uninstall|clear"), ("package", "Имя пакета"), ("reason", "Зачем")], &["action", "package", "reason"]),
        def("module_set", "Magisk-модуль: action = enable | disable | remove | undo_remove (после перезагрузки).", &[("id", "id модуля"), ("action", "действие")], &["id", "action"]),
        def("module_install", "Установить Magisk-модуль из zip (magisk --install-module).", &[("path", "Путь к zip")], &["path"]),
        def("run_shell", "Произвольная shell-команда от root. Всегда с подтверждением, без автобэкапа. Команда обязана завершаться.", &[("command", "Команда"), ("reason", "Зачем")], &["command", "reason"]),
    ];
    let mut cm = def("create_module", "Создать Magisk-модуль (module.prop + файлы). Скрипты .sh получают 755.",
        &[("id", "Латиница/цифры/._-"), ("name", "Название"), ("description", "Описание")], &["id", "name", "description", "files"]);
    cm["parameters"]["properties"]["files"] = json!({"type": "array", "description": "Файлы модуля",
        "items": {"type": "object", "properties": {"path": {"type": "string", "description": "Путь внутри модуля"}, "content": {"type": "string", "description": "Содержимое"}}, "required": ["path", "content"]}});
    v.push(cm);
    v
}

fn sys_path(p: &str) -> bool {
    ["/system", "/vendor", "/product", "/odm", "/dev", "/boot", "/proc", "/sys", "/data/adb"].iter().any(|x| p == *x || p.starts_with(&format!("{x}/")))
}

/// None — только чтение (автовыполнение). Some(риск) — нужна карточка подтверждения.
pub fn classify(name: &str, a: &Value) -> Option<&'static str> {
    match name {
        "write_file" => Some(if sys_path(s(a, "path")) { "high" } else { "medium" }),
        "run_shell" => Some("high"),
        "pm" => Some(if matches!(s(a, "action"), "uninstall" | "clear") { "high" } else { "medium" }),
        "sysctl_set" | "setprop" | "kill_process" | "module_set" | "module_install" | "create_module" => Some("medium"),
        "screen_look" | "ui_dump" | "ui_input" => Some("medium"),
        _ => None,
    }
}

pub fn summary(name: &str, a: &Value) -> String {
    match name {
        "run_shell" => format!("$ {}\n— {}", s(a, "command"), s(a, "reason")),
        "write_file" => format!("Запись {} ({} симв.)\n— {}", s(a, "path"), s(a, "content").chars().count(), s(a, "reason")),
        "sysctl_set" => format!("sysctl {} = {}\n— {}", s(a, "key"), s(a, "value"), s(a, "reason")),
        "setprop" => format!("setprop {} {}\n— {}", s(a, "name"), s(a, "value"), s(a, "reason")),
        "kill_process" => format!("Завершить {}{}\n— {}", s(a, "pid"), s(a, "package"), s(a, "reason")),
        "pm" => format!("pm {} {}\n— {}", s(a, "action"), s(a, "package"), s(a, "reason")),
        "module_set" => format!("Модуль {}: {}", s(a, "id"), s(a, "action")),
        "screen_look" => "Снять скриншот экрана и передать его ИИ".to_string(),
        "ui_dump" => "Прочитать элементы интерфейса на экране".to_string(),
        "ui_input" => format!("Экран: {} {} {}\n— {}", s(a, "action"), s(a, "x"), s(a, "y"), s(a, "reason")),
        "module_install" => format!("Установить модуль из {}", s(a, "path")),
        "create_module" => format!("Создать модуль «{}» ({}), файлов: {}", s(a, "name"), s(a, "id"), a["files"].as_array().map_or(0, |x| x.len())),
        _ => format!("{} {}", name, a),
    }
}

pub async fn exec(name: &str, a: &Value) -> Result<String, String> {
    match name {
        "sys_snapshot" => Ok(sys_snapshot()),
        "read_file" => {
            let p = s(a, "path");
            let b = fs::read(p).map_err(|e| format!("{p}: {e}"))?;
            Ok(trunc(String::from_utf8_lossy(&b).into_owned(), 200_000))
        }
        "list_dir" => list_dir(s(a, "path")),
        "getprop" => {
            if !s(a, "name").is_empty() { return Ok(run("getprop", &[s(a, "name")], 10).await.1); }
            let f = s(a, "filter").to_lowercase();
            let t = run("getprop", &[], 10).await.1;
            Ok(t.lines().filter(|l| f.is_empty() || l.to_lowercase().contains(&f)).take(200).collect::<Vec<_>>().join("\n"))
        }
        "selinux" => {
            let mut o = format!("enforce={}\n", rd("/sys/fs/selinux/enforce").unwrap_or("?".into()));
            o += &run("getenforce", &[], 5).await.1;
            if !s(a, "path").is_empty() { o += &run("ls", &["-ldZ", s(a, "path")], 5).await.1; }
            Ok(o)
        }
        "processes" => Ok(processes(n(a, "limit", 20) as usize)),
        "services" => {
            let f = s(a, "filter").to_lowercase();
            let t = run("service", &["list"], 10).await.1;
            Ok(t.lines().filter(|l| f.is_empty() || l.to_lowercase().contains(&f)).take(150).collect::<Vec<_>>().join("\n"))
        }
        "logcat" => Ok(logcat(a).await),
        "dumpsys" => {
            let svc = s(a, "service");
            if !valid_name(svc) { return Err("плохое имя сервиса".into()); }
            let arg = s(a, "arg");
            if !arg.is_empty() && !valid_name(arg) { return Err("плохой аргумент".into()); }
            let args: Vec<&str> = if arg.is_empty() { vec![svc] } else { vec![svc, arg] };
            let t = run("dumpsys", &args, 25).await.1;
            let g = s(a, "grep").to_lowercase();
            if g.is_empty() { Ok(trunc(t, 10_000)) } else { Ok(t.lines().filter(|l| l.to_lowercase().contains(&g)).take(150).collect::<Vec<_>>().join("\n")) }
        }
        "perms" => Ok(run("ls", &["-ldZ", s(a, "path")], 5).await.1),
        "modules_list" => Ok(modules_list()),
        "backups_list" => Ok(Value::Array(backup::list()).to_string()),
        "write_file" => {
            let path = s(a, "path");
            if !path.starts_with('/') { return Err("нужен абсолютный путь".into()); }
            let id = backup::snapshot_file(path)?;
            if let Some(p) = std::path::Path::new(path).parent() { let _ = fs::create_dir_all(p); }
            fs::write(path, s(a, "content")).map_err(|e| format!("запись: {e}"))?;
            Ok(format!("OK. Бэкап {id}"))
        }
        "sysctl_set" => {
            let key = s(a, "key");
            if key.is_empty() || !key.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-')) { return Err("плохой ключ".into()); }
            let path = format!("/proc/sys/{}", key.replace('.', "/"));
            let old = rd(&path).ok_or("параметр не найден")?;
            let id = backup::record("sysctl", key, json!({"old": old, "path": path}))?;
            fs::write(&path, s(a, "value")).map_err(|e| format!("запись: {e}"))?;
            Ok(format!("OK. Было: {old}. Бэкап {id}"))
        }
        "setprop" => {
            let name = s(a, "name");
            if !valid_name(name) { return Err("плохое имя".into()); }
            let old = run("getprop", &[name], 5).await.1.trim().to_string();
            let id = backup::record("prop", name, json!({"old": old}))?;
            let (c, o) = run("setprop", &[name, s(a, "value")], 10).await;
            if c == 0 { Ok(format!("OK. Было: {old}. Бэкап {id}")) } else { Err(o) }
        }
        "kill_process" => {
            let pid = s(a, "pid");
            let pkg = s(a, "package");
            if !pid.is_empty() && pid.chars().all(|c| c.is_ascii_digit()) {
                let (c, o) = run("kill", &["-9", pid], 10).await;
                if c == 0 { Ok("Процесс завершён (откат невозможен)".into()) } else { Err(o) }
            } else if valid_name(pkg) {
                let (c, o) = run("am", &["force-stop", pkg], 10).await;
                if c == 0 { Ok("Приложение остановлено (откат не нужен)".into()) } else { Err(o) }
            } else { Err("нужен pid или package".into()) }
        }
        "pm" => pm(a).await,
        "module_set" => {
            let (id, act) = (s(a, "id"), s(a, "action"));
            if !valid_name(id) { return Err("плохой id".into()); }
            let undo = match act { "enable" => "disable", "disable" => "enable", "remove" => "undo_remove", "undo_remove" => "remove", _ => return Err("действие: enable|disable|remove|undo_remove".into()) };
            let bid = backup::record("module_flag", id, json!({"undo": undo}))?;
            module_flag(id, act)?;
            Ok(format!("OK ({act}), вступит в силу после перезагрузки. Бэкап {bid}"))
        }
        "module_install" => {
            let (c, o) = run("magisk", &["--install-module", s(a, "path")], 120).await;
            if c == 0 { Ok(o) } else { Err(o) }
        }
        "create_module" => create_module(a),
        "ui_dump" => crate::screen::ui_dump().await,
        "ui_input" => crate::screen::ui_input(a).await,
        "screen_look" => Err("screen_look выполняется только внутри агента".into()),
        "run_shell" => {
            let (c, o) = run("sh", &["-c", s(a, "command")], 60).await;
            Ok(format!("exit={c}\n{o}"))
        }
        _ => Err(format!("неизвестный инструмент {name}")),
    }
}

async fn pm(a: &Value) -> Result<String, String> {
    let (act, pkg) = (s(a, "action"), s(a, "package"));
    if !valid_name(pkg) { return Err("плохой пакет".into()); }
    match act {
        "disable" | "enable" => {
            let cur = run("pm", &["list", "packages", "-d"], 20).await.1;
            let was_disabled = cur.lines().any(|l| l.trim() == format!("package:{pkg}"));
            let id = backup::record("pm_state", pkg, json!({"prev": if was_disabled { "disabled" } else { "enabled" }}))?;
            let (c, o) = if act == "disable" { run("pm", &["disable-user", "--user", "0", pkg], 20).await } else { run("pm", &["enable", pkg], 20).await };
            if c == 0 { Ok(format!("{o}\nБэкап {id}")) } else { Err(o) }
        }
        "uninstall" => {
            let id = backup::record("pm_uninstall", pkg, json!({}))?;
            let (c, o) = run("pm", &["uninstall", "--user", "0", pkg], 60).await;
            if c == 0 { Ok(format!("{o}\nБэкап {id} (откат: install-existing, работает для системных приложений)")) } else { Err(o) }
        }
        "clear" => {
            let (c, o) = run("pm", &["clear", pkg], 30).await;
            if c == 0 { Ok(format!("{o}\nДанные удалены, откат невозможен")) } else { Err(o) }
        }
        _ => Err("action: disable|enable|uninstall|clear".into()),
    }
}

pub fn module_flag(id: &str, action: &str) -> Result<(), String> {
    if !valid_name(id) { return Err("плохой id".into()); }
    let d = format!("{}/{id}", moddir());
    let rm = |f: &str| match fs::remove_file(format!("{d}/{f}")) { Ok(_) => Ok(()), Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()), Err(e) => Err(e.to_string()) };
    match action {
        "disable" => fs::write(format!("{d}/disable"), "").map_err(|e| e.to_string()),
        "remove" => fs::write(format!("{d}/remove"), "").map_err(|e| e.to_string()),
        "enable" => rm("disable"),
        "undo_remove" => rm("remove"),
        _ => Err("неизвестное действие".into()),
    }
}

fn create_module(a: &Value) -> Result<String, String> {
    use std::os::unix::fs::PermissionsExt;
    let id = s(a, "id");
    if !valid_name(id) || id.len() < 2 { return Err("плохой id".into()); }
    let dir = format!("{}/{id}", moddir());
    if std::path::Path::new(&dir).exists() { return Err("модуль уже существует; правьте файлы через write_file (с бэкапом)".into()); }
    let bid = backup::record("module_created", id, json!({"dir": dir}))?;
    fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let prop = format!("id={id}\nname={}\nversion=1.0\nversionCode=1\nauthor=RootAI\ndescription={}\n",
        s(a, "name").replace('\n', " "), s(a, "description").replace('\n', " "));
    fs::write(format!("{dir}/module.prop"), prop).map_err(|e| e.to_string())?;
    let mut log = String::new();
    for f in a["files"].as_array().into_iter().flatten() {
        let rel = s(f, "path").trim_start_matches('/');
        if rel.is_empty() || rel.contains("..") { log += &format!("пропущен {rel}\n"); continue; }
        let full = format!("{dir}/{rel}");
        if let Some(p) = std::path::Path::new(&full).parent() { let _ = fs::create_dir_all(p); }
        match fs::write(&full, s(f, "content")) {
            Ok(_) => {
                if rel.ends_with(".sh") { let _ = fs::set_permissions(&full, fs::Permissions::from_mode(0o755)); }
                log += &format!("ok {rel}\n");
            }
            Err(e) => log += &format!("ошибка {rel}: {e}\n"),
        }
    }
    Ok(format!("Модуль создан в {dir}, заработает после перезагрузки. Бэкап {bid}\n{log}"))
}

fn modules_list() -> String {
    let mut v = vec![];
    if let Ok(rdir) = fs::read_dir(moddir()) {
        for e in rdir.flatten() {
            let p = e.path();
            if !p.is_dir() { continue; }
            let id = e.file_name().to_string_lossy().to_string();
            let prop = fs::read_to_string(p.join("module.prop")).unwrap_or_default();
            let get = |k: &str| -> String {
                let pre = format!("{k}=");
                prop.lines().find_map(|l| l.strip_prefix(pre.as_str()).map(|x| x.trim().to_string())).unwrap_or_default()
            };
            v.push(json!({"id": id, "name": get("name"), "version": get("version"), "author": get("author"),
                "desc": get("description"), "enabled": !p.join("disable").exists(), "removing": p.join("remove").exists()}));
        }
    }
    Value::Array(v).to_string()
}

fn list_dir(path: &str) -> Result<String, String> {
    let mut items: Vec<(bool, String, u64)> = vec![];
    for e in fs::read_dir(path).map_err(|e| format!("{path}: {e}"))?.flatten() {
        let md = e.metadata().ok();
        items.push((md.as_ref().map_or(false, |m| m.is_dir()), e.file_name().to_string_lossy().into_owned(), md.map_or(0, |m| m.len())));
    }
    items.sort_by(|a, b| b.0.cmp(&a.0).then(a.1.cmp(&b.1)));
    Ok(items.iter().take(2000).map(|(d, n, sz)| format!("{}\t{}\t{}", if *d { "d" } else { "f" }, n, sz)).collect::<Vec<_>>().join("\n"))
}

fn processes(limit: usize) -> String {
    let mut v: Vec<(u64, String, String, String)> = vec![];
    for e in fs::read_dir("/proc").into_iter().flatten().flatten() {
        let pid = e.file_name().to_string_lossy().to_string();
        if !pid.bytes().all(|b| b.is_ascii_digit()) { continue; }
        let st = match fs::read_to_string(format!("/proc/{pid}/status")) { Ok(s) => s, Err(_) => continue };
        let (mut name, mut rss, mut uid) = (String::new(), 0u64, String::new());
        for l in st.lines() {
            if let Some(x) = l.strip_prefix("Name:") { name = x.trim().into(); }
            else if let Some(x) = l.strip_prefix("VmRSS:") { rss = x.split_whitespace().next().and_then(|y| y.parse().ok()).unwrap_or(0); }
            else if let Some(x) = l.strip_prefix("Uid:") { uid = x.split_whitespace().next().unwrap_or("").into(); }
        }
        if rss > 0 { v.push((rss, pid, name, uid)); }
    }
    v.sort_by(|a, b| b.0.cmp(&a.0));
    v.iter().take(limit.clamp(1, 100)).map(|(r, p, n, u)| format!("{p}\t{n}\t{} МБ\tuid {u}", r / 1024)).collect::<Vec<_>>().join("\n")
}

async fn logcat(a: &Value) -> String {
    let lines = n(a, "lines", 2000).clamp(100, 10000).to_string();
    let mut args = vec!["-d", "-v", "threadtime", "-t", lines.as_str()];
    let buf = s(a, "buffer");
    if matches!(buf, "main" | "system" | "crash" | "radio" | "events" | "all") { args.push("-b"); args.push(buf); }
    let text = run("logcat", &args, 25).await.1;
    if s(a, "mode") == "grep" {
        let f = s(a, "filter").to_lowercase();
        let all: Vec<&str> = text.lines().filter(|l| f.is_empty() || l.to_lowercase().contains(&f)).collect();
        let from = all.len().saturating_sub(150);
        return all[from..].join("\n");
    }
    let (mut total, mut errs) = (0usize, 0usize);
    let mut by_tag: HashMap<String, usize> = HashMap::new();
    let mut recent: Vec<String> = vec![];
    for l in text.lines() {
        let t: Vec<&str> = l.split_whitespace().collect();
        if t.len() < 6 || t[4].len() != 1 { continue; }
        total += 1;
        if matches!(t[4], "E" | "F") {
            errs += 1;
            *by_tag.entry(t[5].trim_end_matches(':').to_string()).or_insert(0) += 1;
            recent.push(l.chars().take(220).collect());
        }
    }
    let mut tags: Vec<_> = by_tag.into_iter().collect();
    tags.sort_by(|a, b| b.1.cmp(&a.1));
    let from = recent.len().saturating_sub(25);
    format!("Разобрано строк: {total}, ошибок (E/F): {errs}\nТоп тегов:\n{}\nПоследние ошибки:\n{}",
        tags.iter().take(12).map(|(t, c)| format!("  {t}: {c}")).collect::<Vec<_>>().join("\n"), recent[from..].join("\n"))
}

fn sys_snapshot() -> String {
    let load = rd("/proc/loadavg").unwrap_or_default();
    let mut mem = Map::new();
    for l in rd("/proc/meminfo").unwrap_or_default().lines() {
        let mut it = l.split_whitespace();
        if let (Some(k), Some(v)) = (it.next(), it.next()) {
            let k = k.trim_end_matches(':');
            if matches!(k, "MemTotal" | "MemAvailable" | "SwapTotal" | "SwapFree" | "Cached") {
                if let Ok(x) = v.parse::<u64>() { mem.insert(format!("{k}_mb"), json!(x / 1024)); }
            }
        }
    }
    let mut zram = Value::Null;
    if let Some(ds) = rd("/sys/block/zram0/disksize") {
        let f: Vec<u64> = rd("/sys/block/zram0/mm_stat").unwrap_or_default().split_whitespace().filter_map(|x| x.parse().ok()).collect();
        let g = |i: usize| f.get(i).copied().unwrap_or(0) / 1048576;
        zram = json!({"disksize_mb": ds.parse::<u64>().unwrap_or(0) / 1048576, "orig_mb": g(0), "compr_mb": g(1), "used_mb": g(2),
            "algo": rd("/sys/block/zram0/comp_algorithm").unwrap_or_default()});
    }
    let mut temps = vec![];
    for e in fs::read_dir("/sys/class/thermal").into_iter().flatten().flatten() {
        let p = e.path();
        if !p.file_name().and_then(|x| x.to_str()).map_or(false, |x| x.starts_with("thermal_zone")) { continue; }
        let ty = rd(&format!("{}/type", p.display()));
        let t = rd(&format!("{}/temp", p.display())).and_then(|x| x.parse::<f64>().ok());
        if let (Some(ty), Some(t)) = (ty, t) {
            let c = if t.abs() > 1000.0 { t / 1000.0 } else { t };
            temps.push(json!({"zone": ty, "c": (c * 10.0).round() / 10.0}));
        }
    }
    let b = "/sys/class/power_supply/battery";
    let bat = json!({"capacity": rd(&format!("{b}/capacity")), "status": rd(&format!("{b}/status")), "health": rd(&format!("{b}/health")),
        "temp_dc": rd(&format!("{b}/temp")), "voltage_uv": rd(&format!("{b}/voltage_now")), "current_ua": rd(&format!("{b}/current_now"))});
    let mut wl: Vec<(u64, Value)> = vec![];
    for e in fs::read_dir("/sys/class/wakeup").into_iter().flatten().flatten() {
        let p = e.path().display().to_string();
        if let Some(name) = rd(&format!("{p}/name")) {
            let tt = rd(&format!("{p}/total_time_ms")).and_then(|x| x.parse::<u64>().ok()).unwrap_or(0);
            let ac = rd(&format!("{p}/active_count")).and_then(|x| x.parse::<u64>().ok()).unwrap_or(0);
            wl.push((tt, json!({"name": name, "total_ms": tt, "count": ac})));
        }
    }
    wl.sort_by(|a, b| b.0.cmp(&a.0));
    let mut freqs = vec![];
    for i in 0..16 {
        if let Some(f) = rd(&format!("/sys/devices/system/cpu/cpu{i}/cpufreq/scaling_cur_freq")).and_then(|x| x.parse::<u64>().ok()) { freqs.push(f / 1000); }
    }
    json!({"load": load, "mem": mem, "zram": zram, "temps": temps, "battery": bat,
        "wakelocks": wl.into_iter().take(8).map(|x| x.1).collect::<Vec<_>>(), "cpu_mhz": freqs}).to_string()
}
