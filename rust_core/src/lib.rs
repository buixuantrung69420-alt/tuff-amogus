use core::ffi::c_void;
use std::sync::{Mutex, OnceLock};

use jni::objects::{JClass, JObject};
use jni::sys::{jboolean, jfloat, jint, jintArray, jlong, jobject, JNIEnv, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv as SafeJNIEnv;

#[repr(C)]
#[derive(Clone, Copy, Default)]
struct AndroidBitmapInfo {
    width: u32,
    height: u32,
    stride: u32,
    format: i32,
    flags: u32,
}

const ANDROID_BITMAP_RESULT_SUCCESS: i32 = 0;
const ANDROID_BITMAP_FORMAT_RGBA_8888: i32 = 1;

#[cfg(target_os = "android")]
#[link(name = "jnigraphics")]
extern "C" {
    fn AndroidBitmap_getInfo(
        env: *mut JNIEnv,
        jbitmap: jobject,
        info: *mut AndroidBitmapInfo,
    ) -> i32;
    fn AndroidBitmap_lockPixels(
        env: *mut JNIEnv,
        jbitmap: jobject,
        addr_ptr: *mut *mut c_void,
    ) -> i32;
    fn AndroidBitmap_unlockPixels(env: *mut JNIEnv, jbitmap: jobject) -> i32;
}

/// Fast deterministic PRNG (SplitMix64 / Xorshift) so Rust needs zero heavy RNG crates.
#[derive(Clone, Copy)]
struct Rng(u64);

impl Rng {
    fn new(seed: u64) -> Self {
        Self(seed.wrapping_add(0x9E37_79B9_7F4A_7C15))
    }

    #[inline]
    fn next_u64(&mut self) -> u64 {
        let mut z = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        self.0 = z;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    #[inline]
    fn next_f32(&mut self) -> f32 {
        ((self.next_u64() >> 40) as u32) as f32 / (1u32 << 24) as f32
    }

    #[inline]
    fn range_f32(&mut self, min: f32, max: f32) -> f32 {
        min + (max - min) * self.next_f32()
    }

    #[inline]
    fn range_i32(&mut self, min: i32, max_inclusive: i32) -> i32 {
        if max_inclusive <= min {
            return min;
        }
        let span = (max_inclusive - min + 1) as u64;
        min + (self.next_u64() % span) as i32
    }
}

#[derive(Clone, Copy)]
struct ScreenLine {
    pos_norm: f32,       // 0.0..1.0 across width (if vertical) or height (if horizontal)
    horizontal: bool,    // false = vertical OLED column, true = horizontal gate line
    r: u8,
    g: u8,
    b: u8,
    core_white: u8,      // 0..255 bright hot center boost
    thickness: i32,      // 1..10 px (in native buffer coords)
    start_norm: f32,     // 0.0..1.0 start segment
    end_norm: f32,       // 0.0..1.0 end segment
    gap_start: f32,      // optional mid-line dead segment
    gap_end: f32,
    flicker_phase: f32,
    flicker_freq: f32,
    spawn_delay_sec: f32, // for progressive line spreading
    pentile_fringe: i8,   // -1, 0, 1 for 1px Diamond-Pentile subpixel edge on white lines
    is_unstable_companion: bool,
}

#[derive(Clone, Copy)]
struct InkBlot {
    cx_norm: f32,
    cy_norm: f32,
    base_radius_norm: f32, // relative to min(width, height)
    harmonics: [f32; 10],  // multi-octave lobes + pixel-matrix jaggedness
    phases: [f32; 10],     // harmonic phase offsets
    satellites: [(f32, f32, f32); 6], // (dx_factor, dy_factor, r_factor) coalescing sub-pools
    speckles: [(f32, f32, i32); 14],  // (cos*dist, sin*dist, size_px) dead-cell micro-speckles
    spawn_delay_sec: f32,
}

#[derive(Clone, Copy)]
struct DeadPixel {
    x_norm: f32,
    y_norm: f32,
    r: u8,
    g: u8,
    b: u8,
    size: i32,
}

#[derive(Clone, Copy)]
struct CrackRay {
    angle: f32,
    length_norm: f32,
    kink_t: f32,
    kink_angle: f32,
    branch_angle: f32,
    branch_len: f32,
}

#[derive(Clone)]
struct CrackOrigin {
    cx_norm: f32,
    cy_norm: f32,
    rays: Vec<CrackRay>,
    ring_radii: [f32; 3],
}

#[derive(Clone)]
struct ManualInkStroke {
    points: Vec<(f32, f32, f32)>, // (norm_x, norm_y, radius_norm)
    seed: u64,
}

#[derive(Clone, Copy)]
enum ManualActionKind {
    Ink,
    InkStroke,
    Line,
    Crack,
}

#[derive(Clone, Copy, PartialEq, Eq)]
struct SimConfig {
    seed: i32,
    line_count: i32,
    line_thickness: i32,
    color_mode: i32,
    orientation_mode: i32,
    flicker_intensity: i32,
    flex_cable_ribbon: bool,
    flex_ribbon_pos_permille: i32,
    broken_lines: bool,
    progressive_spread: bool,
    oled_tint_mode: i32,
    ink_count: i32,
    ink_size_permille: i32,
    ink_spread_speed: i32,
    dead_pixel_count: i32,
    crack_count: i32,
    ghost_touch_visual: bool,
}

impl Default for SimConfig {
    fn default() -> Self {
        Self {
            seed: 42069,
            line_count: 3,
            line_thickness: 2,
            color_mode: 2, // Green + Pink OLED classic
            orientation_mode: 0,
            flicker_intensity: 18,
            flex_cable_ribbon: false,
            flex_ribbon_pos_permille: 740,
            broken_lines: false,
            progressive_spread: false,
            oled_tint_mode: 0,
            ink_count: 2,
            ink_size_permille: 125,
            ink_spread_speed: 25,
            dead_pixel_count: 0,
            crack_count: 0,
            ghost_touch_visual: false,
        }
    }
}

struct SimEngine {
    cfg: SimConfig,
    proc_lines: Vec<ScreenLine>,
    proc_inks: Vec<InkBlot>,
    proc_dead_pixels: Vec<DeadPixel>,
    proc_cracks: Vec<CrackOrigin>,
    ribbon_cols: Vec<(f32, u8, u8, u8, f32)>, // (offset_norm_within_band, r, g, b, phase)

    manual_lines: Vec<ScreenLine>,
    manual_inks: Vec<InkBlot>,
    manual_strokes: Vec<ManualInkStroke>,
    manual_cracks: Vec<CrackOrigin>,
    manual_history: Vec<ManualActionKind>,
    manual_rng_counter: u64,

    start_offset_ms: i64,
    needs_timer_anchor: bool,
    corner_tap_times: Vec<i64>,
}

impl SimEngine {
    fn new() -> Self {
        let mut engine = Self {
            cfg: SimConfig::default(),
            proc_lines: Vec::new(),
            proc_inks: Vec::new(),
            proc_dead_pixels: Vec::new(),
            proc_cracks: Vec::new(),
            ribbon_cols: Vec::new(),
            manual_lines: Vec::new(),
            manual_inks: Vec::new(),
            manual_strokes: Vec::new(),
            manual_cracks: Vec::new(),
            manual_history: Vec::new(),
            manual_rng_counter: 1337,
            start_offset_ms: 0,
            needs_timer_anchor: true,
            corner_tap_times: Vec::with_capacity(8),
        };
        engine.regenerate_procedural();
        engine
    }

    fn pick_color(rng: &mut Rng, color_mode: i32) -> (u8, u8, u8, u8) {
        match color_mode {
            0 => (0, 255, 10, 135),  // Pure OLED Green subpixel
            1 => (255, 0, 190, 125), // Pure AMOLED Magenta subpixel
            2 => {
                // Classic Xiaomi/Samsung Green + Magenta + rare overdriven White-Green
                let roll = rng.next_f32();
                if roll < 0.54 {
                    (0, 255, 10, 135)
                } else if roll < 0.92 {
                    (255, 0, 190, 125)
                } else {
                    (195, 255, 205, 255)
                }
            }
            3 => (255, 255, 255, 255), // Pure Bright White (Pentile fringe added per-line)
            4 => {
                // Crisp pure subpixel shorts
                match rng.range_i32(0, 5) {
                    0 => (0, 255, 8, 135),
                    1 => (255, 0, 185, 125),
                    2 => (0, 235, 255, 135),
                    3 => (255, 235, 0, 130),
                    4 => (255, 16, 0, 115),
                    _ => (255, 255, 255, 255),
                }
            }
            _ => (0, 0, 0, 0), // Pure dead black trace
        }
    }

    fn make_ink_blot(rng: &mut Rng, cx: f32, cy: f32, radius_norm: f32, delay: f32) -> InkBlot {
        let mut harmonics = [0.0f32; 10];
        let mut phases = [0.0f32; 10];
        // Broad puddle lobes + creeping fingers + high-frequency OLED cell jaggedness
        let amps = [0.16, 0.13, 0.10, 0.08, 0.055, 0.042, 0.032, 0.022, 0.015, 0.011];
        for i in 0..10 {
            harmonics[i] = rng.range_f32(amps[i] * 0.45, amps[i] * 1.25);
            phases[i] = rng.range_f32(0.0, core::f32::consts::TAU);
        }
        let mut satellites = [(0.0f32, 0.0f32, 0.0f32); 6];
        for sat in &mut satellites {
            let ang = rng.range_f32(0.0, core::f32::consts::TAU);
            let dist = rng.range_f32(0.62, 1.04);
            let sr = rng.range_f32(0.14, 0.36);
            *sat = (ang.cos() * dist, ang.sin() * dist, sr);
        }
        let mut speckles = [(0.0f32, 0.0f32, 1i32); 14];
        for sp in &mut speckles {
            let ang = rng.range_f32(0.0, core::f32::consts::TAU);
            let dist = rng.range_f32(0.96, 1.16);
            let sz = rng.range_i32(1, 3);
            *sp = (ang.cos() * dist, ang.sin() * dist, sz);
        }
        InkBlot {
            cx_norm: cx,
            cy_norm: cy,
            base_radius_norm: radius_norm.clamp(0.015, 0.48),
            harmonics,
            phases,
            satellites,
            speckles,
            spawn_delay_sec: delay,
        }
    }

    fn make_crack_origin(rng: &mut Rng, cx: f32, cy: f32) -> CrackOrigin {
        let ray_count = rng.range_i32(7, 13) as usize;
        let mut rays = Vec::with_capacity(ray_count);
        for i in 0..ray_count {
            let base_ang =
                (i as f32 / ray_count as f32) * core::f32::consts::TAU + rng.range_f32(-0.22, 0.22);
            let len = rng.range_f32(0.14, 0.52);
            let kink_t = rng.range_f32(0.28, 0.65);
            let kink_angle = base_ang + rng.range_f32(-0.26, 0.26);
            let branch_angle = kink_angle + if rng.next_f32() < 0.5 { 0.48 } else { -0.48 };
            let branch_len = len * rng.range_f32(0.25, 0.55);
            rays.push(CrackRay {
                angle: base_ang,
                length_norm: len,
                kink_t,
                kink_angle,
                branch_angle,
                branch_len,
            });
        }
        CrackOrigin {
            cx_norm: cx,
            cy_norm: cy,
            rays,
            ring_radii: [
                rng.range_f32(0.025, 0.045),
                rng.range_f32(0.06, 0.095),
                rng.range_f32(0.11, 0.16),
            ],
        }
    }

    fn regenerate_procedural(&mut self) {
        let mut rng = Rng::new(self.cfg.seed as u64);

        // 1. Cracks first (so broken lines or ink can anchor near cracks if present)
        self.proc_cracks.clear();
        let crack_n = self.cfg.crack_count.clamp(0, 10) as usize;
        for _ in 0..crack_n {
            let cx = rng.range_f32(0.08, 0.92);
            let cy = rng.range_f32(0.10, 0.90);
            self.proc_cracks.push(Self::make_crack_origin(&mut rng, cx, cy));
        }

        // 2. Ink bleed blots
        self.proc_inks.clear();
        let ink_n = self.cfg.ink_count.clamp(0, 30) as usize;
        let base_r = (self.cfg.ink_size_permille.clamp(15, 420) as f32) / 1000.0;
        for i in 0..ink_n {
            // Bias first ink blots near edges/corners or crack origins like real drops!
            let (cx, cy) = if i < self.proc_cracks.len() {
                (self.proc_cracks[i].cx_norm, self.proc_cracks[i].cy_norm)
            } else if rng.next_f32() < 0.65 {
                let edge = rng.range_i32(0, 3);
                match edge {
                    0 => (rng.range_f32(0.02, 0.14), rng.range_f32(0.08, 0.92)),
                    1 => (rng.range_f32(0.86, 0.98), rng.range_f32(0.08, 0.92)),
                    2 => (rng.range_f32(0.10, 0.90), rng.range_f32(0.03, 0.15)),
                    _ => (rng.range_f32(0.10, 0.90), rng.range_f32(0.85, 0.98)),
                }
            } else {
                (rng.range_f32(0.12, 0.88), rng.range_f32(0.12, 0.88))
            };
            let r_scale = rng.range_f32(0.65, 1.35);
            let delay = if self.cfg.progressive_spread && i > 0 {
                (i as f32) * 3.5
            } else {
                0.0
            };
            self.proc_inks
                .push(Self::make_ink_blot(&mut rng, cx, cy, base_r * r_scale, delay));
        }

        // 3. Screen lines (impact-anchored + tight hardware COF micro-clusters)
        self.proc_lines.clear();
        let line_n = self.cfg.line_count.clamp(0, 90) as usize;
        let base_thick = self.cfg.line_thickness.clamp(1, 10);
        let mut prev_pos = rng.range_f32(0.14, 0.86);

        for i in 0..line_n {
            let horizontal = match self.cfg.orientation_mode {
                1 => true,
                2 => rng.next_f32() < 0.35,
                _ => false,
            };

            let mut is_unstable_companion = false;
            let pos_norm = if i == 0 && !self.proc_inks.is_empty() {
                // Shoot first shorted trace straight through the primary crushed ink spot
                let anchor = if horizontal {
                    self.proc_inks[0].cy_norm
                } else {
                    self.proc_inks[0].cx_norm
                };
                let p = (anchor + rng.range_f32(-0.006, 0.006)).clamp(0.02, 0.98);
                prev_pos = p;
                p
            } else if i > 0 && rng.next_f32() < 0.60 {
                // Tight COF micro-cluster: 2px..8px apart on 1440p
                let sign = if rng.next_f32() < 0.5 { -1.0 } else { 1.0 };
                let step = rng.range_f32(0.0014, 0.0055);
                is_unstable_companion = true;
                (prev_pos + sign * step).clamp(0.02, 0.98)
            } else {
                let p = rng.range_f32(0.04, 0.96);
                prev_pos = p;
                p
            };

            let (r, g, b, core_white) = Self::pick_color(&mut rng, self.cfg.color_mode);
            let thickness = if is_unstable_companion {
                1
            } else if base_thick <= 1 {
                1
            } else {
                rng.range_i32(1, base_thick)
            };

            let pentile_fringe: i8 = if r == 255 && g == 255 && b == 255 {
                if rng.next_f32() < 0.5 { -1 } else { 1 }
            } else {
                0
            };

            let (start_norm, end_norm, gap_start, gap_end) =
                if self.cfg.broken_lines && rng.next_f32() < 0.65 {
                    let mode = rng.range_i32(0, 2);
                    if mode == 0 {
                        (rng.range_f32(0.18, 0.55), 1.0, 2.0, 2.0)
                    } else if mode == 1 {
                        (0.0, rng.range_f32(0.45, 0.85), 2.0, 2.0)
                    } else {
                        let gs = rng.range_f32(0.25, 0.65);
                        (0.0, 1.0, gs, (gs + rng.range_f32(0.05, 0.18)).min(0.95))
                    }
                } else {
                    (0.0, 1.0, 2.0, 2.0)
                };

            let spawn_delay_sec = if self.cfg.progressive_spread && i > 0 {
                (i as f32) * 1.8
            } else {
                0.0
            };

            self.proc_lines.push(ScreenLine {
                pos_norm,
                horizontal,
                r,
                g,
                b,
                core_white,
                thickness,
                start_norm,
                end_norm,
                gap_start,
                gap_end,
                flicker_phase: rng.range_f32(0.0, 6.28),
                flicker_freq: rng.range_f32(45.0, 95.0),
                spawn_delay_sec,
                pentile_fringe,
                is_unstable_companion: is_unstable_companion && thickness == 1,
            });
        }

        // 4. Flex Cable / COF Ribbon Band (56 crisp 1px native columns incl. 20% dead black traces)
        self.ribbon_cols.clear();
        if self.cfg.flex_cable_ribbon {
            let count = 56usize;
            for i in 0..count {
                let t = i as f32 / count as f32;
                let jitter = rng.range_f32(-0.008, 0.008);
                let (r, g, b) = if rng.next_f32() < 0.20 {
                    (0, 0, 0) // Dead black shorted trace column
                } else {
                    let (cr, cg, cb, _) = Self::pick_color(&mut rng, 4);
                    (cr, cg, cb)
                };
                self.ribbon_cols.push((
                    (t + jitter).clamp(0.0, 1.0),
                    r,
                    g,
                    b,
                    rng.range_f32(0.0, 6.28),
                ));
            }
        }

        // 5. Dead & Stuck Subpixels
        self.proc_dead_pixels.clear();
        let dp_n = self.cfg.dead_pixel_count.clamp(0, 400) as usize;
        for _ in 0..dp_n {
            let kind = rng.range_i32(0, 4);
            let (r, g, b) = match kind {
                0 => (255, 20, 20),
                1 => (20, 255, 60),
                2 => (30, 120, 255),
                _ => (4, 4, 6),
            };
            self.proc_dead_pixels.push(DeadPixel {
                x_norm: rng.range_f32(0.02, 0.98),
                y_norm: rng.range_f32(0.02, 0.98),
                r,
                g,
                b,
                size: if rng.next_f32() < 0.72 { 1 } else { 2 },
            });
        }
    }
}

static ENGINE: OnceLock<Mutex<SimEngine>> = OnceLock::new();

fn engine() -> &'static Mutex<SimEngine> {
    ENGINE.get_or_init(|| Mutex::new(SimEngine::new()))
}

#[inline(always)]
fn pack_premul(r: u8, g: u8, b: u8, a: u8) -> u32 {
    let a32 = a as u32;
    let rp = ((r as u32 * a32 + 127) / 255) & 0xFF;
    let gp = ((g as u32 * a32 + 127) / 255) & 0xFF;
    let bp = ((b as u32 * a32 + 127) / 255) & 0xFF;
    (a32 << 24) | (bp << 16) | (gp << 8) | rp
}

#[inline(always)]
fn blend_premul(dst: u32, src_premul: u32) -> u32 {
    let sa = (src_premul >> 24) & 0xFF;
    if sa == 255 {
        return src_premul;
    }
    if sa == 0 {
        return dst;
    }
    let inv = 255 - sa;
    let dr = dst & 0xFF;
    let dg = (dst >> 8) & 0xFF;
    let db = (dst >> 16) & 0xFF;
    let da = (dst >> 24) & 0xFF;

    let sr = src_premul & 0xFF;
    let sg = (src_premul >> 8) & 0xFF;
    let sb = (src_premul >> 16) & 0xFF;

    let or = (sr + (dr * inv + 127) / 255).min(255);
    let og = (sg + (dg * inv + 127) / 255).min(255);
    let ob = (sb + (db * inv + 127) / 255).min(255);
    let oa = (sa + (da * inv + 127) / 255).min(255);

    (oa << 24) | (ob << 16) | (og << 8) | or
}

#[inline(always)]
fn draw_pixel(buf: &mut [u32], stride_px: usize, w: i32, h: i32, x: i32, y: i32, src_premul: u32) {
    if x >= 0 && x < w && y >= 0 && y < h {
        let idx = (y as usize) * stride_px + (x as usize);
        buf[idx] = blend_premul(buf[idx], src_premul);
    }
}

fn draw_line_seg(
    buf: &mut [u32],
    stride_px: usize,
    w: i32,
    h: i32,
    mut x0: i32,
    mut y0: i32,
    x1: i32,
    y1: i32,
    color_premul: u32,
) {
    let dx = (x1 - x0).abs();
    let sx = if x0 < x1 { 1 } else { -1 };
    let dy = -(y1 - y0).abs();
    let sy = if y0 < y1 { 1 } else { -1 };
    let mut err = dx + dy;
    let mut steps = 0;
    let max_steps = (w + h) * 2;
    loop {
        draw_pixel(buf, stride_px, w, h, x0, y0, color_premul);
        if (x0 == x1 && y0 == y1) || steps > max_steps {
            break;
        }
        steps += 1;
        let e2 = 2 * err;
        if e2 >= dy {
            err += dy;
            x0 += sx;
        }
        if e2 <= dx {
            err += dx;
            y0 += sy;
        }
    }
}

#[inline(always)]
fn filament_pixel_color(line: &ScreenLine, idx: i32, cw: u16) -> u32 {
    if line.core_white == 0 && line.r == 0 && line.g == 0 && line.b == 0 {
        return pack_premul(0, 0, 0, 255);
    }
    let hot_r = (line.r as u16 + (cw * 2) / 3).min(255) as u8;
    let hot_g = (line.g as u16 + (cw * 2) / 3).min(255) as u8;
    let hot_b = (line.b as u16 + (cw * 2) / 3).min(255) as u8;
    let primary = pack_premul(line.r, line.g, line.b, 255);

    if line.thickness <= 1 {
        let cr = (line.r as u16 + cw / 5).min(255) as u8;
        let cg = (line.g as u16 + cw / 5).min(255) as u8;
        let cb = (line.b as u16 + cw / 5).min(255) as u8;
        return pack_premul(cr, cg, cb, 255);
    }
    if line.thickness == 2 {
        return if idx == 0 {
            pack_premul(hot_r, hot_g, hot_b, 255)
        } else {
            primary
        };
    }

    let mid = line.thickness / 2;
    let d = (idx - mid).abs();
    if d == 0 {
        pack_premul(hot_r, hot_g, hot_b, 255)
    } else if line.thickness >= 5 && d % 2 == 0 {
        // Discrete striated hardware subpixel gap between shorted columns
        pack_premul(line.r / 4, line.g / 4, line.b / 4, 255)
    } else {
        primary
    }
}

fn render_screen_line(
    buf: &mut [u32],
    stride_px: usize,
    w: i32,
    h: i32,
    line: &ScreenLine,
    t_sec: f32,
    flicker_amt: f32,
) {
    if t_sec < line.spawn_delay_sec {
        return;
    }

    // Only thin companion traces intermittently blink in crisp high-freq 60Hz bursts;
    // primary etched column traces stay rock-solid 100% opaque with zero sideways jitter.
    if line.is_unstable_companion && flicker_amt > 0.40 {
        let burst_fast = (t_sec * 61.0 + line.flicker_phase).sin();
        let burst_gate = (t_sec * 17.0 + line.flicker_phase * 1.7).sin();
        if burst_fast > 0.86 && burst_gate > 0.35 {
            return;
        }
    }

    // Subtle high-frequency overdrive modulation only — alpha is ALWAYS 255!
    let mod_factor =
        (1.0 + 0.15 * flicker_amt * (t_sec * line.flicker_freq + line.flicker_phase).sin())
            .clamp(0.70, 1.25);
    let cw = ((line.core_white as f32) * mod_factor).min(255.0) as u16;

    // Strictly 1 single adjacent physical pixel optical bleed (no wide blurry halo)
    let bleed_col = pack_premul(line.r, line.g, line.b, 26);
    let pentile_col = if line.flicker_phase < core::f32::consts::PI {
        pack_premul(0, 255, 60, 155)
    } else {
        pack_premul(255, 0, 180, 145)
    };
    let min_fringe = if line.pentile_fringe < 0 {
        pentile_col
    } else {
        bleed_col
    };
    let max_fringe = if line.pentile_fringe > 0 {
        pentile_col
    } else {
        bleed_col
    };

    if !line.horizontal {
        let center_x = ((line.pos_norm * (w as f32)) as i32).clamp(0, w - 1);
        let y_start = ((line.start_norm * (h as f32)) as i32).clamp(0, h);
        let y_end = ((line.end_norm * (h as f32)) as i32).clamp(0, h);
        let gap_s = (line.gap_start * (h as f32)) as i32;
        let gap_e = (line.gap_end * (h as f32)) as i32;

        let half_t = (line.thickness - 1) / 2;
        let x_core_min = (center_x - half_t).max(0);
        let x_core_max = (center_x - half_t + line.thickness - 1).min(w - 1);

        let mut col_colors = [0u32; 10];
        let span = (x_core_max - x_core_min + 1).min(10) as usize;
        for idx in 0..span {
            col_colors[idx] = filament_pixel_color(line, idx as i32, cw);
        }

        for y in y_start..y_end {
            if y >= gap_s && y <= gap_e {
                continue;
            }
            let row = (y as usize) * stride_px;
            if line.core_white > 0 {
                if x_core_min >= 1 {
                    let p = row + (x_core_min - 1) as usize;
                    buf[p] = blend_premul(buf[p], min_fringe);
                }
                if x_core_max + 1 < w {
                    let p = row + (x_core_max + 1) as usize;
                    buf[p] = blend_premul(buf[p], max_fringe);
                }
            }
            for idx in 0..span {
                buf[row + (x_core_min as usize) + idx] = col_colors[idx];
            }
        }
    } else {
        let center_y = ((line.pos_norm * (h as f32)) as i32).clamp(0, h - 1);
        let x_start = ((line.start_norm * (w as f32)) as i32).clamp(0, w);
        let x_end = ((line.end_norm * (w as f32)) as i32).clamp(0, w);
        let gap_s = (line.gap_start * (w as f32)) as i32;
        let gap_e = (line.gap_end * (w as f32)) as i32;

        let half_t = (line.thickness - 1) / 2;
        let y_core_min = (center_y - half_t).max(0);
        let y_core_max = (center_y - half_t + line.thickness - 1).min(h - 1);

        if line.core_white > 0 {
            for &(gy, col) in &[(y_core_min - 1, min_fringe), (y_core_max + 1, max_fringe)] {
                if gy >= 0 && gy < h {
                    let row = (gy as usize) * stride_px;
                    for x in x_start..x_end {
                        if x >= gap_s && x <= gap_e {
                            continue;
                        }
                        buf[row + x as usize] = blend_premul(buf[row + x as usize], col);
                    }
                }
            }
        }

        for (idx, y) in (y_core_min..=y_core_max).enumerate() {
            let core_col = filament_pixel_color(line, idx as i32, cw);
            let row = (y as usize) * stride_px;
            for x in x_start..x_end {
                if x >= gap_s && x <= gap_e {
                    continue;
                }
                buf[row + x as usize] = core_col;
            }
        }
    }
}

fn render_ink_blot(
    buf: &mut [u32],
    stride_px: usize,
    w: i32,
    h: i32,
    blot: &InkBlot,
    t_sec: f32,
    spread_speed: i32,
) {
    if t_sec < blot.spawn_delay_sec {
        return;
    }
    let active_t = (t_sec - blot.spawn_delay_sec).max(0.0);
    // Smooth organic ink creep over time
    let growth = 1.0 + (spread_speed as f32 / 100.0) * (active_t * 0.035).min(1.6);
    let min_dim = (w.min(h)) as f32;
    let r_px = (blot.base_radius_norm * growth * min_dim).max(6.0);

    let cx = blot.cx_norm * (w as f32);
    let cy = blot.cy_norm * (h as f32);

    // 512-bin multi-octave angular LUT for authentic cell-by-cell jagged OLED ink rot
    const BINS: usize = 512;
    const FREQS: [f32; 10] = [2.0, 3.0, 4.0, 5.0, 8.0, 11.0, 15.0, 23.0, 37.0, 53.0];
    let mut r_lut = [1.0f32; BINS];
    let mut min_lobe = 2.0f32;
    for i in 0..BINS {
        let ang = (i as f32 / BINS as f32) * core::f32::consts::TAU - core::f32::consts::PI;
        let mut factor = 1.0f32;
        for k in 0..10 {
            factor += blot.harmonics[k] * (ang * FREQS[k] + blot.phases[k]).sin();
        }
        let clamped = factor.clamp(0.45, 1.52);
        r_lut[i] = clamped;
        if clamped < min_lobe {
            min_lobe = clamped;
        }
    }

    let max_extent = r_px * 1.56;
    let x0 = ((cx - max_extent) as i32).max(0);
    let x1 = ((cx + max_extent) as i32).min(w - 1);
    let y0 = ((cy - max_extent) as i32).max(0);
    let y1 = ((cy + max_extent) as i32).min(h - 1);

    // Pure #000000 OLED dead-cell core & razor-thin oxidized purple hairline
    let pitch_black = pack_premul(0, 0, 0, 255);
    let rim_oxidized = pack_premul(24, 2, 46, 255);
    let inv_tau = (BINS as f32) / core::f32::consts::TAU;

    let inner_safe_r = (r_px * min_lobe - 3.0).max(0.0);
    let inner_safe_r2 = inner_safe_r * inner_safe_r;
    let max_extent2 = max_extent * max_extent;

    // Precompute coalescing satellite sub-pool centers
    let mut sats_px = [(0.0f32, 0.0f32, 1.0f32, 3.0f32); 6];
    for (i, &(dx, dy, sr)) in blot.satellites.iter().enumerate() {
        let sat_r = (r_px * sr).max(3.0);
        sats_px[i] = (cx + dx * r_px, cy + dy * r_px, sat_r * sat_r, sat_r);
    }

    for y in y0..=y1 {
        let dy = (y as f32) - cy;
        let dy2 = dy * dy;
        let row = (y as usize) * stride_px;

        for x in x0..=x1 {
            let dx = (x as f32) - cx;
            let dist2 = dx * dx + dy2;
            if dist2 > max_extent2 {
                continue;
            }
            // Fast path: deep interior is guaranteed 100% solid #000000 pitch black
            if dist2 <= inner_safe_r2 {
                buf[row + x as usize] = pitch_black;
                continue;
            }

            let dist = dist2.sqrt();
            let ang = dy.atan2(dx);
            let bin_f = ((ang + core::f32::consts::PI) * inv_tau).clamp(0.0, (BINS - 1) as f32);
            let b0 = bin_f as usize;
            let b1 = (b0 + 1) % BINS;
            let frac = bin_f - (b0 as f32);
            let lobe = r_lut[b0] + (r_lut[b1] - r_lut[b0]) * frac;

            let mut eff_r = (r_px * lobe).max(4.0);
            let mut norm_d = dist / eff_r;

            // Merge coalescing satellite sub-pools
            for &(sx, sy, sr2, sr) in &sats_px {
                let sdx = (x as f32) - sx;
                let sdy = (y as f32) - sy;
                let sd = ((sdx * sdx + sdy * sdy) / sr2).sqrt();
                if sd < norm_d {
                    let merged = sd * 0.92 + norm_d * 0.08;
                    if merged < norm_d {
                        norm_d = merged;
                        eff_r = sr;
                    }
                }
            }

            // Boundary measured strictly in physical pixels for zero blurry halo
            let edge_px = (1.0 - norm_d) * eff_r;
            if edge_px >= 1.6 {
                buf[row + x as usize] = pitch_black;
            } else if edge_px >= 0.0 {
                buf[row + x as usize] = rim_oxidized;
            } else if edge_px >= -1.8 {
                let t = (-edge_px) / 1.8;
                let a = ((1.0 - t) * 215.0) as u8;
                buf[row + x as usize] =
                    blend_premul(buf[row + x as usize], pack_premul(48, 5, 90, a));
            }
        }
    }

    // Scatter solid #000000 dead-cell micro-speckles right outside the advancing ink rim
    for &(dx_u, dy_u, sz) in &blot.speckles {
        let ang = dy_u.atan2(dx_u);
        let bin = (((ang + core::f32::consts::PI) * inv_tau).clamp(0.0, (BINS - 1) as f32)) as usize;
        let lobe = r_lut[bin];
        let sx = (cx + dx_u * r_px * lobe) as i32;
        let sy = (cy + dy_u * r_px * lobe) as i32;
        for oy in 0..sz {
            let py = sy + oy;
            if py < 0 || py >= h {
                continue;
            }
            let row = (py as usize) * stride_px;
            for ox in 0..sz {
                let px = sx + ox;
                if px >= 0 && px < w {
                    buf[row + px as usize] = pitch_black;
                }
            }
        }
    }
}

fn render_crack(buf: &mut [u32], stride_px: usize, w: i32, h: i32, crack: &CrackOrigin) {
    let cx = (crack.cx_norm * (w as f32)) as i32;
    let cy = (crack.cy_norm * (h as f32)) as i32;
    let diag = ((w * w + h * h) as f32).sqrt();

    let shadow_col = pack_premul(10, 14, 22, 175);
    let highlight_col = pack_premul(225, 245, 255, 205);

    // Crushed glass center point
    for dy in -3..=3 {
        for dx in -3..=3 {
            if dx * dx + dy * dy <= 10 {
                draw_pixel(buf, stride_px, w, h, cx + dx, cy + dy, highlight_col);
            }
        }
    }

    // Concentric spiderweb fracture chords between adjacent rays
    let ray_len = crack.rays.len();
    for &ring_r in &crack.ring_radii {
        let rr = ring_r * diag * 0.5;
        for i in 0..ray_len {
            let a0 = crack.rays[i].angle;
            let a1 = crack.rays[(i + 1) % ray_len].angle;
            let x0 = cx + (a0.cos() * rr) as i32;
            let y0 = cy + (a0.sin() * rr) as i32;
            let x1 = cx + (a1.cos() * rr * 0.94) as i32;
            let y1 = cy + (a1.sin() * rr * 0.94) as i32;
            draw_line_seg(buf, stride_px, w, h, x0 + 1, y0 + 1, x1 + 1, y1 + 1, shadow_col);
            draw_line_seg(buf, stride_px, w, h, x0, y0, x1, y1, highlight_col);
        }
    }

    // Radial kinked rays + secondary branches
    for ray in &crack.rays {
        let total = ray.length_norm * diag * 0.55;
        let mid_len = total * ray.kink_t;
        let mx = cx + (ray.angle.cos() * mid_len) as i32;
        let my = cy + (ray.angle.sin() * mid_len) as i32;

        let rem_len = total - mid_len;
        let ex = mx + (ray.kink_angle.cos() * rem_len) as i32;
        let ey = my + (ray.kink_angle.sin() * rem_len) as i32;

        draw_line_seg(buf, stride_px, w, h, cx + 1, cy + 1, mx + 1, my + 1, shadow_col);
        draw_line_seg(buf, stride_px, w, h, cx, cy, mx, my, highlight_col);

        draw_line_seg(buf, stride_px, w, h, mx + 1, my + 1, ex + 1, ey + 1, shadow_col);
        draw_line_seg(buf, stride_px, w, h, mx, my, ex, ey, highlight_col);

        let bx = mx + (ray.branch_angle.cos() * (ray.branch_len * diag * 0.45)) as i32;
        let by = my + (ray.branch_angle.sin() * (ray.branch_len * diag * 0.45)) as i32;
        draw_line_seg(buf, stride_px, w, h, mx + 1, my + 1, bx + 1, by + 1, shadow_col);
        draw_line_seg(buf, stride_px, w, h, mx, my, bx, by, highlight_col);
    }
}

fn render_ghost_touches(
    buf: &mut [u32],
    stride_px: usize,
    w: i32,
    h: i32,
    eng: &SimEngine,
    t_sec: f32,
) {
    // Anchor ghost touch x along flex ribbon or first vertical line (or screen center)
    let anchor_x_norm = if eng.cfg.flex_cable_ribbon {
        (eng.cfg.flex_ribbon_pos_permille as f32 / 1000.0).clamp(0.08, 0.92)
    } else if let Some(first) = eng.proc_lines.first().or_else(|| eng.manual_lines.first()) {
        if !first.horizontal {
            first.pos_norm
        } else {
            0.52
        }
    } else {
        0.52
    };

    let ring_r = ((w.min(h) as f32) * 0.036).max(10.0) as i32;
    let fill_col = pack_premul(245, 250, 255, 78);
    let border_col = pack_premul(255, 255, 255, 195);

    for k in 0..3 {
        let phase = t_sec * (5.5 + k as f32 * 2.1) + (k as f32) * 1.9;
        if phase.sin() < -0.15 {
            continue;
        }
        let y_norm = ((phase * 0.73).sin() * 0.42 + 0.5).clamp(0.08, 0.92);
        let x_jit = ((phase * 3.1).cos()) * 0.018;
        let gx = (((anchor_x_norm + x_jit) * w as f32) as i32).clamp(ring_r, w - 1 - ring_r);
        let gy = ((y_norm * h as f32) as i32).clamp(ring_r, h - 1 - ring_r);

        let r2_outer = ring_r * ring_r;
        let r2_inner = (ring_r - 2).max(1) * (ring_r - 2).max(1);

        for dy in -ring_r..=ring_r {
            for dx in -ring_r..=ring_r {
                let d2 = dx * dx + dy * dy;
                if d2 <= r2_inner {
                    draw_pixel(buf, stride_px, w, h, gx + dx, gy + dy, fill_col);
                } else if d2 <= r2_outer {
                    draw_pixel(buf, stride_px, w, h, gx + dx, gy + dy, border_col);
                }
            }
        }
    }
}

fn render_all(buf: &mut [u32], stride_px: usize, w: i32, h: i32, eng: &SimEngine, t_sec: f32, dark_backdrop: bool) {
    let bg = if dark_backdrop {
        pack_premul(0, 0, 0, 255)
    } else {
        0u32
    };
    buf.fill(bg);

    let flicker_amt = (eng.cfg.flicker_intensity.clamp(0, 100) as f32) / 100.0;

    // 1. OLED Panel Tint / Rolling PWM Scan Band
    match eng.cfg.oled_tint_mode {
        1 => {
            // Dying AMOLED green PWM tint across lower/full panel
            let pulse = ((t_sec * 18.0).sin() * 0.5 + 0.5) * flicker_amt;
            let alpha = (24.0 + 26.0 * pulse) as u8;
            let tint = pack_premul(18, 225, 85, alpha);
            for y in 0..(h as usize) {
                let row = y * stride_px;
                for x in 0..(w as usize) {
                    buf[row + x] = blend_premul(buf[row + x], tint);
                }
            }
        }
        2 => {
            // Magenta / purple OLED burn-in wash
            let tint = pack_premul(210, 24, 145, 32);
            for y in 0..(h as usize) {
                let row = y * stride_px;
                for x in 0..(w as usize) {
                    buf[row + x] = blend_premul(buf[row + x], tint);
                }
            }
        }
        3 => {
            // Rolling horizontal refresh bar
            let band_h = (h / 7).max(16);
            let band_y = (((t_sec * 0.55).fract()) * ((h + band_h) as f32)) as i32 - band_h / 2;
            for dy in 0..band_h {
                let y = band_y + dy;
                if y >= 0 && y < h {
                    let bell = 1.0 - ((dy as f32 / band_h as f32) * 2.0 - 1.0).abs();
                    let a = (62.0 * bell) as u8;
                    let col = pack_premul(40, 255, 130, a);
                    let row = (y as usize) * stride_px;
                    for x in 0..(w as usize) {
                        buf[row + x] = blend_premul(buf[row + x], col);
                    }
                }
            }
        }
        _ => {}
    }

    // 2. Flex Cable / COF Ribbon Failure Strip (no muddy backing strip; crisp 1px native columns)
    if eng.cfg.flex_cable_ribbon {
        let center_norm = (eng.cfg.flex_ribbon_pos_permille.clamp(40, 960) as f32) / 1000.0;
        let band_w = ((w as f32) * 0.085).max(24.0);
        let left_x = (center_norm * (w as f32) - band_w * 0.5) as i32;

        for &(off, r, g, b, phase) in &eng.ribbon_cols {
            let x = left_x + (off * band_w) as i32;
            if x >= 0 && x < w {
                let col = if r == 0 && g == 0 && b == 0 {
                    pack_premul(0, 0, 0, 255)
                } else {
                    let shimmer = ((t_sec * 52.0 + phase).sin()) * 0.5 + 0.5;
                    let a = (235.0 + 20.0 * shimmer) as u8;
                    pack_premul(r, g, b, a)
                };
                for y in 0..h {
                    let row = (y as usize) * stride_px;
                    buf[row + x as usize] = col;
                }
            }
        }
    }

    // 3. Procedural & Manual Screen Lines
    for line in &eng.proc_lines {
        render_screen_line(buf, stride_px, w, h, line, t_sec, flicker_amt);
    }
    for line in &eng.manual_lines {
        render_screen_line(buf, stride_px, w, h, line, t_sec, flicker_amt);
    }

    // 4. Dead & Stuck Subpixels
    for dp in &eng.proc_dead_pixels {
        let px = (dp.x_norm * (w as f32)) as i32;
        let py = (dp.y_norm * (h as f32)) as i32;
        let col = pack_premul(dp.r, dp.g, dp.b, 250);
        for dy in 0..dp.size {
            for dx in 0..dp.size {
                draw_pixel(buf, stride_px, w, h, px + dx, py + dy, col);
            }
        }
    }

    // 5. AMOLED / LCD Ink Bleed Blots
    let spread = if eng.cfg.progressive_spread {
        eng.cfg.ink_spread_speed.max(25)
    } else {
        eng.cfg.ink_spread_speed
    };
    for blot in &eng.proc_inks {
        render_ink_blot(buf, stride_px, w, h, blot, t_sec, spread);
    }
    for blot in &eng.manual_inks {
        render_ink_blot(buf, stride_px, w, h, blot, t_sec, spread);
    }
    for stroke in &eng.manual_strokes {
        render_manual_stroke(buf, stride_px, w, h, stroke);
    }

    // 6. Spiderweb Glass Cracks
    for crack in &eng.proc_cracks {
        render_crack(buf, stride_px, w, h, crack);
    }
    for crack in &eng.manual_cracks {
        render_crack(buf, stride_px, w, h, crack);
    }

    // 7. Ghost Touch Visual Indicators
    if eng.cfg.ghost_touch_visual {
        render_ghost_touches(buf, stride_px, w, h, eng, t_sec);
    }
}

// ======================= JNI EXPORTS =======================

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeConfigure(
    _env: SafeJNIEnv,
    _class: JClass,
    seed: jint,
    line_count: jint,
    line_thickness: jint,
    color_mode: jint,
    orientation_mode: jint,
    flicker_intensity: jint,
    flex_cable_ribbon: jboolean,
    flex_ribbon_pos_permille: jint,
    broken_lines: jboolean,
    progressive_spread: jboolean,
    oled_tint_mode: jint,
    ink_count: jint,
    ink_size_permille: jint,
    ink_spread_speed: jint,
    dead_pixel_count: jint,
    crack_count: jint,
    ghost_touch_visual: jboolean,
) {
    if let Ok(mut eng) = engine().lock() {
        let new_cfg = SimConfig {
            seed,
            line_count,
            line_thickness,
            color_mode,
            orientation_mode,
            flicker_intensity,
            flex_cable_ribbon: flex_cable_ribbon != JNI_FALSE,
            flex_ribbon_pos_permille,
            broken_lines: broken_lines != JNI_FALSE,
            progressive_spread: progressive_spread != JNI_FALSE,
            oled_tint_mode,
            ink_count,
            ink_size_permille,
            ink_spread_speed,
            dead_pixel_count,
            crack_count,
            ghost_touch_visual: ghost_touch_visual != JNI_FALSE,
        };
        if eng.cfg != new_cfg {
            eng.cfg = new_cfg;
            eng.regenerate_procedural();
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeAddManualInk(
    _env: SafeJNIEnv,
    _class: JClass,
    norm_x: jfloat,
    norm_y: jfloat,
    radius_norm: jfloat,
) {
    if let Ok(mut eng) = engine().lock() {
        eng.manual_rng_counter = eng.manual_rng_counter.wrapping_add(7919);
        let mut rng = Rng::new(eng.manual_rng_counter);
        let blot = SimEngine::make_ink_blot(
            &mut rng,
            norm_x.clamp(0.0, 1.0),
            norm_y.clamp(0.0, 1.0),
            radius_norm.clamp(0.02, 0.35),
            0.0,
        );
        if eng.manual_inks.len() < 45 {
            eng.manual_inks.push(blot);
            eng.manual_history.push(ManualActionKind::Ink);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeAddManualLine(
    _env: SafeJNIEnv,
    _class: JClass,
    norm_pos: jfloat,
    horizontal: jboolean,
    color_mode: jint,
    thickness: jint,
) {
    if let Ok(mut eng) = engine().lock() {
        eng.manual_rng_counter = eng.manual_rng_counter.wrapping_add(104729);
        let mut rng = Rng::new(eng.manual_rng_counter);
        let (r, g, b, core_white) = SimEngine::pick_color(&mut rng, color_mode);
        if eng.manual_lines.len() < 80 {
            let pentile_fringe: i8 = if r == 255 && g == 255 && b == 255 {
                if rng.next_f32() < 0.5 { -1 } else { 1 }
            } else {
                0
            };
            eng.manual_lines.push(ScreenLine {
                pos_norm: norm_pos.clamp(0.01, 0.99),
                horizontal: horizontal != JNI_FALSE,
                r,
                g,
                b,
                core_white,
                thickness: thickness.clamp(1, 10),
                start_norm: 0.0,
                end_norm: 1.0,
                gap_start: 2.0,
                gap_end: 2.0,
                flicker_phase: rng.range_f32(0.0, 6.28),
                flicker_freq: rng.range_f32(45.0, 95.0),
                spawn_delay_sec: 0.0,
                pentile_fringe,
                is_unstable_companion: false,
            });
            eng.manual_history.push(ManualActionKind::Line);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeAddManualCrack(
    _env: SafeJNIEnv,
    _class: JClass,
    norm_x: jfloat,
    norm_y: jfloat,
) {
    if let Ok(mut eng) = engine().lock() {
        eng.manual_rng_counter = eng.manual_rng_counter.wrapping_add(65537);
        let mut rng = Rng::new(eng.manual_rng_counter);
        if eng.manual_cracks.len() < 12 {
            let crack =
                SimEngine::make_crack_origin(&mut rng, norm_x.clamp(0.02, 0.98), norm_y.clamp(0.02, 0.98));
            eng.manual_cracks.push(crack);
            eng.manual_history.push(ManualActionKind::Crack);
        }
    }
}

fn render_manual_stroke(
    buf: &mut [u32],
    stride_px: usize,
    w: i32,
    h: i32,
    stroke: &ManualInkStroke,
) {
    if stroke.points.is_empty() {
        return;
    }
    let min_dim = w.min(h) as f32;
    let pitch_black = pack_premul(0, 0, 0, 255);
    let rim_purple = pack_premul(28, 3, 52, 255);

    // Draw razor-thin oxidized purple rim pass first, then 100% solid #000000 core pass
    // so overlapping capsules fuse seamlessly into a continuous jagged ink shape.
    for pass in 0..2 {
        let is_core = pass == 1;
        let col = if is_core { pitch_black } else { rim_purple };
        for i in 0..stroke.points.len() {
            let (nx0, ny0, rn0) = stroke.points[i];
            let (nx1, ny1, rn1) = if i + 1 < stroke.points.len() {
                stroke.points[i + 1]
            } else {
                stroke.points[i]
            };
            let x0 = nx0 * w as f32;
            let y0 = ny0 * h as f32;
            let x1 = nx1 * w as f32;
            let y1 = ny1 * h as f32;
            let r0 = (rn0 * min_dim).max(2.0);
            let r1 = (rn1 * min_dim).max(2.0);
            let dist = ((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0)).sqrt();
            let steps = ((dist / ((r0.min(r1) * 0.45).max(1.5))).ceil() as i32).max(1);

            for s in 0..=steps {
                let t = s as f32 / steps as f32;
                let cx = x0 + (x1 - x0) * t;
                let cy = y0 + (y1 - y0) * t;
                let base_r = r0 + (r1 - r0) * t;
                let r = if is_core { base_r } else { base_r + 1.8 };
                let r_int = r.ceil() as i32;
                let r2 = r * r;

                let y_min = ((cy as i32) - r_int).max(0);
                let y_max = ((cy as i32) + r_int).min(h - 1);
                let x_min = ((cx as i32) - r_int).max(0);
                let x_max = ((cx as i32) + r_int).min(w - 1);

                for py in y_min..=y_max {
                    let dy = py as f32 - cy;
                    let dy2 = dy * dy;
                    let row = (py as usize) * stride_px;
                    for px in x_min..=x_max {
                        let dx = px as f32 - cx;
                        let d2 = dx * dx + dy2;
                        if d2 <= r2 {
                            // Subtle jagged cellular edge modulation
                            let hash = ((px as u64).wrapping_mul(73856093)
                                ^ (py as u64).wrapping_mul(19349663)
                                ^ stroke.seed)
                                & 15;
                            if is_core || d2 <= (r - (hash as f32) * 0.08).powi(2) {
                                buf[row + px as usize] = col;
                            }
                        }
                    }
                }
            }
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeBeginInkStroke(
    _env: SafeJNIEnv,
    _class: JClass,
    norm_x: jfloat,
    norm_y: jfloat,
    radius_norm: jfloat,
) {
    if let Ok(mut eng) = engine().lock() {
        eng.manual_rng_counter = eng.manual_rng_counter.wrapping_add(4999);
        let seed = eng.manual_rng_counter;
        if eng.manual_strokes.len() < 40 {
            eng.manual_strokes.push(ManualInkStroke {
                points: vec![(
                    norm_x.clamp(0.0, 1.0),
                    norm_y.clamp(0.0, 1.0),
                    radius_norm.clamp(0.008, 0.25),
                )],
                seed,
            });
            eng.manual_history.push(ManualActionKind::InkStroke);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeAppendInkStroke(
    _env: SafeJNIEnv,
    _class: JClass,
    norm_x: jfloat,
    norm_y: jfloat,
    radius_norm: jfloat,
) {
    if let Ok(mut eng) = engine().lock() {
        if let Some(stroke) = eng.manual_strokes.last_mut() {
            if stroke.points.len() < 400 {
                stroke.points.push((
                    norm_x.clamp(0.0, 1.0),
                    norm_y.clamp(0.0, 1.0),
                    radius_norm.clamp(0.008, 0.25),
                ));
            }
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeUndoManual(
    _env: SafeJNIEnv,
    _class: JClass,
) {
    if let Ok(mut eng) = engine().lock() {
        if let Some(last) = eng.manual_history.pop() {
            match last {
                ManualActionKind::Ink => {
                    eng.manual_inks.pop();
                }
                ManualActionKind::InkStroke => {
                    eng.manual_strokes.pop();
                }
                ManualActionKind::Line => {
                    eng.manual_lines.pop();
                }
                ManualActionKind::Crack => {
                    eng.manual_cracks.pop();
                }
            }
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeClearManual(
    _env: SafeJNIEnv,
    _class: JClass,
) {
    if let Ok(mut eng) = engine().lock() {
        eng.manual_inks.clear();
        eng.manual_strokes.clear();
        eng.manual_lines.clear();
        eng.manual_cracks.clear();
        eng.manual_history.clear();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeResetTimer(
    _env: SafeJNIEnv,
    _class: JClass,
) {
    if let Ok(mut eng) = engine().lock() {
        eng.needs_timer_anchor = true;
        eng.corner_tap_times.clear();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeRenderFrame(
    env: SafeJNIEnv,
    _class: JClass,
    bitmap: JObject,
    now_ms: jlong,
    dark_backdrop: jboolean,
) {
    #[cfg(target_os = "android")]
    unsafe {
        let raw_env = env.get_raw();
        let raw_bmp = bitmap.as_raw();
        if raw_bmp.is_null() {
            return;
        }
        let mut info = AndroidBitmapInfo::default();
        if AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info) != ANDROID_BITMAP_RESULT_SUCCESS {
            return;
        }
        if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width == 0 || info.height == 0 {
            return;
        }

        let mut pixels_ptr: *mut c_void = core::ptr::null_mut();
        if AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut pixels_ptr)
            != ANDROID_BITMAP_RESULT_SUCCESS
            || pixels_ptr.is_null()
        {
            return;
        }

        let stride_px = (info.stride as usize) / 4;
        let total_u32 = stride_px * (info.height as usize);
        let slice = core::slice::from_raw_parts_mut(pixels_ptr as *mut u32, total_u32);

        if let Ok(mut eng) = engine().lock() {
            if eng.needs_timer_anchor {
                eng.start_offset_ms = now_ms;
                eng.needs_timer_anchor = false;
            }
            let elapsed_sec = ((now_ms - eng.start_offset_ms).max(0) as f32) / 1000.0;
            render_all(
                slice,
                stride_px,
                info.width as i32,
                info.height as i32,
                &eng,
                elapsed_sec,
                dark_backdrop != JNI_FALSE,
            );
        }

        AndroidBitmap_unlockPixels(raw_env, raw_bmp);
    }

    #[cfg(not(target_os = "android"))]
    {
        let _ = (env, bitmap, now_ms, dark_backdrop);
    }
}

fn push_rect_carving_top_right(
    out: &mut Vec<i32>,
    rx: i32,
    ry: i32,
    rw: i32,
    rh: i32,
    screen_w: i32,
    screen_h: i32,
    cc_right_w: i32,
    cc_top_h: i32,
) {
    if rw <= 0 || rh <= 0 {
        return;
    }
    let x0 = rx.clamp(0, screen_w);
    let y0 = ry.clamp(0, screen_h);
    let x1 = (rx + rw).clamp(0, screen_w);
    let y1 = (ry + rh).clamp(0, screen_h);
    if x1 <= x0 || y1 <= y0 {
        return;
    }

    let cut_x = (screen_w - cc_right_w.clamp(24, (screen_w * 2) / 3)).max(0);
    let cut_h = cc_top_h.clamp(12, screen_h / 4);

    if x1 <= cut_x || y0 >= cut_h {
        out.extend_from_slice(&[x0, y0, x1 - x0, y1 - y0]);
        return;
    }

    // Left of the tiny top-right Control Center keyhole (locks notification shade & center camera)
    if x0 < cut_x {
        let top_y1 = y1.min(cut_h);
        if top_y1 > y0 {
            out.extend_from_slice(&[x0, y0, cut_x - x0, top_y1 - y0]);
        }
    }

    // Full width below the keyhole
    if y1 > cut_h {
        let bot_y0 = y0.max(cut_h);
        if y1 > bot_y0 {
            out.extend_from_slice(&[x0, bot_y0, x1 - x0, y1 - bot_y0]);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeComputeDeadZones(
    env: SafeJNIEnv,
    _class: JClass,
    screen_w: jint,
    screen_h: jint,
    touch_mode: jint,
    cc_right_w_px: jint,
    cc_top_h_px: jint,
) -> jintArray {
    let w = screen_w.max(1);
    let h = screen_h.max(1);
    let mut rects: Vec<i32> = Vec::new();

    if let Ok(eng) = engine().lock() {
        match touch_mode {
            1 => {
                // Full screen touch freeze: locks top-left notification bar, camera cutout, and entire screen,
                // carving out ONLY the tiny top-right Control Center keyhole!
                push_rect_carving_top_right(&mut rects, 0, 0, w, h, w, h, cc_right_w_px, cc_top_h_px);
            }
            2 => {
                // Bottom half digitizer dead
                let y0 = h / 2;
                push_rect_carving_top_right(&mut rects, 0, y0, w, h - y0, w, h, cc_right_w_px, cc_top_h_px);
            }
            3 => {
                // Damaged-zone paralysis (around flex cable strip, ink blots, and line clusters)
                if eng.cfg.flex_cable_ribbon {
                    let cx = ((eng.cfg.flex_ribbon_pos_permille as f32 / 1000.0) * w as f32) as i32;
                    let bw = ((w as f32) * 0.16).max(56.0) as i32;
                    push_rect_carving_top_right(&mut rects, cx - bw / 2, 0, bw, h, w, h, cc_right_w_px, cc_top_h_px);
                }

                // Up to 3 largest ink blots (manual + procedural)
                let min_dim = w.min(h) as f32;
                for blot in eng.manual_inks.iter().chain(eng.proc_inks.iter()).take(3) {
                    let r = (blot.base_radius_norm * min_dim * 1.45).max(48.0) as i32;
                    let cx = (blot.cx_norm * w as f32) as i32;
                    let cy = (blot.cy_norm * h as f32) as i32;
                    push_rect_carving_top_right(&mut rects, cx - r, cy - r, r * 2, r * 2, w, h, cc_right_w_px, cc_top_h_px);
                }

                // Up to 2 vertical/horizontal line strips
                for line in eng.manual_lines.iter().chain(eng.proc_lines.iter()).take(2) {
                    if rects.len() >= 24 {
                        break;
                    }
                    if !line.horizontal {
                        let cx = (line.pos_norm * w as f32) as i32;
                        let strip_w = ((w as f32) * 0.12).max(48.0) as i32;
                        push_rect_carving_top_right(&mut rects, cx - strip_w / 2, 0, strip_w, h, w, h, cc_right_w_px, cc_top_h_px);
                    } else {
                        let cy = (line.pos_norm * h as f32) as i32;
                        let strip_h = ((h as f32) * 0.10).max(56.0) as i32;
                        push_rect_carving_top_right(&mut rects, 0, cy - strip_h / 2, w, strip_h, w, h, cc_right_w_px, cc_top_h_px);
                    }
                }

                // Fallback if no ink or lines were active: middle strip
                if rects.is_empty() {
                    let y0 = h / 3;
                    push_rect_carving_top_right(&mut rects, 0, y0, w, h / 3, w, h, cc_right_w_px, cc_top_h_px);
                }
            }
            _ => {}
        }
    }

    match env.new_int_array(rects.len() as i32) {
        Ok(arr) => {
            let _ = env.set_int_array_region(&arr, 0, &rects);
            arr.into_raw()
        }
        Err(_) => core::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeComputeInkBounds(
    env: SafeJNIEnv,
    _class: JClass,
    screen_w: jint,
    screen_h: jint,
    cc_right_w_px: jint,
    cc_top_h_px: jint,
) -> jintArray {
    let w = screen_w.max(1);
    let h = screen_h.max(1);
    let mut boxes: Vec<(i32, i32, i32, i32)> = Vec::new();

    if let Ok(eng) = engine().lock() {
        let min_dim = w.min(h) as f32;
        let max_growth = if eng.cfg.ink_spread_speed > 0 || eng.cfg.progressive_spread {
            1.45f32
        } else {
            1.05f32
        };
        for blot in eng.proc_inks.iter().chain(eng.manual_inks.iter()) {
            let extent = blot.base_radius_norm * max_growth * min_dim * 1.55 + 8.0;
            let cx = blot.cx_norm * (w as f32);
            let cy = blot.cy_norm * (h as f32);
            let x0 = ((cx - extent) as i32).clamp(0, w);
            let y0 = ((cy - extent) as i32).clamp(0, h);
            let x1 = ((cx + extent) as i32).clamp(0, w);
            let y1 = ((cy + extent) as i32).clamp(0, h);
            if x1 > x0 && y1 > y0 {
                boxes.push((x0, y0, x1, y1));
            }
        }
        for stroke in &eng.manual_strokes {
            if stroke.points.is_empty() {
                continue;
            }
            let mut sx0 = w;
            let mut sy0 = h;
            let mut sx1 = 0;
            let mut sy1 = 0;
            for &(nx, ny, rn) in &stroke.points {
                let r = rn * min_dim + 6.0;
                let cx = nx * (w as f32);
                let cy = ny * (h as f32);
                sx0 = sx0.min(((cx - r) as i32).clamp(0, w));
                sy0 = sy0.min(((cy - r) as i32).clamp(0, h));
                sx1 = sx1.max(((cx + r) as i32).clamp(0, w));
                sy1 = sy1.max(((cy + r) as i32).clamp(0, h));
            }
            if sx1 > sx0 && sy1 > sy0 {
                boxes.push((sx0, sy0, sx1, sy1));
            }
        }
    }

    // Iteratively merge boxes that overlap or sit within 24px of each other
    let mut merged = true;
    while merged {
        merged = false;
        'outer: for i in 0..boxes.len() {
            for j in (i + 1)..boxes.len() {
                let a = boxes[i];
                let b = boxes[j];
                if a.0 - 24 <= b.2 && b.0 - 24 <= a.2 && a.1 - 24 <= b.3 && b.1 - 24 <= a.3 {
                    boxes[i] = (a.0.min(b.0), a.1.min(b.1), a.2.max(b.2), a.3.max(b.3));
                    boxes.swap_remove(j);
                    merged = true;
                    break 'outer;
                }
            }
        }
    }

    let mut rects: Vec<i32> = Vec::new();
    for (x0, y0, x1, y1) in boxes {
        push_rect_carving_top_right(&mut rects, x0, y0, x1 - x0, y1 - y0, w, h, cc_right_w_px, cc_top_h_px);
    }

    match env.new_int_array(rects.len() as i32) {
        Ok(arr) => {
            let _ = env.set_int_array_region(&arr, 0, &rects);
            arr.into_raw()
        }
        Err(_) => core::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tuffamogus_app_RustEngine_nativeOnHiddenTap(
    _env: SafeJNIEnv,
    _class: JClass,
    x_norm: jfloat,
    y_norm: jfloat,
    timestamp_ms: jlong,
) -> jboolean {
    // Backup emergency gesture: 5 rapid taps in top-left corner within 2.4 seconds
    if x_norm <= 0.24 && y_norm <= 0.20 {
        if let Ok(mut eng) = engine().lock() {
            eng.corner_tap_times
                .retain(|&t| timestamp_ms - t <= 2400 && timestamp_ms >= t);
            eng.corner_tap_times.push(timestamp_ms);
            if eng.corner_tap_times.len() >= 5 {
                eng.corner_tap_times.clear();
                return JNI_TRUE;
            }
        }
    }
    JNI_FALSE
}
