use crate::capture::RawFrame;
use std::io::{Read, Write};
use std::os::windows::process::CommandExt;
use std::process::{Child, Command, Stdio};
use std::sync::mpsc::{self, Receiver, SyncSender};
use std::time::Duration;

// FLV supplies explicit packet boundaries even when the map stops moving.
pub struct Encoder {
    child: Child,
    input: SyncSender<RawFrame>,
    output: Receiver<Vec<u8>>,
}
impl Drop for Encoder {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}
impl Encoder {
    pub fn start() -> std::io::Result<Self> {
        let mut child = Command::new("ffmpeg.exe")
            .creation_flags(0x08000000)
            .args([
                "-hide_banner",
                "-loglevel",
                "error",
                "-probesize",
                "32",
                "-analyzeduration",
                "1",
                "-filter_threads",
                "1",
                "-f",
                "rawvideo",
                "-pixel_format",
                "rgb24",
                "-video_size",
                "1280x720",
                "-framerate",
                "45",
                "-i",
                "pipe:0",
                "-an",
                "-pix_fmt",
                "yuv420p",
                "-c:v",
                "h264_nvenc",
                "-preset",
                "p3",
                "-tune",
                "ull",
                "-zerolatency",
                "1",
                "-delay",
                "0",
                "-bf",
                "0",
                "-g",
                "45",
                "-b:v",
                "7M",
                "-maxrate",
                "10M",
                "-bufsize",
                "512k",
                "-flush_packets",
                "1",
                "-flvflags",
                "no_duration_filesize",
                "-f",
                "flv",
                "pipe:1",
            ])
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .spawn()?;
        let mut sink = child.stdin.take().unwrap();
        let source = child.stdout.take().unwrap();
        let (input, rx) = mpsc::sync_channel::<RawFrame>(1);
        let (tx, output) = mpsc::sync_channel(1);
        std::thread::spawn(move || {
            for frame in rx {
                if sink.write_all(&frame.rgb).is_err() {
                    break;
                }
            }
        });
        std::thread::spawn(move || {
            let _ = read_video(source, tx);
        });
        Ok(Self {
            child,
            input,
            output,
        })
    }

    pub fn encode(&self, frame: RawFrame) -> Option<Vec<u8>> {
        if (frame.crop_width, frame.crop_height) != (1280, 720) {
            return None;
        }
        self.input.try_send(frame).ok()?;
        self.output.recv_timeout(Duration::from_millis(1800)).ok()
    }
}

fn read_video(mut source: impl Read, tx: SyncSender<Vec<u8>>) -> std::io::Result<()> {
    let mut header = [0; 13];
    source.read_exact(&mut header)?;
    if &header[..3] != b"FLV" {
        return Ok(());
    }
    let mut params = Vec::new();
    loop {
        let mut tag = [0; 11];
        source.read_exact(&mut tag)?;
        let size = u32::from_be_bytes([0, tag[1], tag[2], tag[3]]) as usize;
        if size > 4 * 1024 * 1024 {
            return Ok(());
        }
        let mut data = vec![0; size + 4];
        source.read_exact(&mut data)?;
        if tag[0] != 9 || size < 6 || data[0] & 15 != 7 {
            continue;
        }
        let mut body = &data[5..size];
        match data[1] {
            0 => {
                if body.len() < 7 || body[4] & 3 != 3 {
                    return Ok(());
                }
                params.clear();
                let count = body[5] & 31;
                body = &body[6..];
                for group in 0..2 {
                    let n = if group == 0 {
                        count
                    } else {
                        let mut b = [0];
                        body.read_exact(&mut b)?;
                        b[0]
                    };
                    for _ in 0..n {
                        let mut len = [0; 2];
                        body.read_exact(&mut len)?;
                        let n = u16::from_be_bytes(len) as usize;
                        if n > body.len() {
                            return Ok(());
                        }
                        params.extend_from_slice(&[0, 0, 0, 1]);
                        params.extend_from_slice(&body[..n]);
                        body = &body[n..];
                    }
                }
            }
            1 => {
                let mut frame = if data[0] >> 4 == 1 {
                    params.clone()
                } else {
                    Vec::new()
                };
                while !body.is_empty() {
                    let mut len = [0; 4];
                    body.read_exact(&mut len)?;
                    let n = u32::from_be_bytes(len) as usize;
                    if n > body.len() {
                        return Ok(());
                    }
                    frame.extend_from_slice(&[0, 0, 0, 1]);
                    frame.extend_from_slice(&body[..n]);
                    body = &body[n..];
                }
                if tx.send(frame).is_err() {
                    return Ok(());
                }
            }
            _ => return Ok(()),
        }
    }
}
