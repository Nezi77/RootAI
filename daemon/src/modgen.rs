//! Генерация Magisk-модулей через ИИ: один запрос -> JSON модуля + автоматические предупреждения.
use crate::{llm, util::valid_name};
use serde_json::{json, Value};

const RISKY: &[(&str, &str)] = &[
    ("rm -rf /", "удаление системных каталогов (rm -rf /…)"), ("rm -rf $", "рекурсивное удаление по переменной"),
    ("dd if=", "команда dd"), ("dd of=", "запись через dd"), ("mkfs", "форматирование разделов"), ("/dev/block", "прямой доступ к блочным устройствам"),
    ("curl ", "загрузка из сети (curl)"), ("wget ", "загрузка из сети (wget)"), ("| sh", "выполнение скачанного кода"), ("| bash", "выполнение скачанного кода"),
    ("setenforce 0", "отключение SELinux"), ("chmod -r 777", "рекурсивный chmod 777"), ("iptables", "правила сетевого экрана"),
    ("reboot", "перезагрузка устройства"), ("su -c", "вложенный su"), ("nc ", "netcat (сеть)"),
];

pub async fn generate(cfg: &llm::Cfg, request: &str, previous: Option<&str>, info: &str) -> Result<Value, String> {
    let sys = format!(
"Ты генератор Magisk-модулей для Android. Верни ТОЛЬКО один JSON-объект, без markdown и пояснений вне JSON:\n\
{{\"id\":\"латиница_цифры_._-\",\"name\":\"Название\",\"description\":\"Что делает\",\"notes\":\"Коротко: как работает, что проверить, как откатить\",\
\"files\":[{{\"path\":\"service.sh\",\"content\":\"...\"}}]}}\n\
ПРАВИЛА:\n- Пути файлов относительные к корню модуля (service.sh, post-fs-data.sh, system.prop, sepolicy.rule, system/...). module.prop НЕ включай — его создаст приложение.\n\
- Скрипты начинай с #!/system/bin/sh, пиши комментарии по-русски, делай проверки существования путей и пиши в лог /data/local/tmp/<id>.log.\n\
- Предпочитай systemless-изменения (system.prop, overlay в system/). Для sysctl/свойств — в service.sh после загрузки (sleep/ожидание sys.boot_completed).\n\
- ЗАПРЕЩЕНО: удалять системные каталоги, форматировать/писать в блочные устройства, скачивать из сети, отправлять данные, отключать SELinux, ставить пароли/бэкдоры.\n\
- Если запрос невозможен или опасен — верни модуль, который ничего не меняет, а в notes объясни почему.\n\n\
УСТРОЙСТВО:\n{info}");
    let user = match previous {
        Some(p) if !p.trim().is_empty() => format!("ТЕКУЩАЯ ВЕРСИЯ МОДУЛЯ (JSON):\n{p}\n\nИЗМЕНИ ПО ЗАПРОСУ (верни полный JSON новой версии):\n{request}"),
        _ => request.to_string(),
    };
    let reply = llm::chat(cfg, &sys, &[llm::Turn::User(user)], &[]).await?;
    let t = &reply.text;
    let (a, b) = (t.find('{'), t.rfind('}'));
    let (a, b) = match (a, b) { (Some(a), Some(b)) if b > a => (a, b), _ => return Err(format!("Модель вернула не JSON: {}", t.chars().take(300).collect::<String>())) };
    let v: Value = serde_json::from_str(&t[a..=b]).map_err(|e| format!("Не удалось разобрать JSON модуля ({e}). Начало ответа: {}", t.chars().take(200).collect::<String>()))?;
    let id = v["id"].as_str().unwrap_or("").to_string();
    if !valid_name(&id) || id.len() < 2 { return Err("Модель вернула недопустимый id модуля".into()); }
    let files = v["files"].as_array().ok_or("в ответе нет списка files")?;
    if files.is_empty() || files.len() > 20 { return Err("некорректное число файлов (1–20)".into()); }
    let (mut out, mut warns, mut total) = (vec![], vec![], 0usize);
    for f in files {
        let (p, c) = (f["path"].as_str().unwrap_or("").trim_start_matches('/').to_string(), f["content"].as_str().unwrap_or("").to_string());
        if p.is_empty() || p.contains("..") || p == "module.prop" { warns.push(format!("файл «{p}» пропущен (недопустимый путь)")); continue; }
        total += c.len();
        let low = c.to_lowercase();
        for (pat, why) in RISKY { if low.contains(pat) { warns.push(format!("{p}: {why}")); } }
        out.push(json!({"path": p, "content": c}));
    }
    if out.is_empty() || total > 200_000 { return Err("файлы модуля пусты или слишком большие".into()); }
    warns.sort(); warns.dedup();
    Ok(json!({"id": id, "name": v["name"].as_str().unwrap_or(&id), "description": v["description"].as_str().unwrap_or(""),
        "notes": v["notes"].as_str().unwrap_or(""), "files": out, "warnings": warns}))
}
