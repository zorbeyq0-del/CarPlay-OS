//! WestPlay 2.4.1 (v29) and 3.1.0 (v41). Tablet writes pointer and volume presses.
//! Used strictly to read the live shared frame texture metadata and write touch pointer input
//! without modifying a single byte of WestPlay.

#![allow(dead_code)]

use std::cell::UnsafeCell;
use std::sync::atomic::{AtomicI32, AtomicU32, AtomicU64, Ordering, fence};

use windows::Win32::Foundation::{CloseHandle, HANDLE};
use windows::Win32::System::Memory::{
    FILE_MAP_ALL_ACCESS, MEMORY_MAPPED_VIEW_ADDRESS, MapViewOfFile, OpenFileMappingW,
    UnmapViewOfFile,
};
use windows_core::HSTRING;

pub const BRIDGE_MAGIC: u32 = u32::from_le_bytes(*b"WPB7");
pub const BRIDGE_VERSION: u32 = 29;
pub const SCREEN_WIDTH: u32 = 1280;
pub const SCREEN_HEIGHT: u32 = 720;
pub const FRAME_KEY: u64 = 0;
pub const KEYBIND_COUNT: usize = 5;
pub const NEARBY_MAX: usize = 128;
pub const MAX_VIAS: usize = 9;
pub const SEQLOCK_READ_TRIES: u32 = 100_000;

pub fn bridge_name() -> String {
    format!("Local\\WestPlay.Bridge.v{BRIDGE_VERSION}")
}

pub fn frame_texture_name(generation: u32) -> String {
    format!("Local\\WestPlay.Frame.v8.{generation}")
}

/// Ordered list matching `WestPlay-2.4.1/crates/shared/screen_layouts.txt`.
pub const SCREEN_LAYOUT_IDS: &[&str] = &[
    "generic",
    "daf-2021",
    "scania-2025",
    "renault-t-2024",
    "iveco-sway",
    "scania-2025-advanced",
    "volvo-fh",
    "tablet",
    "ob-gps",
    "scania-touring",
    "man-lions-24",
];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PagePlace {
    pub left: u32,
    pub top: u32,
    pub width: u32,
    pub rows: u32,
    pub height: u32,
}

impl Default for PagePlace {
    fn default() -> Self {
        Self {
            left: 0,
            top: 0,
            width: SCREEN_WIDTH,
            rows: SCREEN_HEIGHT,
            height: SCREEN_HEIGHT,
        }
    }
}

#[derive(Clone, Copy, Debug)]
struct Glass {
    left: f64,
    right: f64,
    top: f64,
    bottom: f64,
    width_cm: f64,
    height_cm: f64,
}

impl Glass {
    fn place(&self) -> PagePlace {
        let (width, rows) = (f64::from(SCREEN_WIDTH), f64::from(SCREEN_HEIGHT));
        let (left, right) = ((self.left * width).floor(), (self.right * width).ceil());
        let (top, bottom) = ((self.top * rows).floor(), (self.bottom * rows).ceil());
        let width = right - left;
        let height = (width * self.height_cm / self.width_cm).round();
        PagePlace {
            left: left as u32,
            top: top as u32,
            width: width as u32,
            rows: (bottom - top) as u32,
            height: height as u32,
        }
    }
}

const OB_TABLET: Glass = Glass {
    left: 0.0214,
    right: 0.9786,
    top: 0.0214,
    bottom: 0.9786,
    width_cm: 20.12,
    height_cm: 12.21,
};

const OB_GPS_GLASS: &[(&str, Glass)] = &[
    ("setra516hd", OB_TABLET),
    ("t16shd", OB_TABLET),
    (
        "setradt531",
        Glass {
            left: 0.0123,
            right: 0.9877,
            top: 0.0123,
            bottom: 0.9877,
            width_cm: 17.55,
            height_cm: 10.80,
        },
    ),
    (
        "manlions",
        Glass {
            left: 0.0047,
            right: 0.9965,
            top: 0.0047,
            bottom: 0.9964,
            width_cm: 13.14,
            height_cm: 7.32,
        },
    ),
];

pub fn page_height(index: usize) -> u32 {
    match SCREEN_LAYOUT_IDS.get(index).copied() {
        Some("generic") => 793,
        Some("scania-2025") => 784,
        Some("scania-2025-advanced") => 711,
        Some("iveco-sway") => 717,
        Some("volvo-fh") => 731,
        Some("tablet") => 898,
        Some("ob-gps") => 744,
        Some("scania-touring") => 730,
        Some("man-lions-24") => 784,
        _ => SCREEN_HEIGHT,
    }
}

pub fn page_place(layout_index: usize, truck_id: &str) -> PagePlace {
    if SCREEN_LAYOUT_IDS.get(layout_index).copied() == Some("ob-gps") {
        let model = truck_id.strip_prefix("vehicle.").unwrap_or(truck_id);
        if let Some((_, glass)) = OB_GPS_GLASS.iter().find(|(id, _)| *id == model) {
            return glass.place();
        }
    }
    PagePlace {
        left: 0,
        top: 0,
        width: SCREEN_WIDTH,
        rows: SCREEN_HEIGHT,
        height: page_height(layout_index),
    }
}

#[repr(C)]
pub struct Bridge {
    pub magic: AtomicU32,
    pub version: AtomicU32,
    pub plugin: PluginBlock,
    pub host: HostBlock,
    pub route: RouteBlock,
    pub typing: TypingBlock,
}

#[repr(C)]
pub struct PluginBlock {
    pub pid: AtomicU32,
    pub game: AtomicU32,
    pub heartbeat: AtomicU64,
    pub adapter_luid_low: AtomicU32,
    pub adapter_luid_high: AtomicI32,
    pub screen_layout: AtomicU32,
    pub screen_frame: AtomicU64,
    pub cab_frame: AtomicU64,
    pub parking_frame: AtomicU64,
    pub truck_supported: AtomicU32,
    pub telemetry: SeqLock<Telemetry>,
    pub truck: SeqLock<TruckInfo>,
    pub job: SeqLock<JobInfo>,
    pub pointer: PointerBlock,
    pub nearby: SeqLock<Nearby>,
    pub keybind_presses: [AtomicU32; KEYBIND_COUNT],
    pub keybind_holds: [AtomicU32; KEYBIND_COUNT],
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct NearbyPlayer {
    pub id: i32,
    pub heading: f32,
    pub x: f64,
    pub z: f64,
}

#[repr(C)]
#[derive(Clone, Copy, Debug)]
pub struct Nearby {
    pub frame: u64,
    pub server: u64,
    pub local: i32,
    pub count: u32,
    pub players: [NearbyPlayer; NEARBY_MAX],
}

#[repr(C)]
pub struct KeyQueue<const N: usize = 16> {
    head: AtomicU32,
    tail: AtomicU32,
    keys: [AtomicU32; N],
}

#[repr(C)]
pub struct PointerBlock {
    pub active: AtomicU32,
    pub dx: AtomicI32,
    pub dy: AtomicI32,
    pub wheel: AtomicI32,
    pub buttons: AtomicU32,
}

impl PointerBlock {
    pub const LEFT: u32 = 1;
    pub const RIGHT: u32 = 2;
    pub const MIDDLE: u32 = 4;
}

#[repr(C)]
pub struct HostBlock {
    pub pid: AtomicU32,
    pub heartbeat: AtomicU64,
    pub frame_generation: AtomicU32,
    pub frame_width: AtomicU32,
    pub frame_height: AtomicU32,
    pub frame_seq: AtomicU64,
    pub screen_enabled: AtomicU32,
    pub interaction_key: AtomicU32,
    pub interaction_toggle: AtomicU32,
    pub keybinds: [AtomicU32; KEYBIND_COUNT],
}

#[repr(C)]
pub struct TypingBlock {
    pub selection: AtomicU32,
    pub state: AtomicU32,
    pub keys: KeyQueue<64>,
}

#[repr(C)]
pub struct RouteBlock {
    pub action: AtomicU32,
    pub node: AtomicU64,
    pub request: AtomicU32,
    pub answered: AtomicU32,
    pub answer: AtomicI32,
    pub vias: [AtomicU64; MAX_VIAS],
    pub via_count: AtomicU32,
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Telemetry {
    pub x: f64,
    pub y: f64,
    pub z: f64,
    pub heading: f32,
    pub pitch: f32,
    pub roll: f32,
    pub speed: f32,
    pub engine_rpm: f32,
    pub gear: i32,
    pub displayed_gear: i32,
    pub cruise_control_speed: f32,
    pub fuel: f32,
    pub fuel_range: f32,
    pub navigation_distance: f32,
    pub navigation_time: f32,
    pub navigation_speed_limit: f32,
    pub game_time: u32,
    pub local_scale: f32,
    pub dashboard_backlight: f32,
    pub electric_enabled: bool,
    pub engine_enabled: bool,
    pub parking_brake: bool,
    pub low_beam: bool,
    pub high_beam: bool,
    pub left_blinker: bool,
    pub right_blinker: bool,
    pub paused: bool,
    pub head_x: f32,
    pub head_y: f32,
    pub head_z: f32,
    pub head_heading: f32,
    pub head_pitch: f32,
    pub camera_known: bool,
    pub camera_x: f32,
    pub camera_y: f32,
    pub camera_z: f32,
    pub cabin_x: f32,
    pub cabin_y: f32,
    pub cabin_z: f32,
    pub steering: f32,
    pub multiplayer_time_offset: i32,
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct TruckInfo {
    pub brand_id: FixedStr<32>,
    pub brand: FixedStr<64>,
    pub id: FixedStr<64>,
    pub name: FixedStr<64>,
    pub head: [f32; 3],
    pub axles: u32,
    pub plate: FixedStr<32>,
    pub plate_country: FixedStr<32>,
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct JobInfo {
    pub active: bool,
    pub cargo_loaded: bool,
    pub special: bool,
    pub cargo: FixedStr<64>,
    pub cargo_mass: f32,
    pub source_city: FixedStr<64>,
    pub source_company: FixedStr<64>,
    pub destination_city: FixedStr<64>,
    pub destination_company: FixedStr<64>,
    pub delivery_time: u32,
    pub planned_distance_km: u32,
    pub income: u64,
}

#[repr(C)]
#[derive(Clone, Copy, PartialEq, Eq)]
pub struct FixedStr<const N: usize>([u8; N]);

impl<const N: usize> FixedStr<N> {
    pub fn as_str(&self) -> &str {
        let len = self.0.iter().position(|&b| b == 0).unwrap_or(N);
        match std::str::from_utf8(&self.0[..len]) {
            Ok(text) => text,
            Err(error) => std::str::from_utf8(&self.0[..error.valid_up_to()]).unwrap_or_default(),
        }
    }
}

impl<const N: usize> Default for FixedStr<N> {
    fn default() -> Self {
        Self([0; N])
    }
}

impl<const N: usize> std::fmt::Debug for FixedStr<N> {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        std::fmt::Debug::fmt(self.as_str(), f)
    }
}

#[repr(C)]
pub struct SeqLock<T: Plain> {
    sequence: AtomicU32,
    value: UnsafeCell<T>,
}

/// # Safety
/// Any byte-by-byte mix of two valid values must be a valid value.
pub unsafe trait Plain: Copy {}

unsafe impl Plain for Telemetry {}
unsafe impl Plain for TruckInfo {}
unsafe impl Plain for JobInfo {}
unsafe impl Plain for Nearby {}
unsafe impl<T: Plain> Sync for SeqLock<T> {}

impl<T: Plain> SeqLock<T> {
    pub fn read(&self) -> Option<T> {
        for _ in 0..SEQLOCK_READ_TRIES {
            let before = self.sequence.load(Ordering::Acquire);
            if before % 2 == 1 {
                std::hint::spin_loop();
                continue;
            }
            let value = unsafe { std::ptr::read_volatile(self.value.get()) };
            fence(Ordering::Acquire);
            if self.sequence.load(Ordering::Relaxed) == before {
                return Some(value);
            }
        }
        None
    }
}

// Only the known common fields are accessed on v41. Keep unknown bytes opaque.
#[repr(C)]
pub struct PluginPrefix {
    pub pid: AtomicU32,
    pub game: AtomicU32,
    pub heartbeat: AtomicU64,
    pub adapter_luid_low: AtomicU32,
    pub adapter_luid_high: AtomicI32,
    pub screen_layout: AtomicU32,
}

#[repr(C)]
pub struct FrameInfo {
    pub pid: AtomicU32,
    pub heartbeat: AtomicU64,
    pub frame_generation: AtomicU32,
    pub frame_width: AtomicU32,
    pub frame_height: AtomicU32,
    pub frame_seq: AtomicU64,
}

#[repr(C)]
struct Bridge41 {
    magic: AtomicU32,
    version: AtomicU32,
    plugin: PluginPrefix,
    before_pointer: [u8; 0x5e4 - 8 - size_of::<PluginPrefix>()],
    pointer: PointerBlock,
    before_keys: [u8; 0x1218 - 0x5e4 - size_of::<PointerBlock>()],
    keybind_presses: [AtomicU32; 17],
    keybind_holds: [AtomicU32; 17],
    host: FrameInfo,
}

const _: () = {
    assert!(std::mem::offset_of!(Bridge41, pointer) == 0x5e4);
    assert!(std::mem::offset_of!(Bridge41, keybind_presses) == 0x1218);
    assert!(std::mem::offset_of!(Bridge41, host) == 0x12a0);
    assert!(std::mem::offset_of!(FrameInfo, frame_seq) == 32);
};

pub struct BridgeView<'a> {
    pub plugin: &'a PluginPrefix,
    pub host: &'a FrameInfo,
    pub pointer: &'a PointerBlock,
    pub truck: Option<&'a SeqLock<TruckInfo>>,
}

pub struct BridgeMapping {
    pub version: u32,
    handle: HANDLE,
    view: MEMORY_MAPPED_VIEW_ADDRESS,
}

unsafe impl Send for BridgeMapping {}
unsafe impl Sync for BridgeMapping {}

impl BridgeMapping {
    pub fn open() -> windows_core::Result<Self> {
        match Self::open_version(41) {
            Err(e) if e.code().0 == 0x80070002u32 as i32 => Self::open_version(BRIDGE_VERSION),
            result => result,
        }
    }

    fn open_version(version: u32) -> windows_core::Result<Self> {
        let size = if version == 41 {
            size_of::<Bridge41>()
        } else {
            size_of::<Bridge>()
        };
        unsafe {
            // The tablet bridge is a client: never create a blank mapping that can be
            // mistaken for the live WestPlay session. WestPlay owns this mapping.
            let handle = OpenFileMappingW(
                FILE_MAP_ALL_ACCESS.0,
                false,
                &HSTRING::from(format!("Local\\WestPlay.Bridge.v{version}")),
            )?;
            let view = MapViewOfFile(handle, FILE_MAP_ALL_ACCESS, 0, 0, size);
            if view.Value.is_null() {
                let error = windows_core::Error::from_thread();
                let _ = CloseHandle(handle);
                return Err(error);
            }
            let mapping = Self {
                handle,
                view,
                version,
            };
            if !mapping.matches() {
                drop(mapping);
                return Err(windows_core::Error::empty());
            }
            Ok(mapping)
        }
    }

    pub fn bridge(&self) -> BridgeView<'_> {
        // open_version mapped the full size of the selected layout and checked its header.
        unsafe {
            if self.version == 41 {
                let b = &*self.view.Value.cast::<Bridge41>();
                BridgeView {
                    plugin: &b.plugin,
                    host: &b.host,
                    pointer: &b.pointer,
                    truck: None,
                }
            } else {
                let b = &*self.view.Value.cast::<Bridge>();
                BridgeView {
                    plugin: &*std::ptr::addr_of!(b.plugin).cast::<PluginPrefix>(),
                    host: &*std::ptr::addr_of!(b.host).cast::<FrameInfo>(),
                    pointer: &b.plugin.pointer,
                    truck: Some(&b.plugin.truck),
                }
            }
        }
    }

    pub fn volume_step(&self, up: bool, hold: bool) {
        if !self.matches() {
            return;
        }
        let index = if up { 0 } else { 1 };
        // Only explicit track commands count as a hold.
        let counter = unsafe {
            if self.version == 41 {
                let b = &*self.view.Value.cast::<Bridge41>();
                if hold {
                    &b.keybind_holds[index]
                } else {
                    &b.keybind_presses[index]
                }
            } else {
                let p = &(*self.view.Value.cast::<Bridge>()).plugin;
                if hold {
                    &p.keybind_holds[index]
                } else {
                    &p.keybind_presses[index]
                }
            }
        };
        counter.fetch_add(1, Ordering::Release);
    }

    pub fn instruments(&self) -> Option<[u8; 40]> {
        if !self.matches() {
            return None;
        }
        // Only copy scalar words from v41. Do not interpret the full v29
        // Telemetry struct (notably its bool fields) in the newer mapping.
        let lock = if self.version == 41 {
            0x50
        } else {
            std::mem::offset_of!(Bridge, plugin) + std::mem::offset_of!(PluginBlock, telemetry)
        };
        let word = |offset: usize| unsafe {
            (*self
                .view
                .Value
                .cast::<u8>()
                .add(lock + offset)
                .cast::<AtomicU32>())
            .load(Ordering::Acquire)
        };
        for _ in 0..4 {
            let seq = word(0);
            if seq == 0 || seq & 1 != 0 {
                continue;
            }
            let mut bytes = [0; 40];
            // m/s, RPM, gear, litres, range km, route m, remaining s, limit m/s, game minutes
            for (i, off) in [36, 40, 48, 56, 60, 64, 68, 72, 76].into_iter().enumerate() {
                bytes[4 * i..4 * i + 4].copy_from_slice(&word(8 + off).to_be_bytes());
            }
            bytes[36..].copy_from_slice(&word(8 + 88).to_le_bytes());
            fence(Ordering::Acquire);
            if seq == word(0) {
                return Some(bytes);
            }
        }
        None
    }

    pub fn matches(&self) -> bool {
        let header = unsafe { &*self.view.Value.cast::<[AtomicU32; 2]>() };
        header[0].load(Ordering::Acquire) == BRIDGE_MAGIC
            && header[1].load(Ordering::Acquire) == self.version
    }
}

impl Drop for BridgeMapping {
    fn drop(&mut self) {
        unsafe {
            let _ = UnmapViewOfFile(self.view);
            let _ = CloseHandle(self.handle);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn layout_sizes_look_sane() {
        assert!(size_of::<Bridge>() > 0);
        assert_eq!(page_height(0), 793); // generic
        assert_eq!(page_height(1), 720); // daf-2021
        assert_eq!(page_height(7), 898); // tablet
        let p = page_place(8, "vehicle.setra516hd");
        assert!(p.left > 0 && p.width < SCREEN_WIDTH);
    }
}
