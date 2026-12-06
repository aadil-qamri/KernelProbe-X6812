// rust-core/kprobe-daemon/src/main.rs
use kprobe_common::DmesgEvent;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::{BufRead, BufReader, BufWriter, Write};
use std::os::unix::fs::FileTypeExt;
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::thread;

#[derive(Deserialize)]
#[serde(tag = "cmd")]
enum DaemonCmd {
    Ping,
    StartWindow { tag: String },
    StopWindow,
    ScanSysfs,
}

#[derive(Serialize)]
struct WindowResult {
    dmesg_errors: Vec<DmesgEvent>,
    kernel_oops_detected: bool,
}

fn main() {
    let sock_path = "/data/local/tmp/kprobe_root.sock";
    let _ = fs::remove_file(sock_path);

    let listener = UnixListener::bind(sock_path).expect("Failed to bind root daemon socket");
    // Allow app user to connect to the socket
    let _ = std::process::Command::new("chmod").args(["666", sock_path]).status();

    let live_kmsg_buffer: Arc<Mutex<Vec<DmesgEvent>>> = Arc::new(Mutex::new(Vec::new()));
    let capturing = Arc::new(Mutex::new(false));

    // Background thread streaming /dev/kmsg in real-time
    {
        let buf_clone = Arc::clone(&live_kmsg_buffer);
        let cap_clone = Arc::clone(&capturing);
        thread::spawn(move || {
            if let Ok(file) = File::open("/dev/kmsg") {
                let reader = BufReader::new(file);
                for line in reader.lines().flatten() {
                    if !*cap_clone.lock().unwrap() {
                        continue;
                    }
                    if let Some(evt) = parse_kmsg_line(&line) {
                        // Record KERN_ERR (3) and worse, or driver probe failures
                        if evt.level <= 3
                            || evt.message.contains("failed")
                            || evt.message.contains("-ENODEV")
                            || evt.message.contains("timeout")
                            || evt.message.contains("Unable to handle kernel")
                        {
                            buf_clone.lock().unwrap().push(evt);
                        }
                    }
                }
            }
        });
    }

    for stream in listener.incoming().flatten() {
        let buf_clone = Arc::clone(&live_kmsg_buffer);
        let cap_clone = Arc::clone(&capturing);
        thread::spawn(move || handle_client(stream, buf_clone, cap_clone));
    }
}

fn handle_client(
    stream: UnixStream,
    kmsg_buf: Arc<Mutex<Vec<DmesgEvent>>>,
    capturing: Arc<Mutex<bool>>,
) {
    let reader = BufReader::new(&stream);
    let mut writer = BufWriter::new(&stream);

    for line in reader.lines().flatten() {
        if let Ok(cmd) = serde_json::from_str::<DaemonCmd>(&line) {
            match cmd {
                DaemonCmd::Ping => {
                    let _ = writeln!(writer, "{{\"status\":\"ok\"}}");
                    let _ = writer.flush();
                }
                DaemonCmd::StartWindow { .. } => {
                    kmsg_buf.lock().unwrap().clear();
                    *capturing.lock().unwrap() = true;
                    let _ = writeln!(writer, "{{\"status\":\"capturing\"}}");
                    let _ = writer.flush();
                }
                DaemonCmd::StopWindow => {
                    *capturing.lock().unwrap() = false;
                    let events = kmsg_buf.lock().unwrap().clone();
                    let oops = events.iter().any(|e| {
                        e.message.contains("Internal error: Oops")
                            || e.message.contains("Unable to handle kernel")
                            || e.message.contains("BUG:")
                    });
                    let res = WindowResult {
                        dmesg_errors: events,
                        kernel_oops_detected: oops,
                    };
                    let json = serde_json::to_string(&res).unwrap_or_default();
                    let _ = writeln!(writer, "{}", json);
                    let _ = writer.flush();
                }
                DaemonCmd::ScanSysfs => {
                    let map = collect_critical_sysfs();
                    let json = serde_json::to_string(&map).unwrap_or_default();
                    let _ = writeln!(writer, "{}", json);
                    let _ = writer.flush();
                }
            }
        }
    }
}

/// Parses /dev/kmsg format: "level,seq,timestamp,flags;message"
fn parse_kmsg_line(line: &str) -> Option<DmesgEvent> {
    let (header, msg) = line.split_once(';')?;
    let mut parts = header.split(',');
    let prio: u8 = parts.next()?.parse().ok()?;
    let level = prio & 0x07;
    let _seq = parts.next()?;
    let ts_us: u64 = parts.next()?.parse().ok()?;

    Some(DmesgEvent {
        timestamp_us: ts_us,
        level,
        subsystem_tag: msg.split(':').next().unwrap_or("kernel").trim().to_string(),
        message: msg.trim().to_string(),
    })
}

/// Captures critical hardware sysfs trees for selene -> X6812 verification
fn collect_critical_sysfs() -> BTreeMap<String, String> {
    let roots = [
        "/sys/class/power_supply/battery",
        "/sys/class/thermal",
        "/sys/class/backlight",
        "/sys/class/leds",
        "/sys/devices/system/cpu/cpufreq",
        "/sys/power/suspend_stats",
        "/proc/asound/cards",
        "/proc/version",
    ];
    let mut out = BTreeMap::new();
    for r in roots {
        let p = Path::new(r);
        if p.is_file() {
            if let Ok(val) = fs::read_to_string(p) {
                out.insert(r.to_string(), val.trim().lines().next().unwrap_or("").to_string());
            }
        } else if p.is_dir() {
            if let Ok(entries) = fs::read_dir(p) {
                for entry in entries.flatten() {
                    let path = entry.path();
                    let path_str = path.to_string_lossy().to_string();
                    if let Ok(meta) = fs::symlink_metadata(&path) {
                        if meta.file_type().is_file() || meta.file_type().is_symlink() {
                            let val = fs::read_to_string(&path)
                                .unwrap_or_else(|_| "present".to_string())
                                .trim()
                                .lines()
                                .next()
                                .unwrap_or("present")
                                .to_string();
                            out.insert(path_str, val);
                        }
                    }
                }
            }
        }
    }
    out
}