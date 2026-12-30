//! Read-only SCS SDK plugin v12, scs-telemetry-common.hpp zones 1–12.
use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};
use std::time::{Duration, Instant};
use windows::Win32::Foundation::CloseHandle;
use windows::Win32::System::Memory::{
    FILE_MAP_READ, MapViewOfFile, OpenFileMappingW, UnmapViewOfFile,
};
use windows_core::w;

struct Sample {
    time: u64,
    game: u32,
    values: [u32; 9],
    switches: [u8; 4],
    trip: serde_json::Value,
}

fn read() -> Option<Sample> {
    // Acquire a fresh view per dashboard tick so we never keep a stopped
    // game's mapping alive. All offsets below are within the first 4400 bytes.
    unsafe {
        let handle = OpenFileMappingW(FILE_MAP_READ.0, false, w!(r"Local\SCSTelemetry")).ok()?;
        let view = MapViewOfFile(handle, FILE_MAP_READ, 0, 0, 4400);
        let _ = CloseHandle(handle);
        if view.Value.is_null() {
            return None;
        }
        let base = view.Value.cast::<u8>();
        let byte = |n| base.add(n).read_volatile();
        let word = |n| (*base.add(n).cast::<AtomicU32>()).load(Ordering::Acquire);
        let clock = || (*base.add(8).cast::<AtomicU64>()).load(Ordering::Acquire);
        let mut result = None;
        if byte(0) == 1 && word(40) == 12 {
            for _ in 0..3 {
                let time = clock();
                // v12: only the listed scalars and 64-byte UTF-8 labels cross the network.
                let f = |n| f32::from_bits(word(n));
                let label = |slot| {
                    let raw: Vec<u8> = (0..64)
                        .map(|i| byte(2300usize + slot * 64usize + i))
                        .take_while(|b| *b != 0)
                        .collect();
                    String::from_utf8_lossy(&raw).into_owned()
                };
                let sample = Sample {
                    trip: serde_json::json!({
                        "now":word(64), "deadline":word(88), "planned":word(100),
                        "start":word(444), "end":word(448), "rest":word(500) as i32,
                        "capacity":f(704), "adCap":f(712), "mass":f(748),
                        "air":f(992), "avg":f(1004), "ad":f(1012),
                        "temp":f(1024), "volt":f(1028), "odo":f(1056),
                        "engine":f(1036), "gearbox":f(1040), "cabin":f(1044),
                        "chassis":f(1048), "wheels":f(1052), "damage":f(1468),
                        "brand":label(1usize), "model":label(3usize), "cargo":label(5usize),
                        "to":label(7usize), "toFirm":label(9usize),
                        "from":label(11usize), "fromFirm":label(13usize),
                        "job":byte(4300)==1, "delivered":byte(4303)==1,
                        "xp":word(640) as i32, "paid":(*base.add(4208).cast::<AtomicU64>()).load(Ordering::Acquire) as i64,
                        "finalDamage":f(1456), "km":f(1460)
                    }),
                    time,
                    game: word(52),
                    values: [948, 952, 508, 1000, 1008, 1060, 1064, 1068, 64].map(word),
                    switches: [1575, 1576, 1566, 1583].map(byte),
                };
                if clock() == time {
                    result = Some(sample);
                    break;
                }
            }
        }
        let _ = UnmapViewOfFile(view);
        result
    }
}

#[derive(Default)]
pub struct Instruments {
    last: Option<(u32, u64, Instant)>,
    active: bool,
    pub trip: Vec<u8>,
}

impl Instruments {
    pub fn merge(&mut self, game: u32, west: Option<[u8; 40]>) -> Option<[u8; 40]> {
        self.merge_sample(game, west, read())
    }

    fn merge_sample(
        &mut self,
        game: u32,
        west: Option<[u8; 40]>,
        sample: Option<Sample>,
    ) -> Option<[u8; 40]> {
        self.trip.clear();
        let Some(s) = sample.filter(|s| s.game == game && s.time != 0) else {
            self.last = None;
            self.active = false;
            return west;
        };
        match self.last {
            Some((id, t, seen)) if id == game && t == s.time => {
                if !self.active || seen.elapsed() > Duration::from_secs(2) {
                    self.active = false;
                    return west;
                }
            }
            previous => {
                self.last = Some((game, s.time, Instant::now()));
                // Wait for a moving SCS clock without blanking valid WestPlay gauges.
                if !matches!(previous, Some((id,t,_)) if id == game && t < s.time) {
                    self.active = false;
                    return west;
                }
            }
        }
        let rpm = f32::from_bits(s.values[1]);
        let fuel = f32::from_bits(s.values[3]);
        let range = f32::from_bits(s.values[4]);
        if !f32::from_bits(s.values[0]).is_finite()
            || !(0.0..15000.0).contains(&rpm)
            || !(0.0..100000.0).contains(&fuel)
            || !(0.0..1000000.0).contains(&range)
        {
            return west;
        }
        let mut data = west.unwrap_or([0; 40]);
        for (i, value) in s.values.into_iter().enumerate() {
            // Keep WestPlay navigation and clock when available.
            if i >= 5 && west.is_some() {
                break;
            }
            data[i * 4..i * 4 + 4].copy_from_slice(&value.to_be_bytes());
        }
        data[36..].copy_from_slice(&s.switches);
        if !self.active {
            println!("[Gösterge] SCS v12: {rpm:.0} dev/dk | {fuel:.1} L | {range:.0} km");
        }
        if serde_json::to_writer(&mut self.trip, &s.trip).is_err() {
            self.trip.clear();
        }
        self.active = true;
        Some(data)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample(time: u64) -> Sample {
        Sample {
            time,
            game: 1,
            values: [0, 1450f32.to_bits(), 0, 200f32.to_bits(), 0, 0, 0, 0, 0],
            switches: [0; 4],
            trip: serde_json::json!({"to":"İzmir"}),
        }
    }

    #[test]
    fn preserve_westplay_until_scs_clock_advances() {
        let mut panel = Instruments::default();
        let west = [42; 40];
        for _ in 0..2 {
            assert_eq!(
                panel.merge_sample(1, Some(west), Some(sample(1))),
                Some(west)
            );
            assert!(panel.trip.is_empty());
        }
        let merged = panel.merge_sample(1, Some(west), Some(sample(2))).unwrap();
        assert_eq!(&merged[4..8], &1450f32.to_be_bytes());
        assert_eq!(&merged[20..36], &west[20..36]);
        assert_eq!(
            serde_json::from_slice::<serde_json::Value>(&panel.trip).unwrap()["to"],
            "İzmir"
        );
        assert_eq!(panel.merge_sample(1, Some(west), None), Some(west));
        assert!(panel.trip.is_empty());
        assert_eq!(
            panel.merge_sample(1, Some(west), Some(sample(3))),
            Some(west)
        );
    }

    #[test]
    fn require_fresh_clock_after_game_change_or_restart() {
        let mut panel = Instruments::default();
        let west = Some([42; 40]);
        panel.merge_sample(1, west, Some(sample(10)));
        assert_ne!(panel.merge_sample(1, west, Some(sample(11))), west);
        let mut ats = sample(12);
        ats.game = 2;
        assert_eq!(panel.merge_sample(2, west, Some(ats)), west);
        assert!(panel.trip.is_empty());
        let mut restarted = sample(1);
        restarted.game = 2;
        assert_eq!(panel.merge_sample(2, west, Some(restarted)), west);
    }

    #[test]
    fn invalid_speed_does_not_overwrite_westplay() {
        let mut panel = Instruments::default();
        let west = Some([42; 40]);
        panel.merge_sample(1, west, Some(sample(1)));
        let mut bad = sample(2);
        bad.values[0] = f32::NAN.to_bits();
        assert_eq!(panel.merge_sample(1, west, Some(bad)), west);
        assert!(panel.trip.is_empty());
    }

    #[test]
    fn ignore_wrong_game_and_invalid_fuel() {
        let mut panel = Instruments::default();
        assert_eq!(panel.merge_sample(2, None, Some(sample(1))), None);
        assert_eq!(panel.merge_sample(1, None, Some(sample(2))), None);
        let mut invalid = sample(3);
        invalid.values[3] = f32::NAN.to_bits();
        assert_eq!(panel.merge_sample(1, None, Some(invalid)), None);
        assert!(panel.trip.is_empty());
    }
}
