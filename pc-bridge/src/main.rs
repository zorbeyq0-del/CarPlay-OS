mod avc;
mod capture;
mod pointer;
mod scs;
mod westplay_abi;

use std::io::{Read, Write};
use std::net::{IpAddr, TcpListener, TcpStream, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use image::ColorType;
use image::codecs::jpeg::JpegEncoder;

use crate::capture::{FrameReader, RawFrame};
use crate::pointer::{TouchController, TouchEvent};
use crate::westplay_abi::{BridgeMapping, PagePlace};

const DEFAULT_PORT: u16 = 8787;
const DISCOVERY_PORT: u16 = 8786;
const DEFAULT_JPEG_QUALITY: u8 = 92;
const DEFAULT_MAX_FPS: u32 = 45;

// Packet magic bytes
const SERVER_MAGIC: &[u8; 4] = b"WPT1";
const CLIENT_MAGIC: &[u8; 4] = b"WPI1";

const PKT_FRAME: u8 = 1;
const PKT_STATUS: u8 = 2;

const INPUT_DOWN: u8 = 1;
const INPUT_MOVE: u8 = 2;
const INPUT_UP: u8 = 3;
const INPUT_WHEEL: u8 = 4;
const INPUT_RESET: u8 = 5;
const INPUT_RIGHT_CLICK: u8 = 6;
const INPUT_VOLUME: u8 = 7;
const INPUT_DISPLAYED: u8 = 8;

struct Config {
    port: u16,
    quality: u8,
    max_fps: u32,
}

impl Config {
    fn from_args() -> Self {
        let mut cfg = Self {
            port: DEFAULT_PORT,
            quality: DEFAULT_JPEG_QUALITY,
            max_fps: DEFAULT_MAX_FPS,
        };
        let mut args = std::env::args().skip(1);
        while let Some(arg) = args.next() {
            match arg.as_str() {
                "--port" => {
                    if let Some(v) = args.next().and_then(|s| s.parse().ok()) {
                        cfg.port = v;
                    }
                }
                "--quality" => {
                    if let Some(v) = args.next().and_then(|s| s.parse::<u8>().ok()) {
                        cfg.quality = v.clamp(30, 95);
                    }
                }
                "--fps" => {
                    if let Some(v) = args.next().and_then(|s| s.parse::<u32>().ok()) {
                        cfg.max_fps = v.clamp(5, 60);
                    }
                }
                _ => {}
            }
        }
        cfg
    }
}

struct LatestRaw {
    frame: Mutex<Option<RawFrame>>,
    notify: Condvar,
}

impl LatestRaw {
    fn new() -> Self {
        Self {
            frame: Mutex::new(None),
            notify: Condvar::new(),
        }
    }

    fn put(&self, raw: RawFrame) {
        let mut guard = self.frame.lock().unwrap_or_else(|e| e.into_inner());
        *guard = Some(raw);
        self.notify.notify_one();
    }

    fn take_wait(&self, timeout: Duration) -> Option<RawFrame> {
        let guard = self.frame.lock().unwrap_or_else(|e| e.into_inner());
        let (mut guard, _) = self
            .notify
            .wait_timeout_while(guard, timeout, |opt| opt.is_none())
            .unwrap_or_else(|e| e.into_inner());
        guard.take()
    }
}

struct EncodedFrame {
    jpeg: Arc<Vec<u8>>,
    page_width: u16,
    page_height: u16,
}

struct Broadcast {
    latest: Mutex<Option<EncodedFrame>>,
    notify: Condvar,
    version: AtomicU64,
}

impl Broadcast {
    fn new() -> Self {
        Self {
            latest: Mutex::new(None),
            notify: Condvar::new(),
            version: AtomicU64::new(0),
        }
    }

    fn publish(&self, frame: EncodedFrame) -> Vec<u8> {
        let mut guard = self.latest.lock().unwrap_or_else(|e| e.into_inner());
        let previous = guard.replace(frame);
        self.version.fetch_add(1, Ordering::Release);
        self.notify.notify_all();
        drop(guard);
        // A slow writer may still own the old image. Only reuse unshared buffers.
        previous
            .and_then(|f| Arc::try_unwrap(f.jpeg).ok())
            .unwrap_or_default()
    }

    fn wait_next(
        &self,
        seen_version: u64,
        timeout: Duration,
    ) -> Option<(u64, Arc<Vec<u8>>, u16, u16)> {
        let guard = self.latest.lock().unwrap_or_else(|e| e.into_inner());
        let (guard, _) = self
            .notify
            .wait_timeout_while(guard, timeout, |_| {
                self.version.load(Ordering::Acquire) == seen_version
            })
            .unwrap_or_else(|e| e.into_inner());
        let v = self.version.load(Ordering::Acquire);
        if v == seen_version {
            return None;
        }
        guard
            .as_ref()
            .map(|f| (v, f.jpeg.clone(), f.page_width, f.page_height))
    }
}

struct SharedState {
    video: Mutex<std::sync::Weak<LatestRaw>>,
    penalty: AtomicU32,
    sharpen: AtomicBool,
    mapping: Arc<BridgeMapping>,
    raw_mailbox: Arc<LatestRaw>,
    broadcast: Arc<Broadcast>,
    page_place: Mutex<PagePlace>,
    clients: AtomicU32,
    frames_sent: AtomicU64,
    westplay_alive: AtomicBool,
    game_alive: AtomicBool,
    force_frame: AtomicBool,
}

fn main() {
    // The desktop controller owns this pipe. Stop its child even on a UI crash.
    if std::env::args().any(|arg| arg == "--desktop") {
        thread::spawn(|| {
            let mut line = String::new();
            let _ = std::io::stdin().read_line(&mut line);
            std::process::exit(0);
        });
    }
    let cfg = Config::from_args();
    let started = Instant::now();
    let installer = std::env::args()
        .skip_while(|s| s != "--install-ip")
        .nth(1)
        .and_then(|s| s.parse::<IpAddr>().ok());

    println!("==============================================");
    println!("   CarPlay OS Bridge {} Beta", env!("CARGO_PKG_VERSION"));
    println!("==============================================");

    let mapping = loop {
        match BridgeMapping::open() {
            Ok(m) => break Arc::new(m),
            Err(e) if e.code().0 == 0x80070002u32 as i32 => {
                println!("[Bekleniyor] WestPlay paylaşılan belleği bekleniyor...");
                thread::sleep(Duration::from_secs(1));
            }
            Err(e) => {
                eprintln!("[HATA] WestPlay belleği açılamadı veya sürümü uyuşmuyor: {e}");
                std::process::exit(1);
            }
        }
    };

    println!("[WestPlay] Bellek v{} bulundu.", mapping.version);
    let state = Arc::new(SharedState {
        video: Mutex::new(std::sync::Weak::new()),
        penalty: AtomicU32::new(0),
        sharpen: AtomicBool::new(false),
        mapping,
        raw_mailbox: Arc::new(LatestRaw::new()),
        broadcast: Arc::new(Broadcast::new()),
        page_place: Mutex::new(PagePlace::default()),
        clients: AtomicU32::new(0),
        frames_sent: AtomicU64::new(0),
        westplay_alive: AtomicBool::new(false),
        game_alive: AtomicBool::new(false),
        force_frame: AtomicBool::new(false),
    });

    print_local_ips(cfg.port);
    println!("[Ayar] Kalite: {} | Maks FPS: {}", cfg.quality, cfg.max_fps);
    println!(
        "[Bilgi] USB ile bağlanmak için: adb reverse tcp:{} tcp:{}",
        cfg.port, cfg.port
    );
    println!("----------------------------------------------");

    // 1. UDP auto-discovery beacon thread
    {
        let port = cfg.port;
        thread::spawn(move || run_discovery_beacon(port));
    }

    // 2. Capture thread (reads D3D11 shared texture from WestPlay)
    {
        let state = state.clone();
        let max_fps = cfg.max_fps;
        thread::spawn(move || run_capture_loop(state, max_fps));
    }

    // 3. JPEG encoder thread
    {
        let state = state.clone();
        let quality = cfg.quality;
        thread::spawn(move || run_encoder_loop(state, quality));
    }

    // 4. Status logger thread
    {
        let state = state.clone();
        thread::spawn(move || run_status_logger(state));
    }

    // 5. TCP server
    let listener = match TcpListener::bind(("0.0.0.0", cfg.port)) {
        Ok(l) => l,
        Err(e) => {
            eprintln!("[HATA] Port {} dinlenemedi: {e}", cfg.port);
            std::process::exit(1);
        }
    };
    println!(
        "[Hazır] Tablet bağlantısı bekleniyor (port {})...",
        cfg.port
    );

    for incoming in listener.incoming() {
        match incoming {
            Ok(stream) => {
                let state = state.clone();
                let allow_download = started.elapsed() < Duration::from_secs(1200)
                    && installer.is_some()
                    && stream.peer_addr().ok().map(|p| p.ip()) == installer;
                thread::spawn(move || {
                    if allow_download && serve_install(&stream) {
                        return;
                    }
                    handle_client(stream, state)
                });
            }
            Err(e) => {
                eprintln!("[Ağ] Bağlantı hatası: {e}");
                thread::sleep(Duration::from_millis(50));
            }
        }
    }
}

// During initial setup the browser sends a GET first. Normal tablet sessions
// wait for a WPT1 header. Never interpret any URL as a local filesystem path.
fn serve_install(mut s: &TcpStream) -> bool {
    let mut first = [0; 1];
    let _ = s.set_read_timeout(Some(Duration::from_millis(350)));
    let get = matches!(s.peek(&mut first), Ok(1)) && first[0] == b'G';
    let _ = s.set_read_timeout(None);
    if !get {
        return false;
    }
    let _ = s.set_read_timeout(Some(Duration::from_secs(2)));
    let _ = s.set_write_timeout(Some(Duration::from_secs(3)));
    let mut buf = [0; 4096];
    let mut used = 0;
    while used < buf.len() {
        let Ok(n) = s.read(&mut buf[used..]) else {
            return true;
        };
        if n == 0 {
            return true;
        }
        used += n;
        if buf[..used].windows(4).any(|b| b == b"\r\n\r\n") {
            break;
        }
    }
    if buf[..used].windows(4).any(|b| b == b"\r\n\r\n")
        && buf[..used].starts_with(b"GET /tablet.apk HTTP/1.")
        && let Ok(path) = std::env::current_exe()
        && let Ok(apk) = std::fs::read(path.with_file_name("CarPlayOS.apk"))
    {
        let _ = write!(
            s,
            "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.android.package-archive\r\nContent-Disposition: attachment; filename=CarPlayOS-{}.apk\r\nCache-Control: no-store\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
            env!("CARGO_PKG_VERSION"),
            apk.len()
        );
        let _ = s.write_all(&apk);
    } else {
        let _ = s.write_all(b"HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n");
    }
    true
}

fn capture_requested<T>(request: &AtomicBool, poll: impl FnOnce(bool) -> Option<T>) -> Option<T> {
    let force = request.swap(false, Ordering::AcqRel);
    let frame = poll(force);
    // A busy keyed mutex must not consume a one-shot refresh on a static map.
    if force && frame.is_none() {
        request.store(true, Ordering::Release);
    }
    frame
}

fn run_capture_loop(state: Arc<SharedState>, max_fps: u32) {
    let mut reader = FrameReader::new();
    let mut rgb_buf = Vec::new();
    let min_interval = Duration::from_micros(1_000_000 / max_fps.max(1) as u64);

    let mut last_host_hb = 0u64;
    let mut last_host_seen = Instant::now() - Duration::from_secs(10);
    let mut last_plugin_hb = 0u64;
    let mut last_plugin_seen = Instant::now() - Duration::from_secs(10);
    let mut last_capture = Instant::now() - min_interval;

    loop {
        let bridge = state.mapping.bridge();
        let host_hb = bridge.host.heartbeat.load(Ordering::Acquire);
        if host_hb != last_host_hb {
            last_host_hb = host_hb;
            last_host_seen = Instant::now();
        }
        let host_alive = host_hb != 0
            && state.mapping.matches()
            && last_host_seen.elapsed() < Duration::from_secs(3);
        state.westplay_alive.store(host_alive, Ordering::Release);

        let plugin_hb = bridge.plugin.heartbeat.load(Ordering::Acquire);
        if plugin_hb != last_plugin_hb {
            last_plugin_hb = plugin_hb;
            last_plugin_seen = Instant::now();
        }
        let game_alive = bridge.plugin.pid.load(Ordering::Acquire) != 0
            && state.mapping.matches()
            && last_plugin_seen.elapsed() < Duration::from_secs(3);
        state.game_alive.store(game_alive, Ordering::Release);

        let has_clients = state.clients.load(Ordering::Acquire) > 0;
        if !host_alive || (!has_clients && state.frames_sent.load(Ordering::Acquire) > 0) {
            if !host_alive {
                reader.reset();
            }
            thread::sleep(Duration::from_millis(80));
            continue;
        }

        let elapsed = last_capture.elapsed();
        if elapsed < min_interval {
            thread::sleep(min_interval - elapsed);
        }

        if let Some(mut raw) = capture_requested(&state.force_frame, |force| {
            reader.poll(&state.mapping, force, &mut rgb_buf)
        }) {
            if state.sharpen.load(Ordering::Relaxed) {
                raw.enhance(&mut rgb_buf);
            }
            last_capture = Instant::now();
            let place = reader.last_place();
            *state.page_place.lock().unwrap_or_else(|e| e.into_inner()) = place;
            let video = state.video.lock().unwrap().upgrade();
            if let Some(queue) = video {
                if state.clients.load(Ordering::Acquire) > 1 {
                    queue.put(raw.clone());
                    state.raw_mailbox.put(raw);
                } else {
                    queue.put(raw);
                }
            } else {
                state.raw_mailbox.put(raw);
            }
        } else {
            thread::sleep(Duration::from_millis(2));
        }
    }
}

fn run_encoder_loop(state: Arc<SharedState>, quality: u8) {
    let mut jpeg_buf: Vec<u8> = Vec::with_capacity(256 * 1024);
    loop {
        let Some(raw) = state.raw_mailbox.take_wait(Duration::from_millis(250)) else {
            continue;
        };
        jpeg_buf.clear();
        let loss = state.penalty.load(Ordering::Relaxed).min(22) as u8;
        let mut encoder =
            JpegEncoder::new_with_quality(&mut jpeg_buf, quality.saturating_sub(loss).max(30));
        if encoder
            .encode(
                &raw.rgb,
                raw.crop_width,
                raw.crop_height,
                ColorType::Rgb8.into(),
            )
            .is_ok()
        {
            let byte_count = jpeg_buf.len();
            jpeg_buf = state.broadcast.publish(EncodedFrame {
                jpeg: Arc::new(jpeg_buf),
                page_width: raw.page_width.min(u16::MAX as u32) as u16,
                page_height: raw.page_height.min(u16::MAX as u32) as u16,
            });
            if state.frames_sent.fetch_add(1, Ordering::Release) == 0 {
                println!(
                    "[Görüntü] İlk kare hazır ({}x{}, {} bayt JPEG).",
                    raw.crop_width, raw.crop_height, byte_count
                );
            }
        }
    }
}

fn run_status_logger(state: Arc<SharedState>) {
    let desktop = std::env::args().any(|arg| arg == "--desktop");
    let mut last_frames = 0u64;
    let mut last_source = state
        .mapping
        .bridge()
        .host
        .frame_seq
        .load(Ordering::Acquire);
    let mut last_wp = false;
    let mut last_game = false;
    loop {
        thread::sleep(Duration::from_secs(2));
        let wp = state.westplay_alive.load(Ordering::Acquire);
        let game = state.game_alive.load(Ordering::Acquire);
        let clients = state.clients.load(Ordering::Acquire);
        let frames = state.frames_sent.load(Ordering::Relaxed);
        let fps = frames.saturating_sub(last_frames) / 2;
        last_frames = frames;
        let source = state
            .mapping
            .bridge()
            .host
            .frame_seq
            .load(Ordering::Acquire);
        let source_fps = source.saturating_sub(last_source) / 2;
        last_source = source;
        if desktop {
            println!(
                "@status {} {} {clients} {source_fps} {fps}",
                wp as u8, game as u8
            );
        }

        if wp != last_wp {
            last_wp = wp;
            println!(
                "[WestPlay] {}",
                if wp {
                    "Bağlandı! Ekran yakalanıyor."
                } else {
                    "Bekleniyor... (WestPlay'i başlatın)"
                }
            );
        }
        if game != last_game {
            last_game = game;
            println!(
                "[Oyun] {}",
                if game {
                    "ETS2/ATS algılandı."
                } else {
                    "Oyun kapalı (WestPlay ekranı yine de aktarılıyor)."
                }
            );
        }
        if clients > 0 {
            let place = *state.page_place.lock().unwrap_or_else(|e| e.into_inner());
            println!(
                "[Durum] Tablet: {} | Kaynak: {source_fps} FPS | Kodlanan: {} FPS | Boyut: {}x{} | WestPlay: {} | Oyun: {}",
                clients,
                fps,
                place.width,
                place.height,
                if wp { "Açık" } else { "Kapalı" },
                if game { "Açık" } else { "Kapalı" }
            );
        }
    }
}

fn handle_client(stream: TcpStream, state: Arc<SharedState>) {
    let peer = stream
        .peer_addr()
        .map(|a| a.to_string())
        .unwrap_or_else(|_| "bilinmeyen".into());
    println!("[Tablet] Bağlandı: {peer}");

    let _ = stream.set_nodelay(true);
    let _ = stream.set_write_timeout(Some(Duration::from_secs(3)));

    let mut read_stream = match stream.try_clone() {
        Ok(s) => s,
        Err(e) => {
            eprintln!("[Tablet] Soket klonlanamadı: {e}");
            return;
        }
    };
    let mut write_stream = stream;

    // Start with a fresh capture, never a cached frame from a previous session.
    let mut seen_version = state.broadcast.version.load(Ordering::Acquire);
    state.clients.fetch_add(1, Ordering::AcqRel);
    state.force_frame.store(true, Ordering::Release);

    let done = Arc::new(AtomicBool::new(false));
    let done_reader = done.clone();
    let state_reader = state.clone();
    let displayed = Arc::new(AtomicU64::new(0));
    let receipts = displayed.clone();
    let writer = thread::current();
    let options = Arc::new(AtomicU32::new(0));
    let commands = options.clone();
    let update = Arc::new(AtomicBool::new(false));
    let request = update.clone();

    let reader_handle = thread::spawn(move || {
        let mut touch = TouchController::new();
        let mut last_volume = Instant::now() - Duration::from_secs(1);
        let mut buf = [0u8; 16];
        while !done_reader.load(Ordering::Acquire) {
            match read_stream.read_exact(&mut buf) {
                Ok(()) => {
                    if &buf[0..4] != CLIENT_MAGIC {
                        continue;
                    }
                    let kind = buf[4];
                    let nx = f32::from_be_bytes([buf[6], buf[7], buf[8], buf[9]]);
                    let ny = f32::from_be_bytes([buf[10], buf[11], buf[12], buf[13]]);
                    let delta = i16::from_be_bytes([buf[14], buf[15]]);
                    let ev = match kind {
                        INPUT_DISPLAYED => {
                            receipts.fetch_add(1, Ordering::Release);
                            writer.unpark();
                            continue;
                        }
                        9 => {
                            state_reader
                                .sharpen
                                .store(delta & 8 != 0, Ordering::Relaxed);
                            state_reader.force_frame.store(true, Ordering::Release);
                            commands.store(1 | (delta as u32 & 22), Ordering::Release);
                            continue;
                        }
                        10 => {
                            request.store(true, Ordering::Release);
                            continue;
                        }
                        INPUT_VOLUME | 11 => {
                            if matches!(delta, -1 | 1)
                                && state_reader.westplay_alive.load(Ordering::Acquire)
                                && last_volume.elapsed() >= Duration::from_millis(65)
                            {
                                state_reader.mapping.volume_step(delta > 0, kind == 11);
                                last_volume = Instant::now();
                            }
                            continue;
                        }
                        INPUT_DOWN => Some(TouchEvent::Down { nx, ny }),
                        INPUT_MOVE => Some(TouchEvent::Move { nx, ny }),
                        INPUT_UP => Some(TouchEvent::Up { nx, ny }),
                        INPUT_WHEEL => Some(TouchEvent::Wheel {
                            nx,
                            ny,
                            notches: delta,
                        }),
                        INPUT_RESET => Some(TouchEvent::Reset),
                        INPUT_RIGHT_CLICK => Some(TouchEvent::RightClick { nx, ny }),
                        _ => None,
                    };
                    if let Some(ev) = ev
                        && state_reader.westplay_alive.load(Ordering::Acquire)
                        && state_reader.mapping.matches()
                        && nx.is_finite()
                        && ny.is_finite()
                    {
                        let place = *state_reader
                            .page_place
                            .lock()
                            .unwrap_or_else(|e| e.into_inner());
                        touch.handle(&state_reader.mapping, ev, place);
                    }
                }
                Err(e) => {
                    if !done_reader.load(Ordering::Acquire) {
                        eprintln!("[Tablet] Okuma durdu: {e}");
                    }
                    break;
                }
            }
        }
        touch.release(&state_reader.mapping);
        done_reader.store(true, Ordering::Release);
        writer.unpark();
    });

    let mut sent = 0u64;
    let mut video: Option<(Arc<LatestRaw>, avc::Encoder)> = None;
    let mut failed = false;
    let mut last_dash = Instant::now() - Duration::from_secs(1);
    let mut instruments = scs::Instruments::default();
    let mut extended = Vec::new();
    let mut last_update = Instant::now() - Duration::from_secs(15);
    let mut adjust = Instant::now();
    let mut waited = Duration::ZERO;
    let mut last_ack = 0;
    let mut progress = Instant::now();
    let mut last_status = Instant::now() - Duration::from_secs(2);
    while !done.load(Ordering::Acquire) {
        let mode = options.load(Ordering::Acquire);
        let flags = status_flags(&state);
        if mode != 0 && last_dash.elapsed() >= Duration::from_millis(100) {
            last_dash = Instant::now();
            let game = state.mapping.bridge().plugin.game.load(Ordering::Acquire);
            let data = if flags & 2 != 0 {
                instruments.merge(game, state.mapping.instruments())
            } else {
                instruments = scs::Instruments::default();
                None
            };
            let bytes: &[u8] = if flags & 2 == 0 {
                &[]
            } else {
                data.as_ref().map_or(&[], |x| &x[..])
            };
            // Bit 16 opts into a JSON trip extension following the original 40 bytes.
            extended.clear();
            let payload = if mode & 16 != 0 && bytes.len() == 40 && !instruments.trip.is_empty() {
                extended.extend_from_slice(bytes);
                extended.extend_from_slice(&instruments.trip);
                &extended[..]
            } else {
                bytes
            };
            if write_packet(&mut write_stream, 3, flags, 0, 0, payload).is_err() {
                break;
            }
        }
        if update.swap(false, Ordering::AcqRel)
            && mode != 0
            && last_update.elapsed() >= Duration::from_secs(10)
        {
            last_update = Instant::now();
            let apk = std::env::current_exe()
                .ok()
                .map(|p| p.with_file_name("CarPlayOS.apk"))
                .and_then(|p| std::fs::read(p).ok())
                .filter(|v| v.len() <= 8 * 1024 * 1024)
                .unwrap_or_default();
            if write_packet(&mut write_stream, 4, flags, 0, 0, &apk).is_err() {
                break;
            }
        }
        if adjust.elapsed() >= Duration::from_secs(1) {
            if state.clients.load(Ordering::Acquire) == 1 {
                let penalty = state.penalty.load(Ordering::Relaxed);
                let next = if mode & 4 == 0 || video.is_some() {
                    0
                } else if waited.as_millis() > 240 {
                    (penalty + 5).min(22)
                } else if waited.as_millis() < 70 {
                    penalty.saturating_sub(2)
                } else {
                    penalty
                };
                state.penalty.store(next, Ordering::Relaxed);
            }
            adjust = Instant::now();
            waited = Duration::ZERO;
        }
        // Older APKs never acknowledge. Once supported, keep at most two
        // frames in flight and pick the newest broadcast after a slow draw.
        let ack = displayed.load(Ordering::Acquire);
        if ack != last_ack || sent.saturating_sub(ack) < 2 {
            progress = Instant::now();
            last_ack = ack;
        }
        if ack > 0 && sent.saturating_sub(ack) >= 2 {
            if progress.elapsed() > Duration::from_secs(4) {
                eprintln!("[Tablet] 4 saniyedir görüntü onayı gelmedi.");
                break;
            }
            let start = Instant::now();
            thread::park_timeout(Duration::from_millis(100));
            waited += start.elapsed();
            continue;
        }
        if mode & 2 != 0 && !failed && video.is_none() {
            let mut slot = state.video.lock().unwrap();
            if slot.upgrade().is_none()
                && let Ok(enc) = avc::Encoder::start()
            {
                let queue = Arc::new(LatestRaw::new());
                *slot = Arc::downgrade(&queue);
                video = Some((queue, enc));
                state.force_frame.store(true, Ordering::Release);
            } else {
                failed = true;
            }
        }
        if failed {
            if write_packet(&mut write_stream, 6, flags, 0, 0, &[]).is_err() {
                break;
            }
            options.fetch_and(!2, Ordering::Release);
            failed = false;
        }
        if let Some((queue, encoder)) = &video {
            if let Some(raw) = queue.take_wait(Duration::from_millis(85)) {
                let (pw, ph) = (raw.page_width as u16, raw.page_height as u16);
                if let Some(packet) = encoder.encode(raw) {
                    if write_packet(&mut write_stream, 5, flags, pw, ph, &packet).is_err() {
                        break;
                    }
                    sent += 1;
                    state.frames_sent.fetch_add(1, Ordering::Relaxed);
                } else {
                    video = None;
                    failed = true;
                    state.force_frame.store(true, Ordering::Release);
                    eprintln!("[Video] H.264 kullanılamıyor, JPEG'e dönüldü.");
                }
            }
            continue;
        }
        if let Some((v, jpeg, pw, ph)) = state
            .broadcast
            .wait_next(seen_version, Duration::from_millis(90))
        {
            seen_version = v;
            let flags = status_flags(&state);
            let start = Instant::now();
            if let Err(e) = write_packet(&mut write_stream, PKT_FRAME, flags, pw, ph, &jpeg) {
                eprintln!("[Tablet] Görüntü gönderilemedi: {e}");
                break;
            }
            waited += start.elapsed();
            sent += 1;
        } else if last_status.elapsed() >= Duration::from_secs(1) {
            last_status = Instant::now();
            let flags = status_flags(&state);
            let place = *state.page_place.lock().unwrap_or_else(|e| e.into_inner());
            if write_packet(
                &mut write_stream,
                PKT_STATUS,
                flags,
                place.width.min(u16::MAX as u32) as u16,
                place.height.min(u16::MAX as u32) as u16,
                &[],
            )
            .is_err()
            {
                break;
            }
        }
    }

    done.store(true, Ordering::Release);
    let _ = write_stream.shutdown(std::net::Shutdown::Both);
    let _ = reader_handle.join();
    if state.clients.fetch_sub(1, Ordering::AcqRel) == 1 {
        state.penalty.store(0, Ordering::Relaxed);
        state.sharpen.store(false, Ordering::Relaxed);
    }
    println!("[Tablet] Bağlantı kesildi: {peer}");
}

fn status_flags(state: &SharedState) -> u8 {
    let mut f = 4u8 | 8 | 16; // remote volume, frame receipts, tablet extensions
    if state.westplay_alive.load(Ordering::Acquire) {
        f |= 1;
    }
    if state.game_alive.load(Ordering::Acquire) {
        f |= 2;
    }
    f
}

fn write_packet(
    stream: &mut TcpStream,
    pkt_type: u8,
    flags: u8,
    page_width: u16,
    page_height: u16,
    payload: &[u8],
) -> std::io::Result<()> {
    let mut header = [0u8; 16];
    header[0..4].copy_from_slice(SERVER_MAGIC);
    header[4] = pkt_type;
    header[5] = flags;
    header[6..8].copy_from_slice(&page_width.to_be_bytes());
    header[8..10].copy_from_slice(&page_height.to_be_bytes());
    header[10..12].copy_from_slice(&0u16.to_be_bytes());
    header[12..16].copy_from_slice(&(payload.len() as u32).to_be_bytes());
    stream.write_all(&header)?;
    if !payload.is_empty() {
        stream.write_all(payload)?;
    }
    Ok(())
}

fn run_discovery_beacon(tcp_port: u16) {
    let Ok(socket) = UdpSocket::bind(("0.0.0.0", DISCOVERY_PORT)) else {
        return;
    };
    let _ = socket.set_broadcast(true);
    let _ = socket.set_read_timeout(Some(Duration::from_millis(200)));
    let msg = format!("WESTPLAY_TABLET:{tcp_port}");
    let mut buf = [0u8; 64];
    let mut last_broadcast = Instant::now() - Duration::from_secs(5);

    loop {
        if let Ok((n, src)) = socket.recv_from(&mut buf)
            && buf[..n].starts_with(b"WESTPLAY_FIND")
        {
            let _ = socket.send_to(msg.as_bytes(), src);
        }
        if last_broadcast.elapsed() >= Duration::from_secs(1) {
            last_broadcast = Instant::now();
            let _ = socket.send_to(msg.as_bytes(), ("255.255.255.255", DISCOVERY_PORT));
        }
    }
}

fn print_local_ips(port: u16) {
    // Best-effort local IP detection via UDP connect trick (no packet sent)
    if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
        if sock.connect("192.168.1.1:80").is_ok()
            && let Ok(addr) = sock.local_addr()
            && let IpAddr::V4(ip) = addr.ip()
            && !ip.is_loopback()
        {
            println!("[Ağ] Bilgisayar IP: {}  (Port: {})", ip, port);
            return;
        }
        if sock.connect("8.8.8.8:80").is_ok()
            && let Ok(addr) = sock.local_addr()
        {
            println!("[Ağ] Bilgisayar IP: {}  (Port: {})", addr.ip(), port);
            return;
        }
    }
    println!(
        "[Ağ] Dinleme portu: {} (ipconfig komutuyla yerel IP'nizi görebilirsiniz)",
        port
    );
}

#[cfg(test)]
mod stream_tests {
    use super::*;

    #[test]
    fn retry_busy_refresh_and_keep_concurrent_request() {
        let flag = AtomicBool::new(true);
        assert_eq!(
            capture_requested(&flag, |force| {
                assert!(force);
                None::<u8>
            }),
            None
        );
        assert_eq!(
            capture_requested(&flag, |force| {
                assert!(force);
                flag.store(true, Ordering::Release);
                Some(7)
            }),
            Some(7)
        );
        assert_eq!(capture_requested(&flag, Some), Some(true));
        assert_eq!(capture_requested(&flag, Some), Some(false));
    }

    #[test]
    fn recycle_only_after_last_writer_releases_image() {
        let b = Broadcast::new();
        let image = |v| EncodedFrame {
            jpeg: Arc::new(vec![v; 128]),
            page_width: 1280,
            page_height: 720,
        };
        b.publish(image(1));
        let (version, held, ..) = b.wait_next(0, Duration::ZERO).unwrap();
        assert!(b.publish(image(2)).is_empty());
        let mut reused = b.publish(image(3));
        assert_eq!(reused, vec![2; 128]);
        reused.fill(4);
        assert_eq!(held.as_slice(), &[1; 128]);
        let (last, latest, ..) = b.wait_next(version, Duration::ZERO).unwrap();
        assert_eq!(latest.as_slice(), &[3; 128]);
        assert!(b.wait_next(last, Duration::ZERO).is_none());
    }

    #[test]
    fn tcp_packet_boundaries_and_disconnect() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let mut tx = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let (mut rx, _) = listener.accept().unwrap();
        rx.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
        write_packet(&mut tx, PKT_FRAME, 31, 1280, 720, &[9, 8, 7]).unwrap();
        write_packet(&mut tx, PKT_STATUS, 28, 0, 0, &[]).unwrap();
        tx.shutdown(std::net::Shutdown::Write).unwrap();
        let mut bytes = Vec::new();
        rx.read_to_end(&mut bytes).unwrap();
        assert_eq!(&bytes,b"WPT1\x01\x1f\x05\x00\x02\xd0\0\0\0\0\0\x03\x09\x08\x07WPT1\x02\x1c\0\0\0\0\0\0\0\0\0\0");
    }
}
