//! «Глаза ИИ»: скриншот (screencap -> уменьшение -> JPEG), дерево интерфейса (uiautomator) и управление (input).
use crate::util::*;
use regex_lite::Regex;
use serde_json::Value;

pub struct Img { pub bytes: Vec<u8>, pub mime: &'static str, pub w: u32, pub h: u32 }

fn u32le(b: &[u8], o: usize) -> u32 { u32::from_le_bytes([b[o], b[o + 1], b[o + 2], b[o + 3]]) }

/// raw-вывод `screencap`: заголовок (12..64 байта: w, h, format, ...) + пиксели 4 байта/пиксель.
pub fn encode_raw(raw: &[u8]) -> Result<Img, String> {
    if raw.len() < 16 { return Err("пустой вывод screencap".into()); }
    let (w, h, fmt) = (u32le(raw, 0) as usize, u32le(raw, 4) as usize, u32le(raw, 8));
    let px = w.checked_mul(h).and_then(|x| x.checked_mul(4)).ok_or("некорректный размер")?;
    if w == 0 || h == 0 || raw.len() <= px || raw.len() - px > 64 { return Err("неизвестный формат screencap".into()); }
    if !matches!(fmt, 1 | 2 | 5) { return Err(format!("формат пикселей {fmt} не поддержан")); }
    let data = &raw[raw.len() - px..];
    let k = (w.max(h) + 1279) / 1280; // уменьшаем до ~1280 px по длинной стороне
    let (nw, nh) = (w / k, h / k);
    let mut out = vec![0u8; nw * nh * 4];
    let area = (k * k) as u32;
    for y in 0..nh {
        for x in 0..nw {
            let mut s = [0u32; 3];
            for dy in 0..k {
                let row = ((y * k + dy) * w + x * k) * 4;
                for dx in 0..k {
                    let p = row + dx * 4;
                    s[0] += data[p] as u32; s[1] += data[p + 1] as u32; s[2] += data[p + 2] as u32;
                }
            }
            let o = (y * nw + x) * 4;
            out[o] = (s[0] / area) as u8; out[o + 1] = (s[1] / area) as u8; out[o + 2] = (s[2] / area) as u8; out[o + 3] = 255;
        }
    }
    let ct = if fmt == 5 { jpeg_encoder::ColorType::Bgra } else { jpeg_encoder::ColorType::Rgba };
    let mut jpg: Vec<u8> = Vec::new();
    jpeg_encoder::Encoder::new(&mut jpg, 62).encode(&out, nw as u16, nh as u16, ct).map_err(|e| format!("JPEG: {e}"))?;
    Ok(Img { bytes: jpg, mime: "image/jpeg", w: nw as u32, h: nh as u32 })
}

pub async fn capture() -> Result<Img, String> {
    if let Ok(raw) = run_bytes("screencap", &[], 20).await {
        if let Ok(img) = encode_raw(&raw) { return Ok(img); }
    }
    let png = run_bytes("screencap", &["-p"], 20).await?;
    if png.len() < 8 || !png.starts_with(&[0x89, b'P', b'N', b'G']) {
        return Err("screencap не вернул изображение (экран защищён от снимков или нет прав)".into());
    }
    if png.len() > 4_000_000 { return Err("снимок слишком большой".into()); }
    Ok(Img { bytes: png, mime: "image/png", w: 0, h: 0 })
}

fn unxml(s: &str) -> String {
    s.replace("&#10;", " ").replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}

/// Компактный список элементов экрана: текст, класс, центр (x,y) для тапа, признак кликабельности.
pub fn parse_ui(xml: &str) -> String {
    let node = Regex::new(r"<node\s[^>]*>").unwrap();
    let attr = Regex::new(r#"([\w:.-]+)="([^"]*)""#).unwrap();
    let bounds = Regex::new(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]").unwrap();
    let mut lines = vec![];
    for m in node.find_iter(xml) {
        let (mut text, mut desc, mut class, mut rid, mut b, mut click) = (String::new(), String::new(), String::new(), String::new(), String::new(), false);
        for c in attr.captures_iter(m.as_str()) {
            let v = unxml(&c[2]);
            match &c[1] {
                "text" => text = v, "content-desc" => desc = v, "class" => class = v,
                "resource-id" => rid = v, "bounds" => b = v, "clickable" => click = v == "true", _ => {}
            }
        }
        if text.is_empty() && desc.is_empty() && !click { continue; }
        let centre = bounds.captures(&b).map(|c| {
            let n = |i: usize| c[i].parse::<i64>().unwrap_or(0);
            format!("{},{}", (n(1) + n(3)) / 2, (n(2) + n(4)) / 2)
        }).unwrap_or_default();
        let label = if !text.is_empty() { text } else if !desc.is_empty() { desc } else { rid.rsplit('/').next().unwrap_or("").to_string() };
        lines.push(format!("\"{}\" [{}]{} центр={}", label.chars().take(80).collect::<String>(),
            class.rsplit('.').next().unwrap_or(""), if click { " кликабельно" } else { "" }, centre));
        if lines.len() >= 120 { break; }
    }
    if lines.is_empty() { "(элементы интерфейса не найдены; возможно, экран защищён)".into() } else { lines.join("\n") }
}

pub async fn ui_dump() -> Result<String, String> {
    let path = "/data/local/tmp/rootai_ui.xml";
    let (c, o) = run("uiautomator", &["dump", "--compressed", path], 25).await;
    if c != 0 { return Err(format!("uiautomator: {}", o.trim())); }
    let xml = std::fs::read_to_string(path).map_err(|e| format!("чтение дампа: {e}"))?;
    let _ = std::fs::remove_file(path);
    Ok(parse_ui(&xml))
}

fn num(a: &Value, k: &str) -> Result<String, String> {
    let v = a.get(k).and_then(|v| v.as_i64().or_else(|| v.as_str().and_then(|s| s.trim().parse().ok())))
        .ok_or_else(|| format!("нужно число: {k}"))?;
    if !(0..=20000).contains(&v) { return Err(format!("{k} вне диапазона")); }
    Ok(v.to_string())
}

pub async fn ui_input(a: &Value) -> Result<String, String> {
    let s = |k: &str| a.get(k).and_then(|v| v.as_str()).unwrap_or("");
    let act = s("action");
    let (code, out) = match act {
        "tap" => run("input", &["tap", &num(a, "x")?, &num(a, "y")?], 10).await,
        "swipe" => {
            let d = num(a, "duration").unwrap_or_else(|_| "300".into());
            run("input", &["swipe", &num(a, "x")?, &num(a, "y")?, &num(a, "x2")?, &num(a, "y2")?, &d], 10).await
        }
        "text" => {
            if s("text").is_empty() { return Err("нужен text".into()); }
            run("input", &["text", &s("text").replace(' ', "%s")], 10).await
        }
        "back" => run("input", &["keyevent", "KEYCODE_BACK"], 10).await,
        "home" => run("input", &["keyevent", "KEYCODE_HOME"], 10).await,
        "key" => {
            let k = s("key");
            if k.is_empty() || !k.chars().all(|c| c.is_ascii_uppercase() || c.is_ascii_digit() || c == '_') { return Err("key: например KEYCODE_ENTER".into()); }
            run("input", &["keyevent", k], 10).await
        }
        _ => return Err("action: tap | swipe | text | back | home | key".into()),
    };
    if code == 0 { Ok(format!("OK: {act}{}", if act == "text" { " (кириллица через input text не поддерживается)" } else { "" })) } else { Err(out) }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn raw_encode_with_header_sizes() {
        for hdr in [12usize, 16] {
            let (w, h) = (1080usize, 2400usize);
            let mut raw = vec![0u8; hdr + w * h * 4];
            raw[0..4].copy_from_slice(&(w as u32).to_le_bytes());
            raw[4..8].copy_from_slice(&(h as u32).to_le_bytes());
            raw[8..12].copy_from_slice(&1u32.to_le_bytes());
            for (i, px) in raw[hdr..].chunks_mut(4).enumerate() { px[0] = (i % 255) as u8; px[1] = 80; px[2] = 160; px[3] = 255; }
            let img = encode_raw(&raw).unwrap();
            assert_eq!((img.w, img.h), (540, 1200));
            assert!(img.bytes.starts_with(&[0xFF, 0xD8]) && img.bytes.len() < 400_000, "len {}", img.bytes.len());
        }
        assert!(encode_raw(&[0u8; 20]).is_err());
    }
    #[test]
    fn ui_parse() {
        let xml = r#"<hierarchy><node index="0" text="Wi-Fi &amp; сети" resource-id="a:id/t" class="android.widget.TextView" content-desc="" clickable="true" bounds="[0,100][1080,300]"/><node text="" content-desc="" clickable="false" class="x.View" bounds="[0,0][1,1]"/><node text="" content-desc="Назад" class="android.widget.ImageButton" clickable="true" bounds="[10,20][110,120]"/></hierarchy>"#;
        let o = parse_ui(xml);
        assert!(o.contains("\"Wi-Fi & сети\" [TextView] кликабельно центр=540,200"), "{o}");
        assert!(o.contains("\"Назад\" [ImageButton] кликабельно центр=60,70"), "{o}");
        assert_eq!(o.lines().count(), 2);
    }
}
