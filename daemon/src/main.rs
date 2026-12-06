mod agent;
mod backup;
mod llm;
mod modgen;
mod rpc;
mod screen;
mod tools;
mod util;

use std::sync::atomic::{AtomicUsize, Ordering::SeqCst};
use std::sync::Arc;
use std::time::Duration;

#[cfg(target_os = "android")]
use std::os::android::net::SocketAddrExt;
#[cfg(not(target_os = "android"))]
use std::os::linux::net::SocketAddrExt;

fn arg(args: &[String], k: &str) -> Option<String> {
    args.iter().position(|a| a == k).and_then(|i| args.get(i + 1)).cloned()
}

fn bind_abstract(name: &str) -> std::io::Result<tokio::net::UnixListener> {
    let addr = std::os::unix::net::SocketAddr::from_abstract_name(name.as_bytes())?;
    let l = std::os::unix::net::UnixListener::bind_addr(&addr)?;
    l.set_nonblocking(true)?;
    tokio::net::UnixListener::from_std(l)
}

#[tokio::main(flavor = "current_thread")]
async fn main() {
    let args: Vec<String> = std::env::args().collect();
    #[cfg(target_os = "android")]
    {
        let old = std::env::var("PATH").unwrap_or_default();
        std::env::set_var("PATH", format!("/system/bin:/system/xbin:/vendor/bin:/data/adb/magisk:/sbin:{old}"));
    }
    // Режим stdio: транспорт — pipes родительского su-процесса (запасной вариант, если SELinux не пускает по сокету).
    if args.iter().any(|a| a == "--stdio") {
        rpc::serve(tokio::io::join(tokio::io::stdin(), tokio::io::stdout())).await;
        return;
    }
    let uid: u32 = match arg(&args, "--uid").and_then(|s| s.parse().ok()) {
        Some(u) => u,
        None => { eprintln!("usage: rootaid --uid <app uid> [--stdio]"); std::process::exit(2); }
    };
    let listener = match bind_abstract(&format!("rootai.{uid}")) {
        Ok(l) => l,
        Err(e) => { eprintln!("bind: {e} (возможно демон уже запущен)"); return; }
    };
    let active = Arc::new(AtomicUsize::new(0));
    loop {
        tokio::select! {
            r = listener.accept() => {
                let Ok((st, _)) = r else { continue };
                // Доступ только для UID нашего приложения (или root).
                let ok = st.peer_cred().map(|c| c.uid() == uid || c.uid() == 0).unwrap_or(false);
                if !ok { continue; }
                let a = active.clone();
                a.fetch_add(1, SeqCst);
                tokio::spawn(async move { rpc::serve(st).await; a.fetch_sub(1, SeqCst); });
            }
            // Нет клиентов 45 с — демон выходит: 0 RAM и 0 батареи в фоне.
            _ = tokio::time::sleep(Duration::from_secs(45)) => { if active.load(SeqCst) == 0 { break; } }
        }
    }
}
