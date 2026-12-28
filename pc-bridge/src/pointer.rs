//! Translates absolute touch coordinates from the tablet into WestPlay's relative
//! `PointerBlock` input using the exact inverse of `WestPlay-2.4.1/crates/host/src/pointer.rs`.

use std::fs;
use std::path::PathBuf;
use std::sync::atomic::Ordering;
use std::thread;
use std::time::{Duration, Instant};

use crate::westplay_abi::{BridgeMapping, PagePlace, PointerBlock};

const BASE_GAIN: f32 = 1.3;
const ACCELERATION: f32 = 0.55;
const MAX_ACCELERATED_SPEED: f32 = 4.0;
const MIN_INTERVAL_MS: f32 = 4.0;
const MAX_INTERVAL_MS: f32 = 50.0;

/// Matches WestPlay's `gain(speed) * sensitivity`.
fn gain(speed_counts_per_ms: f32, sensitivity: f32) -> f32 {
    BASE_GAIN
        * (1.0 + ACCELERATION * speed_counts_per_ms.clamp(0.0, MAX_ACCELERATED_SPEED))
        * sensitivity
}

/// Computes integer `(dx, dy)` mouse counts that WestPlay's `apply_movement` turns into
/// approximately `(move_x, move_y)` page pixels given the time interval `interval_ms`.
pub fn inverse_delta(move_x: f32, move_y: f32, interval_ms: f32, sensitivity: f32) -> (i32, i32) {
    let dist = move_x.hypot(move_y);
    if dist < 0.5 {
        return (0, 0);
    }
    let dt = interval_ms.clamp(MIN_INTERVAL_MS, MAX_INTERVAL_MS);
    let sens = sensitivity.clamp(0.5, 3.0);

    // Solve monotonic equation: c * gain(c / dt, sens) = dist
    let mut lo = 0.0_f32;
    let mut hi = (dist / (BASE_GAIN * sens)) + 1.0;
    for _ in 0..24 {
        let mid = 0.5 * (lo + hi);
        let moved = mid * gain(mid / dt, sens);
        if moved < dist {
            lo = mid;
        } else {
            hi = mid;
        }
    }
    let counts = 0.5 * (lo + hi);
    let scale = counts / dist;
    let fx = move_x * scale;
    let fy = move_y * scale;
    let bx = fx.floor() as i32;
    let by = fy.floor() as i32;

    // Pick the integer (dx, dy) among the 4 rounding neighbors closest to (move_x, move_y).
    let mut best = (fx.round() as i32, fy.round() as i32);
    let mut best_err = f32::INFINITY;
    for dx in [bx, bx + 1] {
        for dy in [by, by + 1] {
            let c = (dx as f32).hypot(dy as f32);
            let g = gain(c / dt, sens);
            let err = (dx as f32 * g - move_x).hypot(dy as f32 * g - move_y);
            if err < best_err {
                best_err = err;
                best = (dx, dy);
            }
        }
    }
    best
}

/// Reads WestPlay's `interaction.sensitivity` from `%APPDATA%\app.westplay\settings.json`.
pub fn load_westplay_sensitivity() -> f32 {
    let Some(appdata) = std::env::var_os("APPDATA") else {
        return 1.0;
    };
    let path = PathBuf::from(appdata)
        .join("app.westplay")
        .join("settings.json");
    let Ok(text) = fs::read_to_string(path) else {
        return 1.0;
    };
    let Ok(val) = serde_json::from_str::<serde_json::Value>(&text) else {
        return 1.0;
    };
    val.pointer("/interaction/sensitivity")
        .and_then(|v| v.as_f64())
        .map(|s| (s as f32).clamp(0.5, 3.0))
        .unwrap_or(1.0)
}

#[derive(Clone, Copy, Debug)]
pub enum TouchEvent {
    Down { nx: f32, ny: f32 },
    Move { nx: f32, ny: f32 },
    Up { nx: f32, ny: f32 },
    Wheel { nx: f32, ny: f32, notches: i16 },
    Reset,
    RightClick { nx: f32, ny: f32 },
}

pub struct TouchController {
    sensitivity: f32,
    cur_x: f32,
    cur_y: f32,
    synced: bool,
    touching: bool,
    last_move_consumed: Option<Instant>,
    last_sens_check: Instant,
}

impl TouchController {
    pub fn new() -> Self {
        let sens = load_westplay_sensitivity();
        println!("[Dokunmatik] WestPlay hassasiyeti: {:.2}", sens);
        Self {
            sensitivity: sens,
            cur_x: 0.0,
            cur_y: 0.0,
            synced: false,
            touching: false,
            last_move_consumed: None,
            last_sens_check: Instant::now(),
        }
    }

    fn refresh_sensitivity(&mut self) {
        if self.last_sens_check.elapsed() >= Duration::from_secs(5) {
            self.last_sens_check = Instant::now();
            let s = load_westplay_sensitivity();
            if (s - self.sensitivity).abs() > 0.001 {
                self.sensitivity = s;
                println!("[Dokunmatik] Hassasiyet güncellendi: {:.2}", s);
            }
        }
    }

    fn wait_consumed(pointer: &PointerBlock, timeout: Duration) -> bool {
        let start = Instant::now();
        while start.elapsed() < timeout {
            if pointer.dx.load(Ordering::Acquire) == 0 && pointer.dy.load(Ordering::Acquire) == 0 {
                return true;
            }
            thread::sleep(Duration::from_millis(1));
        }
        false
    }

    fn to_page_coords(nx: f32, ny: f32, place: PagePlace) -> (f32, f32) {
        let w = place.width.max(1) as f32;
        let h = place.height.max(1) as f32;
        let x = (nx.clamp(0.0, 1.0) * (w - 1.0)).clamp(0.0, w - 1.0);
        let y = (ny.clamp(0.0, 1.0) * (h - 1.0)).clamp(0.0, h - 1.0);
        (x, y)
    }

    /// Deterministically snaps WestPlay's cursor to `(0, 0)` and waits until consumed.
    fn home(&mut self, pointer: &PointerBlock) {
        pointer.buttons.store(0, Ordering::Release);
        pointer.active.store(1, Ordering::Release);
        pointer.dx.store(-6000, Ordering::Release);
        pointer.dy.store(-6000, Ordering::Release);
        Self::wait_consumed(pointer, Duration::from_millis(40));
        self.cur_x = 0.0;
        self.cur_y = 0.0;
        self.synced = true;
        self.last_move_consumed = Some(Instant::now());
    }

    /// Moves cursor from tracked `(cur_x, cur_y)` to `(tx, ty)`.
    fn move_to(&mut self, pointer: &PointerBlock, tx: f32, ty: f32, wait_ack: bool) {
        let mx = tx - self.cur_x;
        let my = ty - self.cur_y;
        if mx.hypot(my) < 0.75 {
            return;
        }
        let interval_ms = self
            .last_move_consumed
            .map_or(MAX_INTERVAL_MS, |t| t.elapsed().as_secs_f32() * 1000.0)
            .clamp(MIN_INTERVAL_MS, MAX_INTERVAL_MS);

        let (dx, dy) = inverse_delta(mx, my, interval_ms, self.sensitivity);
        if dx == 0 && dy == 0 {
            return;
        }

        // Update tracked position using the actual forward formula for the integer counts sent.
        let counts = (dx as f32).hypot(dy as f32);
        let actual_gain = gain(counts / interval_ms, self.sensitivity);
        self.cur_x = (self.cur_x + dx as f32 * actual_gain).max(0.0);
        self.cur_y = (self.cur_y + dy as f32 * actual_gain).max(0.0);

        pointer.active.store(1, Ordering::Release);
        pointer.dx.fetch_add(dx, Ordering::AcqRel);
        pointer.dy.fetch_add(dy, Ordering::AcqRel);

        if wait_ack {
            Self::wait_consumed(pointer, Duration::from_millis(25));
            self.last_move_consumed = Some(Instant::now());
        } else {
            self.last_move_consumed = Some(Instant::now());
        }
    }

    pub fn handle(&mut self, mapping: &BridgeMapping, event: TouchEvent, place: PagePlace) {
        self.refresh_sensitivity();
        let pointer = mapping.bridge().pointer;

        match event {
            TouchEvent::Reset => {
                self.touching = false;
                self.home(pointer);
            }
            TouchEvent::Down { nx, ny } => {
                let (tx, ty) = Self::to_page_coords(nx, ny, place);
                // Always home on fresh press so cursor never drifts from real finger position
                // even if the user also used the mouse in-game.
                self.home(pointer);
                self.move_to(pointer, tx, ty, true);
                pointer.buttons.store(PointerBlock::LEFT, Ordering::Release);
                self.touching = true;
            }
            TouchEvent::Move { nx, ny } => {
                if !self.touching {
                    return;
                }
                let (tx, ty) = Self::to_page_coords(nx, ny, place);
                if !self.synced {
                    self.home(pointer);
                }
                // Wait briefly only if previous batch hasn't been consumed yet so dt stays predictable
                Self::wait_consumed(pointer, Duration::from_millis(6));
                self.move_to(pointer, tx, ty, false);
            }
            TouchEvent::Up { nx, ny } => {
                if self.touching {
                    let (tx, ty) = Self::to_page_coords(nx, ny, place);
                    Self::wait_consumed(pointer, Duration::from_millis(8));
                    self.move_to(pointer, tx, ty, false);
                }
                pointer.buttons.store(0, Ordering::Release);
                self.touching = false;
            }
            TouchEvent::Wheel { nx, ny, notches } => {
                if notches == 0 {
                    return;
                }
                let (tx, ty) = Self::to_page_coords(nx, ny, place);
                if !self.touching {
                    self.home(pointer);
                    self.move_to(pointer, tx, ty, true);
                }
                pointer.active.store(1, Ordering::Release);
                pointer
                    .wheel
                    .fetch_add(i32::from(notches) * 120, Ordering::AcqRel);
            }
            TouchEvent::RightClick { nx, ny } => {
                let (tx, ty) = Self::to_page_coords(nx, ny, place);
                self.home(pointer);
                self.move_to(pointer, tx, ty, true);
                pointer
                    .buttons
                    .store(PointerBlock::RIGHT, Ordering::Release);
                thread::sleep(Duration::from_millis(30));
                pointer.buttons.store(0, Ordering::Release);
            }
        }
    }

    pub fn release(&mut self, mapping: &BridgeMapping) {
        if !self.synced || !mapping.matches() {
            return;
        }
        let pointer = mapping.bridge().pointer;
        pointer.buttons.store(0, Ordering::Release);
        pointer.active.store(0, Ordering::Release);
        self.touching = false;
        self.synced = false;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn inverse_delta_round_trips_accurately() {
        for sens in [0.5_f32, 1.0, 1.8, 3.0] {
            for dt in [4.0_f32, 12.0, 50.0] {
                for (tx, ty) in [
                    (40.0, 20.0),
                    (320.0, 180.0),
                    (640.0, 360.0),
                    (1200.0, 700.0),
                ] {
                    let (dx, dy) = inverse_delta(tx, ty, dt, sens);
                    let counts = (dx as f32).hypot(dy as f32);
                    let g = gain(counts / dt, sens);
                    let ax = dx as f32 * g;
                    let ay = dy as f32 * g;
                    let err = (ax - tx).hypot(ay - ty);
                    // Half a pixel-step diagonal bound due to integer DirectInput mouse counts
                    let max_err = (g * 0.75) + 0.5;
                    assert!(
                        err <= max_err,
                        "sens={sens} dt={dt} target=({tx},{ty}) got=({ax:.1},{ay:.1}) err={err:.2} max={max_err:.2}"
                    );
                }
            }
        }
    }
}
