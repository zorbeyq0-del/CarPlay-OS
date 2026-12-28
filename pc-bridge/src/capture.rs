//! Reads WestPlay's live D3D11 shared frame texture without modifying WestPlay.

use std::sync::atomic::Ordering;

use windows::Win32::Foundation::{HMODULE, LUID};
use windows::Win32::Graphics::Direct3D::D3D_DRIVER_TYPE_UNKNOWN;
use windows::Win32::Graphics::Direct3D11::{
    D3D11_CPU_ACCESS_READ, D3D11_CREATE_DEVICE_BGRA_SUPPORT, D3D11_MAP_READ,
    D3D11_MAPPED_SUBRESOURCE, D3D11_SDK_VERSION, D3D11_TEXTURE2D_DESC, D3D11_USAGE_STAGING,
    D3D11CreateDevice, ID3D11Device, ID3D11Device1, ID3D11DeviceContext, ID3D11Texture2D,
};
use windows::Win32::Graphics::Dxgi::Common::{DXGI_FORMAT_B8G8R8A8_UNORM, DXGI_SAMPLE_DESC};
use windows::Win32::Graphics::Dxgi::{
    CreateDXGIFactory1, DXGI_SHARED_RESOURCE_READ, IDXGIAdapter, IDXGIFactory4, IDXGIKeyedMutex,
};
use windows_core::{HSTRING, Interface};

use crate::westplay_abi::{
    BridgeMapping, FRAME_KEY, PagePlace, SCREEN_HEIGHT, SCREEN_WIDTH, frame_texture_name,
    page_place,
};

#[derive(Clone)]
pub struct RawFrame {
    pub rgb: Vec<u8>,
    pub crop_width: u32,
    pub crop_height: u32,
    pub page_width: u32,
    pub page_height: u32,
}

impl RawFrame {
    pub fn enhance(&mut self, scratch: &mut Vec<u8>) {
        let w = self.crop_width as usize;
        let h = self.crop_height as usize;
        if w < 3 || h < 3 {
            return;
        }
        scratch.resize(w * h, 0);
        for (y, p) in scratch.iter_mut().zip(self.rgb.chunks_exact(3)) {
            *y = ((p[0] as u16 + 2 * p[1] as u16 + p[2] as u16) / 4) as u8;
        }
        for row in 1..h - 1 {
            for i in row * w + 1..(row + 1) * w - 1 {
                let edge = 4 * scratch[i] as i16
                    - scratch[i - 1] as i16
                    - scratch[i + 1] as i16
                    - scratch[i - w] as i16
                    - scratch[i + w] as i16;
                let boost = (edge / 7).clamp(-17, 17);
                if boost != 0 {
                    for c in &mut self.rgb[i * 3..i * 3 + 3] {
                        *c = (*c as i16 + boost).clamp(0, 255) as u8;
                    }
                }
            }
        }
    }
}

pub struct FrameReader {
    luid: Option<(u32, i32)>,
    device: Option<ID3D11Device>,
    context: Option<ID3D11DeviceContext>,
    generation: u32,
    shared: Option<(ID3D11Texture2D, IDXGIKeyedMutex)>,
    staging: Option<ID3D11Texture2D>,
    width: u32,
    height: u32,
    last_seq: u64,
    last_place: PagePlace,
}

impl FrameReader {
    pub fn new() -> Self {
        Self {
            luid: None,
            device: None,
            context: None,
            generation: 0,
            shared: None,
            staging: None,
            width: SCREEN_WIDTH,
            height: SCREEN_HEIGHT,
            last_seq: 0,
            last_place: PagePlace::default(),
        }
    }

    pub fn last_place(&self) -> PagePlace {
        self.last_place
    }

    pub fn reset(&mut self) {
        self.generation = 0;
        self.shared = None;
        self.staging = None;
        self.last_seq = 0;
    }

    fn ensure_device(&mut self, wanted_luid: Option<(u32, i32)>) -> windows_core::Result<()> {
        if self.device.is_some() && self.luid == wanted_luid {
            return Ok(());
        }
        self.reset();
        self.device = None;
        self.context = None;
        self.luid = wanted_luid;

        unsafe {
            let factory: IDXGIFactory4 = CreateDXGIFactory1()?;
            let adapter: IDXGIAdapter = match wanted_luid {
                Some((low, high)) => factory
                    .EnumAdapterByLuid(LUID {
                        LowPart: low,
                        HighPart: high,
                    })
                    .or_else(|_| factory.EnumAdapters(0))?,
                None => factory.EnumAdapters(0)?,
            };

            let mut device = None;
            let mut context = None;
            D3D11CreateDevice(
                &adapter,
                D3D_DRIVER_TYPE_UNKNOWN,
                HMODULE::default(),
                D3D11_CREATE_DEVICE_BGRA_SUPPORT,
                None,
                D3D11_SDK_VERSION,
                Some(&mut device),
                None,
                Some(&mut context),
            )?;
            self.device = device;
            self.context = context;
        }
        Ok(())
    }

    fn open_shared(&mut self, generation: u32) -> windows_core::Result<()> {
        self.shared = None;
        self.staging = None;
        self.generation = generation;
        self.last_seq = 0;

        let device = self
            .device
            .as_ref()
            .ok_or_else(windows_core::Error::empty)?;

        unsafe {
            let device1: ID3D11Device1 = device.cast()?;
            let name = HSTRING::from(frame_texture_name(generation));
            let shared: ID3D11Texture2D =
                device1.OpenSharedResourceByName(&name, DXGI_SHARED_RESOURCE_READ.0)?;
            let mutex: IDXGIKeyedMutex = shared.cast()?;
            let mut desc = D3D11_TEXTURE2D_DESC::default();
            shared.GetDesc(&mut desc);
            if desc.Format != DXGI_FORMAT_B8G8R8A8_UNORM {
                return Err(windows_core::Error::empty());
            }

            let staging_desc = D3D11_TEXTURE2D_DESC {
                Width: desc.Width,
                Height: desc.Height,
                MipLevels: 1,
                ArraySize: 1,
                Format: desc.Format,
                SampleDesc: DXGI_SAMPLE_DESC {
                    Count: 1,
                    Quality: 0,
                },
                Usage: D3D11_USAGE_STAGING,
                BindFlags: 0,
                CPUAccessFlags: D3D11_CPU_ACCESS_READ.0 as u32,
                MiscFlags: 0,
            };
            let mut staging = None;
            device.CreateTexture2D(&staging_desc, None, Some(&mut staging))?;
            self.width = desc.Width;
            self.height = desc.Height;
            self.shared = Some((shared, mutex));
            self.staging = staging;
        }
        Ok(())
    }

    /// Reads the newest frame if `frame_seq` changed. Non-blocking on the DXGI keyed mutex
    /// (timeout = 0) so WestPlay and the game never stall.
    pub fn poll(
        &mut self,
        mapping: &BridgeMapping,
        force: bool,
        rgb_buf: &mut Vec<u8>,
    ) -> Option<RawFrame> {
        let bridge = mapping.bridge();
        let generation = bridge.host.frame_generation.load(Ordering::Acquire);
        if generation == 0 {
            self.reset();
            return None;
        }

        let seq = bridge.host.frame_seq.load(Ordering::Acquire);
        if !force && seq == self.last_seq && self.shared.is_some() && generation == self.generation
        {
            return None;
        }

        let plugin_pid = bridge.plugin.pid.load(Ordering::Acquire);
        let wanted_luid = if plugin_pid != 0 {
            let low = bridge.plugin.adapter_luid_low.load(Ordering::Acquire);
            let high = bridge.plugin.adapter_luid_high.load(Ordering::Acquire);
            if low != 0 || high != 0 {
                Some((low, high))
            } else {
                None
            }
        } else {
            None
        };

        if self.ensure_device(wanted_luid).is_err() {
            return None;
        }
        if generation != self.generation || self.shared.is_none() {
            if self.open_shared(generation).is_err() {
                // Retry on the next adapter (default) if plugin LUID didn't match WestPlay's GPU
                if wanted_luid.is_some() && self.ensure_device(None).is_ok() {
                    if self.open_shared(generation).is_err() {
                        return None;
                    }
                } else {
                    return None;
                }
            }
        }

        let (shared, mutex) = self.shared.as_ref()?;
        let staging = self.staging.as_ref()?;
        let context = self.context.as_ref()?;

        let place = current_page_place(mapping, self.width, self.height);
        self.last_place = place;

        // Copy under keyed mutex with zero timeout
        let hr = unsafe { (Interface::vtable(mutex).AcquireSync)(mutex.as_raw(), FRAME_KEY, 0) };
        if hr.0 == 0x80 {
            // WAIT_ABANDONED: texture invalidated, rebuild next tick
            self.reset();
            return None;
        }
        if hr.0 != 0 {
            // WAIT_TIMEOUT / busy: skip and retry next tick
            return None;
        }

        unsafe {
            context.CopyResource(staging, shared);
            let _ = mutex.ReleaseSync(FRAME_KEY);
        }

        let crop_left = place.left.min(self.width.saturating_sub(1));
        let crop_top = place.top.min(self.height.saturating_sub(1));
        let crop_w = place.width.max(1).min(self.width.saturating_sub(crop_left));
        let crop_h = place.rows.max(1).min(self.height.saturating_sub(crop_top));

        let mut mapped = D3D11_MAPPED_SUBRESOURCE::default();
        let map_res = unsafe { context.Map(staging, 0, D3D11_MAP_READ, 0, Some(&mut mapped)) };
        if map_res.is_err() {
            return None;
        }

        let needed = (crop_w as usize) * (crop_h as usize) * 3;
        rgb_buf.clear();
        rgb_buf.resize(needed, 0);

        unsafe {
            let src_base = mapped.pData as *const u8;
            let row_pitch = mapped.RowPitch as usize;
            let mut dst = rgb_buf.as_mut_ptr();
            for y in 0..crop_h as usize {
                let mut src =
                    src_base.add((crop_top as usize + y) * row_pitch + (crop_left as usize) * 4);
                for _x in 0..crop_w as usize {
                    // BGRA -> RGB
                    *dst = *src.add(2);
                    *dst.add(1) = *src.add(1);
                    *dst.add(2) = *src;
                    src = src.add(4);
                    dst = dst.add(3);
                }
            }
            context.Unmap(staging, 0);
        }

        self.last_seq = seq;

        // Swap out rgb_buf into returned RawFrame and reuse caller's previous allocation if desired.
        let out = std::mem::take(rgb_buf);
        Some(RawFrame {
            rgb: out,
            crop_width: crop_w,
            crop_height: crop_h,
            page_width: place.width.max(1),
            page_height: place.height.max(1),
        })
    }
}

fn current_page_place(mapping: &BridgeMapping, tex_w: u32, tex_h: u32) -> PagePlace {
    let bridge = mapping.bridge();
    let raw_layout = bridge.plugin.screen_layout.load(Ordering::Acquire);
    if raw_layout == 0 {
        return PagePlace {
            left: 0,
            top: 0,
            width: tex_w,
            rows: tex_h,
            height: tex_h,
        };
    }
    let idx = (raw_layout - 1) as usize;
    let truck_id = bridge
        .truck
        .and_then(|truck| truck.read())
        .map(|t| t.id.as_str().to_owned())
        .unwrap_or_default();
    page_place(idx, &truck_id)
}
