// DanyFy Native Rust Audio & DSP Engine (GPL-3.0-or-later)
// Provides zero-allocation, LTO + auto-vectorized native implementations of:
// 1. 10-band Trapezoidal State-Variable Filter (SVF) Equalizer + Lookahead/Hold Peak Limiter
// 2. Mid/Side Spatial Stereo Widener + Makeup Gain + Peak Limiter
// 3. Zero-copy MP4 Widevine PSSH box extractor
// 4. Kernel CFS Real-Time Audio Thread priority booster (ANDROID_PRIORITY_URGENT_AUDIO)

#![allow(non_snake_case, non_camel_case_types, clippy::too_many_arguments)]

use std::f32::consts::PI;
use std::ffi::c_void;
use std::ptr;

// --- Minimal Zero-Dependency JNI C ABI Definitions ---
pub type jboolean = u8;
pub type jbyte = i8;
pub type jint = i32;
pub type jlong = i64;
pub type jfloat = f32;
pub type jdouble = f64;
pub type jsize = jint;
pub type jobject = *mut c_void;
pub type jclass = jobject;
pub type jstring = jobject;
pub type jarray = jobject;
pub type jbyteArray = jarray;
pub type jintArray = jarray;
pub type jlongArray = jarray;
pub type jfloatArray = jarray;
pub type JNIEnv = *mut *const *const c_void;

const JNI_TRUE: jboolean = 1;
const JNI_FALSE: jboolean = 0;

// Indices into JNINativeInterface_ (binary-stable across all JVMs and Android ART)
const IDX_NEW_STRING_UTF: usize = 167;
const IDX_GET_ARRAY_LENGTH: usize = 171;
const IDX_NEW_BYTE_ARRAY: usize = 176;
const IDX_NEW_INT_ARRAY: usize = 179;
const IDX_GET_BYTE_ARRAY_REGION: usize = 200;
const IDX_GET_INT_ARRAY_REGION: usize = 203;
const IDX_GET_FLOAT_ARRAY_REGION: usize = 205;
const IDX_SET_BYTE_ARRAY_REGION: usize = 208;
const IDX_SET_INT_ARRAY_REGION: usize = 211;
const IDX_SET_LONG_ARRAY_REGION: usize = 212;
const IDX_SET_FLOAT_ARRAY_REGION: usize = 213;
const IDX_GET_DIRECT_BUFFER_ADDRESS: usize = 230;

unsafe fn jni_new_string_utf(env: JNIEnv, utf: *const u8) -> jstring {
    let f: unsafe extern "C" fn(JNIEnv, *const u8) -> jstring =
        std::mem::transmute(*(*env).add(IDX_NEW_STRING_UTF));
    f(env, utf)
}

unsafe fn jni_get_array_length(env: JNIEnv, array: jarray) -> jsize {
    let f: unsafe extern "C" fn(JNIEnv, jarray) -> jsize =
        std::mem::transmute(*(*env).add(IDX_GET_ARRAY_LENGTH));
    f(env, array)
}

unsafe fn jni_new_byte_array(env: JNIEnv, len: jsize) -> jbyteArray {
    let f: unsafe extern "C" fn(JNIEnv, jsize) -> jbyteArray =
        std::mem::transmute(*(*env).add(IDX_NEW_BYTE_ARRAY));
    f(env, len)
}

unsafe fn jni_new_int_array(env: JNIEnv, len: jsize) -> jintArray {
    let f: unsafe extern "C" fn(JNIEnv, jsize) -> jintArray =
        std::mem::transmute(*(*env).add(IDX_NEW_INT_ARRAY));
    f(env, len)
}

unsafe fn jni_get_byte_array_region(env: JNIEnv, array: jbyteArray, start: jsize, len: jsize, buf: *mut jbyte) {
    let f: unsafe extern "C" fn(JNIEnv, jbyteArray, jsize, jsize, *mut jbyte) =
        std::mem::transmute(*(*env).add(IDX_GET_BYTE_ARRAY_REGION));
    f(env, array, start, len, buf);
}

unsafe fn jni_get_int_array_region(env: JNIEnv, array: jintArray, start: jsize, len: jsize, buf: *mut jint) {
    let f: unsafe extern "C" fn(JNIEnv, jintArray, jsize, jsize, *mut jint) =
        std::mem::transmute(*(*env).add(IDX_GET_INT_ARRAY_REGION));
    f(env, array, start, len, buf);
}

unsafe fn jni_set_byte_array_region(env: JNIEnv, array: jbyteArray, start: jsize, len: jsize, buf: *const jbyte) {
    let f: unsafe extern "C" fn(JNIEnv, jbyteArray, jsize, jsize, *const jbyte) =
        std::mem::transmute(*(*env).add(IDX_SET_BYTE_ARRAY_REGION));
    f(env, array, start, len, buf);
}

unsafe fn jni_set_int_array_region(env: JNIEnv, array: jintArray, start: jsize, len: jsize, buf: *const jint) {
    let f: unsafe extern "C" fn(JNIEnv, jintArray, jsize, jsize, *const jint) =
        std::mem::transmute(*(*env).add(IDX_SET_INT_ARRAY_REGION));
    f(env, array, start, len, buf);
}

unsafe fn jni_set_long_array_region(env: JNIEnv, array: jlongArray, start: jsize, len: jsize, buf: *const jlong) {
    let f: unsafe extern "C" fn(JNIEnv, jlongArray, jsize, jsize, *const jlong) =
        std::mem::transmute(*(*env).add(IDX_SET_LONG_ARRAY_REGION));
    f(env, array, start, len, buf);
}

unsafe fn jni_set_float_array_region(env: JNIEnv, array: jfloatArray, start: jsize, len: jsize, buf: *const jfloat) {
    let f: unsafe extern "C" fn(JNIEnv, jfloatArray, jsize, jsize, *const jfloat) =
        std::mem::transmute(*(*env).add(IDX_SET_FLOAT_ARRAY_REGION));
    f(env, array, start, len, buf);
}

unsafe fn jni_get_float_array_region(env: JNIEnv, array: jfloatArray, start: jsize, len: jsize, buf: *mut jfloat) {
    let f: unsafe extern "C" fn(JNIEnv, jfloatArray, jsize, jsize, *mut jfloat) =
        std::mem::transmute(*(*env).add(IDX_GET_FLOAT_ARRAY_REGION));
    f(env, array, start, len, buf);
}

unsafe fn jni_get_direct_buffer_address(env: JNIEnv, buf: jobject) -> *mut u8 {
    if buf.is_null() {
        return ptr::null_mut();
    }
    let f: unsafe extern "C" fn(JNIEnv, jobject) -> *mut u8 =
        std::mem::transmute(*(*env).add(IDX_GET_DIRECT_BUFFER_ADDRESS));
    f(env, buf)
}

extern "C" {
    fn setpriority(which: i32, who: u32, prio: i32) -> i32;
}

const PRIO_PROCESS: i32 = 0;
const ANDROID_PRIORITY_URGENT_AUDIO: i32 = -19;

#[inline(always)]
fn java_round_to_i16(x: f32) -> i16 {
    ((x + 0.5).floor() as i32).clamp(-32768, 32767) as i16
}

// ============================================================================
// 1. 10-Band Trapezoidal State-Variable Filter (SVF) Equalizer + Limiter
// ============================================================================

const EQ_SLOTS: usize = 10;
const EQ_FREQUENCIES: [f32; EQ_SLOTS] = [
    31.0, 62.0, 125.0, 250.0, 500.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0, 16_000.0,
];
const SETTLED_DB: f32 = 0.01;
const GLIDE_FRAMES: usize = 64;
const GLIDE_RATE: f32 = 0.08;
const BELL_Q: f32 = 1.41;
const SHELF_Q: f32 = 0.707;
const CEILING: f32 = 0.9886;
const HOLD_NEAR: f32 = 0.944;

use std::sync::atomic::{AtomicBool, AtomicI32, Ordering};

static BEAT_ENABLED: AtomicBool = AtomicBool::new(false);
static BEAT_MODE: AtomicI32 = AtomicI32::new(4); // 0=bass_kick, 1=full_beat, 2=sub_thump, 3=pulse_bpm, 4=rhythm_hybrid, 5=vocals
static BEAT_SENSITIVITY: AtomicI32 = AtomicI32::new(1);
static BEAT_STRICT_RHYTHM: AtomicBool = AtomicBool::new(true);
static BEAT_CONFIG_GEN: AtomicI32 = AtomicI32::new(1);
static LAST_DETECTED_BEAT: AtomicI32 = AtomicI32::new(0);

const BEAT_KIND_BASS: i32 = 0;
const BEAT_KIND_SNARE: i32 = 1;
const BEAT_KIND_VOCAL: i32 = 2;

const TEMPO_HIST_LEN: usize = 400; // ~4.0 seconds at 100 Hz analysis rate
const TEMPO_MIN_LAG: usize = 33;   // ~181.8 BPM
const TEMPO_MAX_LAG: usize = 95;   // ~63.2 BPM
const MAX_PENDING_BEATS: usize = 16;

#[inline(always)]
fn band_alpha(hz: f32, sr: f32) -> f32 {
    let w = 2.0 * PI * hz;
    (w / (sr + w)).clamp(0.004, 0.78)
}

#[inline(always)]
fn pack_beat_event(frame_offset: usize, strength: i32, kind: i32, bpm_x10: i32) -> i64 {
    let off = (frame_offset as u64) & 0xFF_FFFF;
    let str_u = ((strength.clamp(1, 255)) as u64) & 0xFF;
    let kind_u = ((kind & 0xF) as u64) & 0xF;
    let bpm_u = ((bpm_x10.clamp(0, 4095)) as u64) & 0xFFF;
    (off | (str_u << 24) | (kind_u << 32) | (bpm_u << 36)) as i64
}

pub struct BeatDetector {
    config_gen: i32,
    sample_rate: i32,
    eff_sr: f32,
    frame_steps: usize,
    step_in_frame: usize,
    chunk_frame_cursor: usize,

    // Multi-band filter states (downsampled mono & stereo side)
    dc_lp: f32,
    sub_lp1: f32,
    sub_lp2: f32,
    kick_lp1: f32,
    kick_lp2: f32,
    snare_lp1: f32,
    snare_lp2: f32,
    vm_hp1: f32,
    vm_hp2: f32,
    vm_lp1: f32,
    vm_lp2: f32,
    vs_hp1: f32,
    vs_hp2: f32,
    vs_lp1: f32,
    vs_lp2: f32,

    // Per-10ms-frame energy & peak-offset accumulators
    sub_sum_sq: f32,
    kick_sum_sq: f32,
    snare_sum_sq: f32,
    vm_sum_sq: f32,
    vs_sum_sq: f32,
    bass_peak_val: f32,
    bass_peak_off: usize,
    vox_peak_val: f32,
    vox_peak_off: usize,

    // Perceptual log-flux envelopes & baselines
    r_fast: f32,
    r_base: f32,
    r_flux_avg: f32,
    r_flux_dev: f32,
    r_w0: f32,
    r_w1: f32,
    r_w2: f32,
    r_off0: usize,
    r_off1: usize,
    r_kind0: i32,
    r_kind1: i32,
    r_snare0: f32,
    r_snare1: f32,

    v_fast: f32,
    v_base: f32,
    v_flux_avg: f32,
    v_flux_dev: f32,
    v_w0: f32,
    v_w1: f32,
    v_w2: f32,
    v_off0: usize,
    v_off1: usize,

    // 100 Hz onset history for real-time tempo & phase tracking
    frame_index: u64,
    last_bass_frame: u64,
    last_vocal_frame: u64,
    rhythm_hist: [f32; TEMPO_HIST_LEN],
    hist_pos: usize,
    hist_filled: usize,
    tempo_eval_countdown: usize,
    est_period_frames: f32,
    tempo_conf: f32,

    // Per-instance detected events for the current audio buffer
    pending: [i64; MAX_PENDING_BEATS],
    pending_len: usize,
}

impl BeatDetector {
    pub fn new() -> Self {
        Self {
            config_gen: 0,
            sample_rate: 0,
            eff_sr: 0.0,
            frame_steps: 110,
            step_in_frame: 0,
            chunk_frame_cursor: 0,
            dc_lp: 0.0,
            sub_lp1: 0.0,
            sub_lp2: 0.0,
            kick_lp1: 0.0,
            kick_lp2: 0.0,
            snare_lp1: 0.0,
            snare_lp2: 0.0,
            vm_hp1: 0.0,
            vm_hp2: 0.0,
            vm_lp1: 0.0,
            vm_lp2: 0.0,
            vs_hp1: 0.0,
            vs_hp2: 0.0,
            vs_lp1: 0.0,
            vs_lp2: 0.0,
            sub_sum_sq: 0.0,
            kick_sum_sq: 0.0,
            snare_sum_sq: 0.0,
            vm_sum_sq: 0.0,
            vs_sum_sq: 0.0,
            bass_peak_val: 0.0,
            bass_peak_off: 0,
            vox_peak_val: 0.0,
            vox_peak_off: 0,
            r_fast: 0.0,
            r_base: 0.0,
            r_flux_avg: 0.0,
            r_flux_dev: 0.0,
            r_w0: 0.0,
            r_w1: 0.0,
            r_w2: 0.0,
            r_off0: 0,
            r_off1: 0,
            r_kind0: BEAT_KIND_BASS,
            r_kind1: BEAT_KIND_BASS,
            r_snare0: 0.0,
            r_snare1: 0.0,
            v_fast: 0.0,
            v_base: 0.0,
            v_flux_avg: 0.0,
            v_flux_dev: 0.0,
            v_w0: 0.0,
            v_w1: 0.0,
            v_w2: 0.0,
            v_off0: 0,
            v_off1: 0,
            frame_index: 1000,
            last_bass_frame: 0,
            last_vocal_frame: 0,
            rhythm_hist: [0.0; TEMPO_HIST_LEN],
            hist_pos: 0,
            hist_filled: 0,
            tempo_eval_countdown: 25,
            est_period_frames: 0.0,
            tempo_conf: 0.0,
            pending: [0; MAX_PENDING_BEATS],
            pending_len: 0,
        }
    }

    pub fn configure(&mut self, sample_rate: i32) {
        if sample_rate <= 0 {
            return;
        }
        self.sample_rate = sample_rate;
        self.eff_sr = (sample_rate as f32 / 4.0).max(2000.0);
        self.frame_steps = (self.eff_sr / 100.0).round().clamp(16.0, 480.0) as usize;
    }

    pub fn flush(&mut self) {
        self.step_in_frame = 0;
        self.chunk_frame_cursor = 0;
        self.dc_lp = 0.0;
        self.sub_lp1 = 0.0;
        self.sub_lp2 = 0.0;
        self.kick_lp1 = 0.0;
        self.kick_lp2 = 0.0;
        self.snare_lp1 = 0.0;
        self.snare_lp2 = 0.0;
        self.vm_hp1 = 0.0;
        self.vm_hp2 = 0.0;
        self.vm_lp1 = 0.0;
        self.vm_lp2 = 0.0;
        self.vs_hp1 = 0.0;
        self.vs_hp2 = 0.0;
        self.vs_lp1 = 0.0;
        self.vs_lp2 = 0.0;
        self.sub_sum_sq = 0.0;
        self.kick_sum_sq = 0.0;
        self.snare_sum_sq = 0.0;
        self.vm_sum_sq = 0.0;
        self.vs_sum_sq = 0.0;
        self.bass_peak_val = 0.0;
        self.bass_peak_off = 0;
        self.vox_peak_val = 0.0;
        self.vox_peak_off = 0;
        self.r_fast = 0.0;
        self.r_base = 0.0;
        self.r_flux_avg = 0.0;
        self.r_flux_dev = 0.0;
        self.r_w0 = 0.0;
        self.r_w1 = 0.0;
        self.r_w2 = 0.0;
        self.v_fast = 0.0;
        self.v_base = 0.0;
        self.v_flux_avg = 0.0;
        self.v_flux_dev = 0.0;
        self.v_w0 = 0.0;
        self.v_w1 = 0.0;
        self.v_w2 = 0.0;
        self.frame_index = 1000;
        self.last_bass_frame = 0;
        self.last_vocal_frame = 0;
        self.rhythm_hist.fill(0.0);
        self.hist_pos = 0;
        self.hist_filled = 0;
        self.tempo_eval_countdown = 25;
        self.est_period_frames = 0.0;
        self.tempo_conf = 0.0;
        self.pending_len = 0;
    }

    pub fn drain_into(&mut self, out: &mut [i64]) -> usize {
        let count = self.pending_len.min(out.len());
        out[..count].copy_from_slice(&self.pending[..count]);
        self.pending_len = 0;
        count
    }

    #[inline(always)]
    fn push_event(&mut self, frame_offset: usize, strength: i32, kind: i32) {
        if self.pending_len < MAX_PENDING_BEATS {
            let bpm_x10 = if self.tempo_conf > 1.35 && self.est_period_frames >= TEMPO_MIN_LAG as f32 {
                ((6000.0 / self.est_period_frames) * 10.0).round() as i32
            } else {
                0
            };
            self.pending[self.pending_len] = pack_beat_event(frame_offset, strength, kind, bpm_x10);
            self.pending_len += 1;
        }
    }

    #[inline(never)]
    fn update_tempo(&mut self) {
        let filled = self.hist_filled;
        if filled < TEMPO_MAX_LAG + 25 {
            return;
        }
        let win = filled.min(TEMPO_HIST_LEN);
        // Quick silence guard so quiet breaks don't erode a valid tempo lock with noise
        let mut energy_sum = 0.0f32;
        for i in 0..win {
            let idx = (self.hist_pos + TEMPO_HIST_LEN - win + i) % TEMPO_HIST_LEN;
            energy_sum += self.rhythm_hist[idx];
        }
        if energy_sum / (win as f32) < 0.004 {
            self.tempo_conf *= 0.85;
            return;
        }

        let mut scores = [0.0f32; TEMPO_MAX_LAG + 1];
        let mut best_lag = TEMPO_MIN_LAG;
        let mut best_raw_score = -1.0f32;
        let mut score_sum = 0.0f32;
        let mut lag_count = 0usize;

        for lag in TEMPO_MIN_LAG..=TEMPO_MAX_LAG {
            let pairs = win.saturating_sub(lag);
            if pairs < 30 {
                continue;
            }
            let mut acc = 0.0f32;
            for i in 0..pairs {
                let a = (self.hist_pos + TEMPO_HIST_LEN - win + i) % TEMPO_HIST_LEN;
                let b = (a + lag) % TEMPO_HIST_LEN;
                acc += self.rhythm_hist[a] * self.rhythm_hist[b];
            }
            let acf1 = acc / (pairs as f32);

            let lag2 = lag * 2;
            let acf2 = if lag2 < win - 20 {
                let p2 = win - lag2;
                let mut acc2 = 0.0f32;
                for i in 0..p2 {
                    let a = (self.hist_pos + TEMPO_HIST_LEN - win + i) % TEMPO_HIST_LEN;
                    let b = (a + lag2) % TEMPO_HIST_LEN;
                    acc2 += self.rhythm_hist[a] * self.rhythm_hist[b];
                }
                acc2 / (p2 as f32)
            } else {
                0.0
            };

            let bpm = 6000.0 / (lag as f32);
            let oct = (bpm / 118.0).ln();
            let prior = (-0.5 * oct * oct / (0.62 * 0.62)).exp();
            let s = (acf1 + 0.45 * acf2) * (0.72 + 0.28 * prior);
            scores[lag] = s;
            score_sum += s;
            lag_count += 1;
            if s > best_raw_score {
                best_raw_score = s;
                best_lag = lag;
            }
        }

        if lag_count == 0 || best_raw_score <= 1e-8 {
            self.tempo_conf *= 0.85;
            return;
        }
        let avg_score = score_sum / (lag_count as f32);
        let conf = best_raw_score / (avg_score + 1e-9);
        self.tempo_conf = if self.tempo_conf < 0.5 { conf } else { self.tempo_conf * 0.65 + conf * 0.35 };

        // Parabolic interpolation around best_lag for sub-frame BPM accuracy
        let refined = if best_lag > TEMPO_MIN_LAG && best_lag < TEMPO_MAX_LAG {
            let y0 = scores[best_lag - 1];
            let y1 = scores[best_lag];
            let y2 = scores[best_lag + 1];
            let denom = y0 - 2.0 * y1 + y2;
            if denom.abs() > 1e-9 {
                (best_lag as f32) + (0.5 * (y0 - y2) / denom).clamp(-0.5, 0.5)
            } else {
                best_lag as f32
            }
        } else {
            best_lag as f32
        };

        if conf > 1.32 {
            if self.est_period_frames <= 0.0 || (refined - self.est_period_frames).abs() > self.est_period_frames * 0.14 {
                if conf > 1.60 || self.est_period_frames <= 0.0 {
                    self.est_period_frames = refined;
                }
            } else {
                self.est_period_frames = self.est_period_frames * 0.72 + refined * 0.28;
            }
        }
    }

    #[inline(always)]
    fn finish_analysis_frame(&mut self, mode: i32, sens: i32, strict_rhythm: bool, total_chunk_frames: usize) -> i32 {
        let inv_n = 1.0 / (self.step_in_frame.max(1) as f32);
        let sub_rms = (self.sub_sum_sq * inv_n).sqrt();
        let kick_rms = (self.kick_sum_sq * inv_n).sqrt();
        let snare_rms = (self.snare_sum_sq * inv_n).sqrt();
        let vm_rms = (self.vm_sum_sq * inv_n).sqrt();
        let vs_rms = (self.vs_sum_sq * inv_n).sqrt();

        self.sub_sum_sq = 0.0;
        self.kick_sum_sq = 0.0;
        self.snare_sum_sq = 0.0;
        self.vm_sum_sq = 0.0;
        self.vs_sum_sq = 0.0;

        // Center-focused vocal isolation (Mid - 0.80 * Side), rejecting wide stereo pads/reverb and low bass bleed
        let vox_center = (vm_rms - 0.80 * vs_rms).max(0.0);
        let vox_clarity = vm_rms / (vm_rms + 1.35 * kick_rms + 0.002);
        let vox_level = vox_center * vox_clarity;

        let sub_log = (1.0 + 48.0 * sub_rms).ln();
        let kick_log = (1.0 + 48.0 * kick_rms).ln();
        let snare_log = (1.0 + 40.0 * snare_rms).ln();
        let vox_log = (1.0 + 55.0 * vox_level).ln();

        let (r_band, allow_bass, allow_vocals) = match mode {
            1 => ((kick_log * 0.88 + snare_log * 0.62), true, false),  // full_beat: kick + snare
            2 => (sub_log, true, false),                                // sub_thump: deep 808 sub
            3 => (0.0, false, false),                                   // pulse_bpm: manual metronome
            5 => (0.0, false, true),                                    // vocals: lead vocals & melody
            4 => ((kick_log * 0.92 + snare_log * 0.34), true, true),    // rhythm_hybrid: bass/rhythm + vocals
            _ => (kick_log, true, false),                               // bass_kick: kick & bass rhythm
        };

        // Spectral onset flux for rhythm channel
        self.r_fast += 0.68 * (r_band - self.r_fast);
        let r_base_rate = if r_band > self.r_base { 0.11 } else { 0.24 };
        self.r_base += r_base_rate * (r_band - self.r_base);
        let r_flux = (self.r_fast - self.r_base).max(0.0);
        self.r_flux_avg += 0.015 * (r_flux - self.r_flux_avg);
        self.r_flux_dev += 0.015 * ((r_flux - self.r_flux_avg).abs() - self.r_flux_dev);

        // Spectral onset flux for vocal phrasing channel (slightly slower to reject vibrato buzz)
        self.v_fast += 0.45 * (vox_log - self.v_fast);
        let v_base_rate = if vox_log > self.v_base { 0.075 } else { 0.16 };
        self.v_base += v_base_rate * (vox_log - self.v_base);
        let v_flux = (self.v_fast - self.v_base).max(0.0);
        self.v_flux_avg += 0.012 * (v_flux - self.v_flux_avg);
        self.v_flux_dev += 0.012 * ((v_flux - self.v_flux_avg).abs() - self.v_flux_dev);

        // Feed online autocorrelation tempo tracker with rhythm & gentle vocal energy
        let tempo_signal = if allow_bass {
            r_flux
        } else {
            v_flux * 0.8
        };
        self.rhythm_hist[self.hist_pos] = tempo_signal;
        self.hist_pos = (self.hist_pos + 1) % TEMPO_HIST_LEN;
        if self.hist_filled < TEMPO_HIST_LEN {
            self.hist_filled += 1;
        }
        if self.tempo_eval_countdown > 0 {
            self.tempo_eval_countdown -= 1;
        } else {
            self.tempo_eval_countdown = 20;
            self.update_tempo();
        }

        // Shift 3-frame peak-picking windows
        self.r_w2 = self.r_w1;
        self.r_w1 = self.r_w0;
        self.r_w0 = r_flux;
        self.r_off1 = self.r_off0;
        self.r_off0 = self.bass_peak_off;
        self.r_kind1 = self.r_kind0;
        let is_snare_dom = (mode == 1 || mode == 4) && snare_rms > kick_rms * 1.18;
        self.r_kind0 = if is_snare_dom { BEAT_KIND_SNARE } else { BEAT_KIND_BASS };
        self.r_snare1 = self.r_snare0;
        self.r_snare0 = snare_rms / (kick_rms + 0.005);

        self.v_w2 = self.v_w1;
        self.v_w1 = self.v_w0;
        self.v_w0 = v_flux;
        self.v_off1 = self.v_off0;
        self.v_off0 = self.vox_peak_off;

        self.bass_peak_val = 0.0;
        self.vox_peak_val = 0.0;
        self.step_in_frame = 0;

        let (k_r, min_r_flux, min_bass_gap, k_v, min_v_flux, min_vox_gap, v_min_rms): (f32, f32, u64, f32, f32, u64, f32) = match sens {
            0 => (1.85, 0.048, 30, 2.00, 0.044, 42, 0.020), // low: downbeats & key accents only
            2 => (0.95, 0.018, 17, 1.15, 0.020, 25, 0.010), // high: detailed kicks & vocal phrases
            _ => (1.35, 0.028, 22, 1.50, 0.030, 32, 0.014), // normal: tight musical rhythm sync
        };

        let mut max_strength = 0i32;
        let mut bass_fired_this_frame = false;

        // 1. Evaluate middle frame r_w1 as strict 3-point local peak
        if allow_bass && self.r_w1 >= self.r_w2 && self.r_w1 > self.r_w0 {
            let mut thresh = (self.r_flux_avg + k_r * self.r_flux_dev).max(min_r_flux);
            let gap = self.frame_index.saturating_sub(self.last_bass_frame);
            let mut gap_ok = gap >= min_bass_gap;

            if strict_rhythm && self.tempo_conf > 1.38 && self.est_period_frames >= TEMPO_MIN_LAG as f32 && self.last_bass_frame > 0 {
                let phase = (gap as f32) / self.est_period_frames;
                let near_beat = (phase - phase.round()).abs() <= 0.21 && phase >= 0.78;
                let near_half = (phase - 0.5).abs() <= 0.14;
                if phase < 0.42 {
                    // Too early for rhythm: require huge unmistakable drop accent
                    gap_ok = gap >= min_bass_gap && self.r_w1 > thresh * 2.35;
                } else if near_beat {
                    // On-beat groove lock
                    thresh *= 0.88;
                } else if near_half && (mode == 1 || mode == 4 || sens == 2) {
                    // Half-beat (snare / syncopation) only if prominent enough
                    let half_mult = if sens == 0 { 1.85 } else if self.r_snare1 > 1.1 { 1.15 } else { 1.30 };
                    thresh *= half_mult;
                    gap_ok = gap >= (self.est_period_frames * 0.42).round() as u64 && gap >= min_bass_gap;
                } else if phase < 1.35 {
                    // Off-grid wobble: suppress weak transients
                    thresh *= 1.85;
                }
            }

            if gap_ok && self.r_w1 > thresh {
                let ratio = self.r_w1 / (thresh + 1e-5);
                let norm = ((ratio - 1.0) / 2.2).clamp(0.32, 1.0);
                let strength = (norm * 255.0).round() as i32;
                let off = self.r_off1.min(total_chunk_frames.saturating_sub(1));
                self.push_event(off, strength, self.r_kind1);
                if strength > max_strength {
                    max_strength = strength;
                }
                self.last_bass_frame = self.frame_index;
                bass_fired_this_frame = true;
            }
        }

        // 2. Evaluate center-vocal frame v_w1 as strict 3-point local peak
        if allow_vocals
            && !bass_fired_this_frame
            && vm_rms > v_min_rms
            && vox_clarity > 0.34
            && self.v_w1 >= self.v_w2
            && self.v_w1 > self.v_w0
        {
            let thresh = (self.v_flux_avg + k_v * self.v_flux_dev).max(min_v_flux);
            let v_gap = self.frame_index.saturating_sub(self.last_vocal_frame);
            let b_gap = self.frame_index.saturating_sub(self.last_bass_frame);
            // In hybrid mode, let bass kicks lead the rhythm and bring vocals in cleanly between kicks or on breaks
            let clear_of_bass = mode == 5 || self.last_bass_frame == 0 || b_gap >= 19;

            if clear_of_bass && v_gap >= min_vox_gap && self.v_w1 > thresh {
                let ratio = self.v_w1 / (thresh + 1e-5);
                let cap = if mode == 4 { 188.0 } else { 225.0 };
                let floor = if mode == 4 { 82.0 } else { 96.0 };
                let norm = ((ratio - 1.0) / 2.0).clamp(0.0, 1.0);
                let strength = (floor + norm * (cap - floor)).round() as i32;
                let off = self.v_off1.min(total_chunk_frames.saturating_sub(1));
                self.push_event(off, strength, BEAT_KIND_VOCAL);
                if strength > max_strength {
                    max_strength = strength;
                }
                self.last_vocal_frame = self.frame_index;
            }
        }

        self.frame_index += 1;
        max_strength
    }

    #[inline(always)]
    fn step_sample(
        &mut self,
        mono: f32,
        side: f32,
        sample_offset: usize,
        a_dc: f32,
        a_sub: f32,
        a_kick: f32,
        a_snare: f32,
        a_vox_lo: f32,
        a_vox_hi: f32,
        mode: i32,
        sens: i32,
        strict_rhythm: bool,
        total_chunk_frames: usize,
        max_strength: &mut i32,
    ) {
        self.dc_lp += a_dc * (mono - self.dc_lp);
        let hp = mono - self.dc_lp;

        self.sub_lp1 += a_sub * (hp - self.sub_lp1);
        self.sub_lp2 += a_sub * (self.sub_lp1 - self.sub_lp2);
        let sub_sq = self.sub_lp2 * self.sub_lp2;
        self.sub_sum_sq += sub_sq;

        self.kick_lp1 += a_kick * (hp - self.kick_lp1);
        self.kick_lp2 += a_kick * (self.kick_lp1 - self.kick_lp2);
        let kick_sq = self.kick_lp2 * self.kick_lp2;
        self.kick_sum_sq += kick_sq;
        if kick_sq > self.bass_peak_val {
            self.bass_peak_val = kick_sq;
            self.bass_peak_off = sample_offset;
        }

        self.snare_lp1 += a_snare * (hp - self.snare_lp1);
        self.snare_lp2 += a_snare * (self.snare_lp1 - self.snare_lp2);
        let snare_bp = self.snare_lp2 - self.kick_lp2;
        self.snare_sum_sq += snare_bp * snare_bp;

        // Mid 320-2600 Hz vocal passband
        self.vm_hp1 += a_vox_lo * (mono - self.vm_hp1);
        let vm_h1 = mono - self.vm_hp1;
        self.vm_hp2 += a_vox_lo * (vm_h1 - self.vm_hp2);
        let vm_h2 = vm_h1 - self.vm_hp2;
        self.vm_lp1 += a_vox_hi * (vm_h2 - self.vm_lp1);
        self.vm_lp2 += a_vox_hi * (self.vm_lp1 - self.vm_lp2);
        let vm_sq = self.vm_lp2 * self.vm_lp2;
        self.vm_sum_sq += vm_sq;
        if vm_sq > self.vox_peak_val {
            self.vox_peak_val = vm_sq;
            self.vox_peak_off = sample_offset;
        }

        // Side 320-2600 Hz stereo rejection passband
        self.vs_hp1 += a_vox_lo * (side - self.vs_hp1);
        let vs_h1 = side - self.vs_hp1;
        self.vs_hp2 += a_vox_lo * (vs_h1 - self.vs_hp2);
        let vs_h2 = vs_h1 - self.vs_hp2;
        self.vs_lp1 += a_vox_hi * (vs_h2 - self.vs_lp1);
        self.vs_lp2 += a_vox_hi * (self.vs_lp1 - self.vs_lp2);
        self.vs_sum_sq += self.vs_lp2 * self.vs_lp2;

        self.step_in_frame += 1;
        if self.step_in_frame >= self.frame_steps {
            let hit = self.finish_analysis_frame(mode, sens, strict_rhythm, total_chunk_frames);
            if hit > *max_strength {
                *max_strength = hit;
            }
        }
    }

    pub unsafe fn detect_with(
        &mut self,
        pcm_ptr: *const u8,
        frames: usize,
        channels: usize,
        sample_rate: i32,
        is_float: bool,
        mode: i32,
        sens: i32,
        strict_rhythm: bool,
    ) -> i32 {
        self.pending_len = 0;
        if sample_rate <= 0 || channels == 0 || frames == 0 || mode == 3 {
            return 0;
        }
        let gen = BEAT_CONFIG_GEN.load(Ordering::Relaxed);
        if self.config_gen != gen {
            self.config_gen = gen;
            self.last_bass_frame = 0;
            self.last_vocal_frame = 0;
        }
        if self.sample_rate != sample_rate {
            self.configure(sample_rate);
        }

        let eff_sr = self.eff_sr;
        let a_dc = band_alpha(30.0, eff_sr);
        let a_sub = band_alpha(85.0, eff_sr);
        let a_kick = band_alpha(145.0, eff_sr);
        let a_snare = band_alpha(360.0, eff_sr);
        let a_vox_lo = band_alpha(320.0, eff_sr);
        let a_vox_hi = band_alpha(2600.0, eff_sr);

        const STRIDE: usize = 4;
        let mut f = 0usize;
        let mut max_strength = 0i32;

        if is_float {
            let ptr_f32 = pcm_ptr as *const f32;
            while f + STRIDE <= frames {
                let mut sum_m = 0.0f32;
                let mut sum_s = 0.0f32;
                for s in 0..STRIDE {
                    let idx = (f + s) * channels;
                    let l = ptr::read_unaligned(ptr_f32.add(idx));
                    if channels > 1 {
                        let r = ptr::read_unaligned(ptr_f32.add(idx + 1));
                        sum_m += (l + r) * 0.5;
                        sum_s += (l - r) * 0.5;
                    } else {
                        sum_m += l;
                    }
                }
                self.step_sample(
                    sum_m * 0.25,
                    sum_s * 0.25,
                    f,
                    a_dc, a_sub, a_kick, a_snare, a_vox_lo, a_vox_hi,
                    mode, sens, strict_rhythm, frames, &mut max_strength,
                );
                f += STRIDE;
            }
            if f < frames {
                let rem = frames - f;
                let inv_r = 1.0 / (rem as f32);
                let mut sum_m = 0.0f32;
                let mut sum_s = 0.0f32;
                for s in 0..rem {
                    let idx = (f + s) * channels;
                    let l = ptr::read_unaligned(ptr_f32.add(idx));
                    if channels > 1 {
                        let r = ptr::read_unaligned(ptr_f32.add(idx + 1));
                        sum_m += (l + r) * 0.5;
                        sum_s += (l - r) * 0.5;
                    } else {
                        sum_m += l;
                    }
                }
                self.step_sample(
                    sum_m * inv_r,
                    sum_s * inv_r,
                    f,
                    a_dc, a_sub, a_kick, a_snare, a_vox_lo, a_vox_hi,
                    mode, sens, strict_rhythm, frames, &mut max_strength,
                );
            }
        } else {
            let ptr_i16 = pcm_ptr as *const i16;
            const INV_32768: f32 = 1.0 / 32768.0;
            while f + STRIDE <= frames {
                let mut sum_m = 0.0f32;
                let mut sum_s = 0.0f32;
                for s in 0..STRIDE {
                    let idx = (f + s) * channels;
                    let l = (ptr::read_unaligned(ptr_i16.add(idx)) as f32) * INV_32768;
                    if channels > 1 {
                        let r = (ptr::read_unaligned(ptr_i16.add(idx + 1)) as f32) * INV_32768;
                        sum_m += (l + r) * 0.5;
                        sum_s += (l - r) * 0.5;
                    } else {
                        sum_m += l;
                    }
                }
                self.step_sample(
                    sum_m * 0.25,
                    sum_s * 0.25,
                    f,
                    a_dc, a_sub, a_kick, a_snare, a_vox_lo, a_vox_hi,
                    mode, sens, strict_rhythm, frames, &mut max_strength,
                );
                f += STRIDE;
            }
            if f < frames {
                let rem = frames - f;
                let inv_r = 1.0 / (rem as f32);
                let mut sum_m = 0.0f32;
                let mut sum_s = 0.0f32;
                for s in 0..rem {
                    let idx = (f + s) * channels;
                    let l = (ptr::read_unaligned(ptr_i16.add(idx)) as f32) * INV_32768;
                    if channels > 1 {
                        let r = (ptr::read_unaligned(ptr_i16.add(idx + 1)) as f32) * INV_32768;
                        sum_m += (l + r) * 0.5;
                        sum_s += (l - r) * 0.5;
                    } else {
                        sum_m += l;
                    }
                }
                self.step_sample(
                    sum_m * inv_r,
                    sum_s * inv_r,
                    f,
                    a_dc, a_sub, a_kick, a_snare, a_vox_lo, a_vox_hi,
                    mode, sens, strict_rhythm, frames, &mut max_strength,
                );
            }
        }
        self.chunk_frame_cursor = self.chunk_frame_cursor.wrapping_add(frames);
        max_strength
    }
}

pub struct RustEqualizer {
    channels: usize,
    sample_rate: i32,
    is_float: bool,
    current_gain: [f32; EQ_SLOTS],
    current_preamp: f32,
    a1: [f32; EQ_SLOTS],
    a2: [f32; EQ_SLOTS],
    a3: [f32; EQ_SLOTS],
    m0: [f32; EQ_SLOTS],
    m1: [f32; EQ_SLOTS],
    m2: [f32; EQ_SLOTS],
    active: [usize; EQ_SLOTS],
    running: [bool; EQ_SLOTS],
    state: Vec<f32>,
    frame: Vec<f32>,
    limiter_gain: f32,
    release: f32,
    hold_frames: i32,
    hold_left: i32,
    beat: BeatDetector,
}

impl RustEqualizer {
    pub fn new() -> Self {
        Self {
            channels: 0,
            sample_rate: 0,
            is_float: false,
            current_gain: [0.0; EQ_SLOTS],
            current_preamp: 0.0,
            a1: [0.0; EQ_SLOTS],
            a2: [0.0; EQ_SLOTS],
            a3: [0.0; EQ_SLOTS],
            m0: [0.0; EQ_SLOTS],
            m1: [0.0; EQ_SLOTS],
            m2: [0.0; EQ_SLOTS],
            active: [0; EQ_SLOTS],
            running: [false; EQ_SLOTS],
            state: Vec::new(),
            frame: Vec::new(),
            limiter_gain: 1.0,
            release: 0.0,
            hold_frames: 0,
            hold_left: 0,
            beat: BeatDetector::new(),
        }
    }

    pub fn configure(&mut self, channels: usize, sample_rate: i32, is_float: bool) {
        self.channels = channels;
        self.sample_rate = sample_rate;
        self.is_float = is_float;
        self.state.clear();
        self.state.resize(channels * EQ_SLOTS * 2, 0.0);
        self.frame.clear();
        self.frame.resize(channels, 0.0);
        self.hold_frames = sample_rate / 20;
        self.release = 1.0 - (-1.0f32 / (0.2f32 * sample_rate as f32)).exp();
        self.beat.configure(sample_rate);
    }

    pub fn flush(&mut self, gains: &[f32; EQ_SLOTS], preamp_db: f32) {
        self.state.fill(0.0);
        self.running.fill(false);
        self.limiter_gain = 1.0;
        self.hold_left = 0;
        self.current_gain = *gains;
        self.current_preamp = preamp_db;
        self.beat.flush();
    }

    pub fn reset(&mut self) {
        self.channels = 0;
        self.sample_rate = 0;
        self.state.clear();
        self.frame.clear();
        self.beat.flush();
    }

    #[inline(always)]
    fn settled_flat(&self) -> bool {
        self.current_preamp.abs() < SETTLED_DB
            && self.current_gain.iter().all(|g| g.abs() < SETTLED_DB)
    }

    #[inline(always)]
    fn coefficients(&mut self, i: usize) {
        let a = 10.0f32.powf(self.current_gain[i] / 40.0);
        let max_hz = self.sample_rate as f32 * 0.45;
        let hz = EQ_FREQUENCIES[i].clamp(10.0, max_hz);
        let base = ((PI as f64) * (hz as f64) / (self.sample_rate as f64)).tan() as f32;
        let g: f32;
        let k: f32;
        if i == 0 {
            // Low shelf
            g = base / a.sqrt();
            k = 1.0 / SHELF_Q;
            self.m0[i] = 1.0;
            self.m1[i] = k * (a - 1.0);
            self.m2[i] = a * a - 1.0;
        } else if i == EQ_SLOTS - 1 {
            // High shelf
            g = base * a.sqrt();
            k = 1.0 / SHELF_Q;
            self.m0[i] = a * a;
            self.m1[i] = k * (1.0 - a) * a;
            self.m2[i] = 1.0 - a * a;
        } else {
            // Bell
            g = base;
            k = 1.0 / (BELL_Q * a);
            self.m0[i] = 1.0;
            self.m1[i] = k * (a * a - 1.0);
            self.m2[i] = 0.0;
        }
        let d = 1.0 / (1.0 + g * (g + k));
        self.a1[i] = d;
        self.a2[i] = g * d;
        self.a3[i] = g * g * d;
    }

    #[inline(always)]
    fn prepare(&mut self) -> usize {
        let mut n = 0;
        for i in 0..EQ_SLOTS {
            if self.current_gain[i].abs() >= SETTLED_DB {
                self.coefficients(i);
                self.active[n] = i;
                n += 1;
                self.running[i] = true;
            } else if self.running[i] {
                for c in 0..self.channels {
                    let j = (c * EQ_SLOTS + i) * 2;
                    self.state[j] = 0.0;
                    self.state[j + 1] = 0.0;
                }
                self.running[i] = false;
            }
        }
        n
    }

    #[inline(always)]
    fn section(&mut self, i: usize, c: usize, x: f32) -> f32 {
        let j = (c * EQ_SLOTS + i) * 2;
        let ic1 = unsafe { *self.state.get_unchecked(j) };
        let ic2 = unsafe { *self.state.get_unchecked(j + 1) };
        let v3 = x - ic2;
        let a1 = self.a1[i];
        let a2 = self.a2[i];
        let a3 = self.a3[i];
        let v1 = a1 * ic1 + a2 * v3;
        let v2 = ic2 + a2 * ic1 + a3 * v3;
        unsafe {
            *self.state.get_unchecked_mut(j) = 2.0 * v1 - ic1;
            *self.state.get_unchecked_mut(j + 1) = 2.0 * v2 - ic2;
        }
        self.m0[i] * x + self.m1[i] * v1 + self.m2[i] * v2
    }

    #[inline(always)]
    fn flush_denormals(&mut self, n: usize) {
        for k in 0..n {
            let act = self.active[k];
            for c in 0..self.channels {
                let j = (c * EQ_SLOTS + act) * 2;
                if self.state[j].abs() < 1e-12 {
                    self.state[j] = 0.0;
                }
                if self.state[j + 1].abs() < 1e-12 {
                    self.state[j + 1] = 0.0;
                }
            }
        }
    }

    pub unsafe fn process_direct(
        &mut self,
        in_ptr: *const u8,
        out_ptr: *mut u8,
        frames: usize,
        has_target: bool,
        target_gains: &[f32; EQ_SLOTS],
        preamp_target: f32,
    ) {
        if frames == 0 || self.channels == 0 {
            return;
        }
        let sample_bytes = if self.is_float { 4 } else { 2 };
        let frame_bytes = sample_bytes * self.channels;
        if !has_target && self.settled_flat() {
            if self.running.iter().any(|&r| r) {
                self.state.fill(0.0);
                self.running.fill(false);
            }
            self.limiter_gain = 1.0;
            self.hold_left = 0;
            ptr::copy_nonoverlapping(in_ptr, out_ptr, frames * frame_bytes);
            if BEAT_ENABLED.load(Ordering::Relaxed) {
                self.detect_beats(in_ptr, frames);
            }
            return;
        }

        let channels = self.channels;
        let mut left = frames;
        let mut sample_idx = 0usize;

        if self.is_float {
            let in_f32 = in_ptr as *const f32;
            let out_f32 = out_ptr as *mut f32;
            while left > 0 {
                let block = left.min(GLIDE_FRAMES);
                for i in 0..EQ_SLOTS {
                    let tgt = if has_target { target_gains[i] } else { 0.0 };
                    self.current_gain[i] += (tgt - self.current_gain[i]) * GLIDE_RATE;
                }
                let p_tgt = if has_target { preamp_target } else { 0.0 };
                self.current_preamp += (p_tgt - self.current_preamp) * GLIDE_RATE;
                let n = self.prepare();
                let preamp = 10.0f32.powf(self.current_preamp / 20.0);

                for _ in 0..block {
                    let mut peak = 0.0f32;
                    for c in 0..channels {
                        let mut s = ptr::read_unaligned(in_f32.add(sample_idx + c));
                        for k in 0..n {
                            let band = self.active[k];
                            s = self.section(band, c, s);
                        }
                        s *= preamp;
                        *self.frame.get_unchecked_mut(c) = s;
                        let a = s.abs();
                        if a > peak {
                            peak = a;
                        }
                    }
                    let need = if peak > CEILING { CEILING / peak } else { 1.0 };
                    if peak * self.limiter_gain > CEILING * HOLD_NEAR {
                        self.hold_left = self.hold_frames;
                    } else if self.hold_left > 0 {
                        self.hold_left -= 1;
                    } else {
                        self.limiter_gain += (1.0 - self.limiter_gain) * self.release;
                    }
                    if need < self.limiter_gain {
                        self.limiter_gain = need;
                    }
                    let lg = self.limiter_gain;
                    for c in 0..channels {
                        let s = *self.frame.get_unchecked(c) * lg;
                        ptr::write_unaligned(out_f32.add(sample_idx + c), s);
                    }
                    sample_idx += channels;
                }
                self.flush_denormals(n);
                left -= block;
            }
        } else {
            let in_i16 = in_ptr as *const i16;
            let out_i16 = out_ptr as *mut i16;
            const INV_32768: f32 = 1.0 / 32768.0;
            while left > 0 {
                let block = left.min(GLIDE_FRAMES);
                for i in 0..EQ_SLOTS {
                    let tgt = if has_target { target_gains[i] } else { 0.0 };
                    self.current_gain[i] += (tgt - self.current_gain[i]) * GLIDE_RATE;
                }
                let p_tgt = if has_target { preamp_target } else { 0.0 };
                self.current_preamp += (p_tgt - self.current_preamp) * GLIDE_RATE;
                let n = self.prepare();
                let preamp = 10.0f32.powf(self.current_preamp / 20.0);

                for _ in 0..block {
                    let mut peak = 0.0f32;
                    for c in 0..channels {
                        let raw = ptr::read_unaligned(in_i16.add(sample_idx + c));
                        let mut s = (raw as f32) * INV_32768;
                        for k in 0..n {
                            let band = self.active[k];
                            s = self.section(band, c, s);
                        }
                        s *= preamp;
                        *self.frame.get_unchecked_mut(c) = s;
                        let a = s.abs();
                        if a > peak {
                            peak = a;
                        }
                    }
                    let need = if peak > CEILING { CEILING / peak } else { 1.0 };
                    if peak * self.limiter_gain > CEILING * HOLD_NEAR {
                        self.hold_left = self.hold_frames;
                    } else if self.hold_left > 0 {
                        self.hold_left -= 1;
                    } else {
                        self.limiter_gain += (1.0 - self.limiter_gain) * self.release;
                    }
                    if need < self.limiter_gain {
                        self.limiter_gain = need;
                    }
                    let lg = self.limiter_gain;
                    for c in 0..channels {
                        let s = *self.frame.get_unchecked(c) * lg;
                        ptr::write_unaligned(
                            out_i16.add(sample_idx + c),
                            java_round_to_i16(s * 32768.0),
                        );
                    }
                    sample_idx += channels;
                }
                self.flush_denormals(n);
                left -= block;
            }
        }
        if BEAT_ENABLED.load(Ordering::Relaxed) {
            self.detect_beats(out_ptr as *const u8, frames);
        }
    }

    #[inline(never)]
    pub unsafe fn detect_beats(&mut self, pcm_ptr: *const u8, frames: usize) -> i32 {
        let mode = BEAT_MODE.load(Ordering::Relaxed);
        let sens = BEAT_SENSITIVITY.load(Ordering::Relaxed);
        let strict = BEAT_STRICT_RHYTHM.load(Ordering::Relaxed);
        let max_strength = self.beat.detect_with(
            pcm_ptr,
            frames,
            self.channels,
            self.sample_rate,
            self.is_float,
            mode,
            sens,
            strict,
        );
        if max_strength > 0 {
            let prev = LAST_DETECTED_BEAT.load(Ordering::Relaxed);
            if max_strength > prev {
                LAST_DETECTED_BEAT.store(max_strength, Ordering::Relaxed);
            }
        }
        max_strength
    }

    pub unsafe fn detect_beats_with(
        &mut self,
        pcm_ptr: *const u8,
        frames: usize,
        mode: i32,
        sens: i32,
    ) -> i32 {
        self.beat.detect_with(
            pcm_ptr,
            frames,
            self.channels,
            self.sample_rate,
            self.is_float,
            mode,
            sens,
            true,
        )
    }

    pub unsafe fn detect_beats_with_strict(
        &mut self,
        pcm_ptr: *const u8,
        frames: usize,
        mode: i32,
        sens: i32,
        strict: bool,
    ) -> i32 {
        self.beat.detect_with(
            pcm_ptr,
            frames,
            self.channels,
            self.sample_rate,
            self.is_float,
            mode,
            sens,
            strict,
        )
    }
}

// ============================================================================
// 2. Mid/Side Spatial Stereo Widener + Makeup Gain + Limiter
// ============================================================================

const SPATIAL_SETTLED: f32 = 0.001;

pub struct RustSpatial {
    is_float: bool,
    width: f32,
    limiter_gain: f32,
    release: f32,
}

impl RustSpatial {
    pub fn new() -> Self {
        Self {
            is_float: false,
            width: 1.0,
            limiter_gain: 1.0,
            release: 0.0,
        }
    }

    pub fn configure(&mut self, sample_rate: i32, is_float: bool) {
        self.is_float = is_float;
        self.release = 1.0 - (-1.0f32 / (0.2f32 * sample_rate as f32)).exp();
    }

    pub fn flush(&mut self, target_width: f32) {
        self.width = target_width;
        self.limiter_gain = 1.0;
    }

    pub fn reset(&mut self) {
        self.width = 1.0;
        self.limiter_gain = 1.0;
    }

    #[inline(always)]
    fn makeup(width: f32) -> f32 {
        1.0 / (1.0 + (width - 1.0) * 0.25)
    }

    pub unsafe fn process_direct(
        &mut self,
        in_ptr: *const u8,
        out_ptr: *mut u8,
        frames: usize,
        target: f32,
    ) {
        if frames == 0 {
            return;
        }
        let frame_bytes = if self.is_float { 8 } else { 4 };
        if target == 1.0
            && (self.width - 1.0).abs() < SPATIAL_SETTLED
            && self.limiter_gain > 1.0 - SPATIAL_SETTLED
        {
            self.width = 1.0;
            self.limiter_gain = 1.0;
            ptr::copy_nonoverlapping(in_ptr, out_ptr, frames * frame_bytes);
            return;
        }

        let mut left = frames;
        let mut sample_idx = 0usize;

        if self.is_float {
            let in_f32 = in_ptr as *const f32;
            let out_f32 = out_ptr as *mut f32;
            while left > 0 {
                let block = left.min(GLIDE_FRAMES);
                self.width += (target - self.width) * GLIDE_RATE;
                if (target - self.width).abs() < SPATIAL_SETTLED {
                    self.width = target;
                }
                let unwinding = self.width == 1.0;
                if unwinding {
                    self.limiter_gain += (1.0 - self.limiter_gain) * GLIDE_RATE;
                }
                let gain = Self::makeup(self.width);
                let w = self.width;
                for _ in 0..block {
                    let l = ptr::read_unaligned(in_f32.add(sample_idx));
                    let r = ptr::read_unaligned(in_f32.add(sample_idx + 1));
                    let mid = (l + r) * 0.5;
                    let side = (l - r) * 0.5 * w;
                    let mut out_l = (mid + side) * gain;
                    let mut out_r = (mid - side) * gain;
                    if !unwinding {
                        let peak = out_l.abs().max(out_r.abs());
                        self.limiter_gain += (1.0 - self.limiter_gain) * self.release;
                        if peak * self.limiter_gain > CEILING {
                            self.limiter_gain = CEILING / peak;
                        }
                    }
                    out_l *= self.limiter_gain;
                    out_r *= self.limiter_gain;
                    ptr::write_unaligned(out_f32.add(sample_idx), out_l);
                    ptr::write_unaligned(out_f32.add(sample_idx + 1), out_r);
                    sample_idx += 2;
                }
                left -= block;
            }
        } else {
            let in_i16 = in_ptr as *const i16;
            let out_i16 = out_ptr as *mut i16;
            const INV_32768: f32 = 1.0 / 32768.0;
            while left > 0 {
                let block = left.min(GLIDE_FRAMES);
                self.width += (target - self.width) * GLIDE_RATE;
                if (target - self.width).abs() < SPATIAL_SETTLED {
                    self.width = target;
                }
                let unwinding = self.width == 1.0;
                if unwinding {
                    self.limiter_gain += (1.0 - self.limiter_gain) * GLIDE_RATE;
                }
                let gain = Self::makeup(self.width);
                let w = self.width;
                for _ in 0..block {
                    let l = (ptr::read_unaligned(in_i16.add(sample_idx)) as f32) * INV_32768;
                    let r = (ptr::read_unaligned(in_i16.add(sample_idx + 1)) as f32) * INV_32768;
                    let mid = (l + r) * 0.5;
                    let side = (l - r) * 0.5 * w;
                    let mut out_l = (mid + side) * gain;
                    let mut out_r = (mid - side) * gain;
                    if !unwinding {
                        let peak = out_l.abs().max(out_r.abs());
                        self.limiter_gain += (1.0 - self.limiter_gain) * self.release;
                        if peak * self.limiter_gain > CEILING {
                            self.limiter_gain = CEILING / peak;
                        }
                    }
                    out_l *= self.limiter_gain;
                    out_r *= self.limiter_gain;
                    ptr::write_unaligned(
                        out_i16.add(sample_idx),
                        java_round_to_i16(out_l * 32768.0),
                    );
                    ptr::write_unaligned(
                        out_i16.add(sample_idx + 1),
                        java_round_to_i16(out_r * 32768.0),
                    );
                    sample_idx += 2;
                }
                left -= block;
            }
        }
    }
}

// ============================================================================
// 3. MP4 Widevine PSSH Box Scanner in Rust
// ============================================================================

const WIDEVINE_SYSTEM_ID: [u8; 16] = [
    0xed, 0xef, 0x8b, 0xa9, 0x79, 0xd6, 0x4a, 0xce, 0xa3, 0xc8, 0x27, 0xdc, 0xd5, 0x1d, 0x21, 0xed,
];

fn scan_mp4_widevine_pssh(data: &[u8]) -> Option<&[u8]> {
    let mut at = 0usize;
    let to = data.len();
    while at + 8 <= to {
        let size = u32::from_be_bytes([data[at], data[at + 1], data[at + 2], data[at + 3]]) as usize;
        if size < 8 || at + size > to {
            return None;
        }
        let box_type = &data[at + 4..at + 8];
        if box_type == b"moov" {
            if let Some(found) = scan_mp4_widevine_pssh(&data[at + 8..at + size]) {
                return Some(found);
            }
        } else if box_type == b"pssh" && size >= 28 && data[at + 12..at + 28] == WIDEVINE_SYSTEM_ID {
            return Some(&data[at..at + size]);
        }
        at += size;
    }
    None
}

// ============================================================================
// 4. JNI Exports for com.music.spotui.rust.DanyFyRustAudio
// ============================================================================

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeVersion(
    env: JNIEnv,
    _class: jclass,
) -> jstring {
    let ver = b"danyfy-rust-audio 1.0.0 (LTO/SIMD native engine)\0";
    jni_new_string_utf(env, ver.as_ptr())
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeBoostAudioThread(
    _env: JNIEnv,
    _class: jclass,
) -> jint {
    setpriority(PRIO_PROCESS, 0, ANDROID_PRIORITY_URGENT_AUDIO)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeEqCreate(
    _env: JNIEnv,
    _class: jclass,
) -> jlong {
    Box::into_raw(Box::new(RustEqualizer::new())) as jlong
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeEqDestroy(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut RustEqualizer));
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeEqConfigure(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
    channels: jint,
    sample_rate: jint,
    is_float: jboolean,
) {
    if handle == 0 {
        return;
    }
    let eq = &mut *(handle as *mut RustEqualizer);
    eq.configure(channels as usize, sample_rate, is_float != JNI_FALSE);
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeEqFlush(
    env: JNIEnv,
    _class: jclass,
    handle: jlong,
    gains_arr: jfloatArray,
    preamp_db: jfloat,
) {
    if handle == 0 {
        return;
    }
    let eq = &mut *(handle as *mut RustEqualizer);
    let mut gains = [0.0f32; EQ_SLOTS];
    if !gains_arr.is_null() {
        let len = (jni_get_array_length(env, gains_arr) as usize).min(EQ_SLOTS);
        jni_get_float_array_region(env, gains_arr, 0, len as jsize, gains.as_mut_ptr());
    }
    eq.flush(&gains, preamp_db);
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeEqReset(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let eq = &mut *(handle as *mut RustEqualizer);
    eq.reset();
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeEqProcessDirect(
    env: JNIEnv,
    _class: jclass,
    handle: jlong,
    in_buf: jobject,
    in_pos: jint,
    out_buf: jobject,
    out_pos: jint,
    frames: jint,
    has_target: jboolean,
    gains_arr: jfloatArray,
    preamp_target: jfloat,
) -> jboolean {
    if handle == 0 || frames <= 0 {
        return JNI_FALSE;
    }
    let in_base = jni_get_direct_buffer_address(env, in_buf);
    let out_base = jni_get_direct_buffer_address(env, out_buf);
    if in_base.is_null() || out_base.is_null() {
        return JNI_FALSE;
    }
    let eq = &mut *(handle as *mut RustEqualizer);
    let mut gains = [0.0f32; EQ_SLOTS];
    if has_target != JNI_FALSE && !gains_arr.is_null() {
        let len = (jni_get_array_length(env, gains_arr) as usize).min(EQ_SLOTS);
        jni_get_float_array_region(env, gains_arr, 0, len as jsize, gains.as_mut_ptr());
    }
    eq.process_direct(
        in_base.add(in_pos as usize),
        out_base.add(out_pos as usize),
        frames as usize,
        has_target != JNI_FALSE,
        &gains,
        preamp_target,
    );
    JNI_TRUE
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeSpatialCreate(
    _env: JNIEnv,
    _class: jclass,
) -> jlong {
    Box::into_raw(Box::new(RustSpatial::new())) as jlong
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeSpatialDestroy(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut RustSpatial));
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeSpatialConfigure(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
    sample_rate: jint,
    is_float: jboolean,
) {
    if handle == 0 {
        return;
    }
    let sp = &mut *(handle as *mut RustSpatial);
    sp.configure(sample_rate, is_float != JNI_FALSE);
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeSpatialFlush(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
    target_width: jfloat,
) {
    if handle == 0 {
        return;
    }
    let sp = &mut *(handle as *mut RustSpatial);
    sp.flush(target_width);
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeSpatialReset(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let sp = &mut *(handle as *mut RustSpatial);
    sp.reset();
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeSpatialProcessDirect(
    env: JNIEnv,
    _class: jclass,
    handle: jlong,
    in_buf: jobject,
    in_pos: jint,
    out_buf: jobject,
    out_pos: jint,
    frames: jint,
    target_width: jfloat,
) -> jboolean {
    if handle == 0 || frames <= 0 {
        return JNI_FALSE;
    }
    let in_base = jni_get_direct_buffer_address(env, in_buf);
    let out_base = jni_get_direct_buffer_address(env, out_buf);
    if in_base.is_null() || out_base.is_null() {
        return JNI_FALSE;
    }
    let sp = &mut *(handle as *mut RustSpatial);
    sp.process_direct(
        in_base.add(in_pos as usize),
        out_base.add(out_pos as usize),
        frames as usize,
        target_width,
    );
    JNI_TRUE
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeExtractWidevinePssh(
    env: JNIEnv,
    _class: jclass,
    init_bytes: jbyteArray,
) -> jbyteArray {
    if init_bytes.is_null() {
        return ptr::null_mut();
    }
    let len = jni_get_array_length(env, init_bytes) as usize;
    if len < 28 || len > 1024 * 1024 {
        return ptr::null_mut();
    }
    let mut buf = vec![0u8; len];
    jni_get_byte_array_region(env, init_bytes, 0, len as jsize, buf.as_mut_ptr() as *mut jbyte);
    if let Some(pssh) = scan_mp4_widevine_pssh(&buf) {
        let out = jni_new_byte_array(env, pssh.len() as jsize);
        if !out.is_null() {
            jni_set_byte_array_region(
                env,
                out,
                0,
                pssh.len() as jsize,
                pssh.as_ptr() as *const jbyte,
            );
        }
        out
    } else {
        ptr::null_mut()
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeConfigureBeatDetector(
    _env: JNIEnv,
    _class: jclass,
    enabled: jboolean,
    mode: jint,
    sensitivity: jint,
    strict_rhythm: jboolean,
) {
    BEAT_ENABLED.store(enabled != JNI_FALSE, Ordering::Relaxed);
    BEAT_MODE.store(mode, Ordering::Relaxed);
    BEAT_SENSITIVITY.store(sensitivity, Ordering::Relaxed);
    BEAT_STRICT_RHYTHM.store(strict_rhythm != JNI_FALSE, Ordering::Relaxed);
    BEAT_CONFIG_GEN.fetch_add(1, Ordering::Relaxed);
    if enabled == JNI_FALSE {
        LAST_DETECTED_BEAT.store(0, Ordering::Relaxed);
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeDrainBeatEvents(
    env: JNIEnv,
    _class: jclass,
    handle: jlong,
    out_events: jlongArray,
) -> jint {
    if handle == 0 || out_events.is_null() {
        return 0;
    }
    let eq = &mut *(handle as *mut RustEqualizer);
    if eq.beat.pending_len == 0 {
        return 0;
    }
    let cap = (jni_get_array_length(env, out_events) as usize).min(MAX_PENDING_BEATS);
    if cap == 0 {
        return 0;
    }
    let mut tmp = [0i64; MAX_PENDING_BEATS];
    let count = eq.beat.drain_into(&mut tmp[..cap]);
    if count > 0 {
        jni_set_long_array_region(env, out_events, 0, count as jsize, tmp.as_ptr());
    }
    count as jint
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativePollBeat(
    _env: JNIEnv,
    _class: jclass,
) -> jint {
    LAST_DETECTED_BEAT.swap(0, Ordering::Relaxed)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeDetectBeatsDirect(
    env: JNIEnv,
    _class: jclass,
    handle: jlong,
    buf: jobject,
    pos: jint,
    frames: jint,
) -> jint {
    if handle == 0 || frames <= 0 || !BEAT_ENABLED.load(Ordering::Relaxed) {
        return 0;
    }
    let base = jni_get_direct_buffer_address(env, buf);
    if base.is_null() {
        return 0;
    }
    let eq = &mut *(handle as *mut RustEqualizer);
    eq.detect_beats(base.add(pos as usize), frames as usize)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_danyfy_engine_android_DanyFyRustBridge_nativeBoostAudioThread(
    _env: JNIEnv,
    _class: jclass,
) -> jint {
    setpriority(PRIO_PROCESS, 0, ANDROID_PRIORITY_URGENT_AUDIO)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_danyfy_engine_android_DanyFyRustBridge_nativeExtractWidevinePssh(
    env: JNIEnv,
    class: jclass,
    init_bytes: jbyteArray,
) -> jbyteArray {
    Java_com_music_spotui_rust_DanyFyRustAudio_nativeExtractWidevinePssh(env, class, init_bytes)
}

#[cfg(test)]
mod beat_tests {
    use super::*;

    fn synth_kick_sample(t_in_beat: f32) -> f32 {
        if t_in_beat >= 0.14 {
            return 0.0;
        }
        // Decaying 110Hz -> 48Hz kick punch
        let freq = 48.0 + 75.0 * (-t_in_beat * 35.0).exp();
        let env = (-t_in_beat * 20.0).exp();
        (2.0 * std::f32::consts::PI * freq * t_in_beat).sin() * env * 0.72
    }

    fn synth_vocal_phrase(t: f32) -> f32 {
        // Center-focused harmonic vowel triad (420 Hz + 840 Hz + 1260 Hz)
        (2.0 * PI * 420.0 * t).sin() * 0.22
            + (2.0 * PI * 840.0 * t).sin() * 0.14
            + (2.0 * PI * 1260.0 * t).sin() * 0.08
    }

    fn unpack(ev: i64) -> (usize, i32, i32, f32) {
        let off = (ev & 0xFF_FFFF) as usize;
        let strength = ((ev >> 24) & 0xFF) as i32;
        let kind = ((ev >> 32) & 0xF) as i32;
        let bpm = (((ev >> 36) & 0xFFF) as f32) * 0.1;
        (off, strength, kind, bpm)
    }

    #[test]
    fn detects_kicks_over_continuous_compressed_bass() {
        let sr = 44100usize;
        let mut eq = RustEqualizer::new();
        eq.configure(2, sr as i32, false);
        eq.flush(&[0.0; EQ_SLOTS], 0.0);

        // Warm up with 1.0s steady bassbed, then 2.0s @ 120 BPM (4 kicks at 0.25s, 0.75s, 1.25s, 1.75s)
        let warmup_frames = sr;
        let total_frames = sr * 2;
        let mut warmup = Vec::with_capacity(warmup_frames * 2);
        for i in 0..warmup_frames {
            let t = i as f32 / sr as f32;
            let ramp = (t / 0.35).min(1.0);
            let s = ((2.0 * std::f32::consts::PI * 55.0 * t).sin() * 0.18 * ramp * 32767.0) as i16;
            warmup.push(s);
            warmup.push(s);
        }
        for chunk in warmup.chunks(2048 * 2) {
            unsafe {
                eq.detect_beats_with(chunk.as_ptr() as *const u8, chunk.len() / 2, 0, 1);
            }
        }

        let mut pcm = Vec::with_capacity(total_frames * 2);
        for i in 0..total_frames {
            let t = i as f32 / sr as f32;
            let bass_bed = (2.0 * std::f32::consts::PI * 55.0 * t).sin() * 0.18;
            let phase = (t - 0.25).rem_euclid(0.5);
            let kick = if t >= 0.25 { synth_kick_sample(phase) } else { 0.0 };
            let s = ((bass_bed + kick).clamp(-1.0, 1.0) * 32767.0) as i16;
            pcm.push(s);
            pcm.push(s);
        }

        let mut detected = 0;
        let mut buf = [0i64; MAX_PENDING_BEATS];
        for chunk in pcm.chunks(2048 * 2) {
            unsafe {
                eq.detect_beats_with(chunk.as_ptr() as *const u8, chunk.len() / 2, 0, 1);
            }
            let n = eq.beat.drain_into(&mut buf);
            for ev in &buf[..n] {
                let (off, str_val, kind, _) = unpack(*ev);
                assert!(off < chunk.len() / 2);
                assert!(str_val > 0);
                assert_eq!(kind, BEAT_KIND_BASS);
                detected += 1;
            }
        }
        assert!(detected >= 3 && detected <= 5, "expected ~4 kick beats, got {detected}");
    }

    #[test]
    fn silence_never_triggers_beats() {
        let mut eq = RustEqualizer::new();
        eq.configure(2, 48000, true);
        eq.flush(&[0.0; EQ_SLOTS], 0.0);

        let silence = vec![0.0f32; 48000 * 2];
        for chunk in silence.chunks(1024 * 2) {
            let hit = unsafe { eq.detect_beats_with(chunk.as_ptr() as *const u8, chunk.len() / 2, 4, 2) };
            assert_eq!(hit, 0);
        }
    }

    #[test]
    fn steady_sub_tone_does_not_spam_after_initial_transient() {
        let sr = 48000usize;
        let mut eq = RustEqualizer::new();
        eq.configure(2, sr as i32, true);
        eq.flush(&[0.0; EQ_SLOTS], 0.0);

        let mut tone = Vec::with_capacity(sr * 2 * 2);
        for i in 0..(sr * 2) {
            let t = i as f32 / sr as f32;
            let s = (2.0 * std::f32::consts::PI * 60.0 * t).sin() * 0.25;
            tone.push(s);
            tone.push(s);
        }
        let mut post_warmup_hits = 0;
        for (idx, chunk) in tone.chunks(1024 * 2).enumerate() {
            let hit = unsafe { eq.detect_beats_with(chunk.as_ptr() as *const u8, chunk.len() / 2, 0, 1) };
            if idx > 20 && hit > 0 {
                post_warmup_hits += 1;
            }
        }
        assert_eq!(post_warmup_hits, 0, "steady tone caused {post_warmup_hits} spurious triggers");
    }

    #[test]
    fn center_vocal_phrases_detect_vocals_and_reject_wide_stereo_synth() {
        let sr = 48000usize;
        let mut eq = RustEqualizer::new();
        eq.configure(2, sr as i32, true);
        eq.flush(&[0.0; EQ_SLOTS], 0.0);

        // 2.0s of wide stereo pad only (L = +x, R = -x) at 600 Hz -> zero center vocal hits
        let mut stereo_only = Vec::with_capacity(sr * 2 * 2);
        for i in 0..(sr * 2) {
            let t = i as f32 / sr as f32;
            let env = if (t % 0.5) < 0.25 { 0.35 } else { 0.05 };
            let x = (2.0 * PI * 600.0 * t).sin() * env;
            stereo_only.push(x);
            stereo_only.push(-x);
        }
        let mut wide_hits = 0;
        for (idx, chunk) in stereo_only.chunks(1024 * 2).enumerate() {
            let hit = unsafe { eq.detect_beats_with(chunk.as_ptr() as *const u8, chunk.len() / 2, 5, 1) };
            if idx > 5 && hit > 0 {
                wide_hits += 1;
            }
        }
        assert_eq!(wide_hits, 0, "wide stereo pad triggered {wide_hits} false vocal hits");

        // Now reset and feed 3 clean center-panned vocal phrase entries at t=0.4s, 1.1s, 1.8s
        eq.flush(&[0.0; EQ_SLOTS], 0.0);
        let mut vox_pcm = Vec::with_capacity((sr * 5 / 2) * 2);
        for i in 0..(sr * 5 / 2) {
            let t = i as f32 / sr as f32;
            let phrase_env = if (0.40..0.75).contains(&t) || (1.10..1.45).contains(&t) || (1.80..2.15).contains(&t) {
                1.0
            } else {
                0.0
            };
            let v = synth_vocal_phrase(t) * phrase_env;
            vox_pcm.push(v);
            vox_pcm.push(v);
        }
        let mut vocal_events = 0;
        let mut buf = [0i64; MAX_PENDING_BEATS];
        for chunk in vox_pcm.chunks(1024 * 2) {
            unsafe {
                eq.detect_beats_with(chunk.as_ptr() as *const u8, chunk.len() / 2, 5, 1);
            }
            let n = eq.beat.drain_into(&mut buf);
            for ev in &buf[..n] {
                let (_, _, kind, _) = unpack(*ev);
                assert_eq!(kind, BEAT_KIND_VOCAL);
                vocal_events += 1;
            }
        }
        assert!(vocal_events >= 2 && vocal_events <= 5, "expected ~3 vocal phrase triggers without spamming, got {vocal_events}");
    }

    #[test]
    fn rhythm_hybrid_separates_bass_kicks_and_vocal_phrases_without_spam() {
        let sr = 44100usize;
        let mut eq = RustEqualizer::new();
        eq.configure(2, sr as i32, false);
        eq.flush(&[0.0; EQ_SLOTS], 0.0);

        // 4 seconds: first 2s steady 120 BPM kicks (every 0.5s), then 2s vocal verse with no kicks
        let total = sr * 4;
        let mut pcm = Vec::with_capacity(total * 2);
        for i in 0..total {
            let t = i as f32 / sr as f32;
            let kick = if t < 2.0 {
                let ph = (t - 0.15).rem_euclid(0.5);
                if t >= 0.15 { synth_kick_sample(ph) } else { 0.0 }
            } else {
                0.0
            };
            let vocal = if (2.30..2.65).contains(&t) || (3.10..3.45).contains(&t) {
                synth_vocal_phrase(t)
            } else {
                0.0
            };
            let s = ((kick + vocal).clamp(-1.0, 1.0) * 32767.0) as i16;
            pcm.push(s);
            pcm.push(s);
        }

        let mut bass_hits = 0;
        let mut vocal_hits = 0;
        let mut buf = [0i64; MAX_PENDING_BEATS];
        for chunk in pcm.chunks(2048 * 2) {
            unsafe {
                eq.detect_beats_with(chunk.as_ptr() as *const u8, chunk.len() / 2, 4, 1);
            }
            let n = eq.beat.drain_into(&mut buf);
            for ev in &buf[..n] {
                let (_, _, kind, _) = unpack(*ev);
                if kind == BEAT_KIND_BASS || kind == BEAT_KIND_SNARE {
                    bass_hits += 1;
                } else if kind == BEAT_KIND_VOCAL {
                    vocal_hits += 1;
                }
            }
        }
        assert!(bass_hits >= 3 && bass_hits <= 5, "expected ~4 bass kicks, got {bass_hits}");
        assert!(vocal_hits >= 1 && vocal_hits <= 3, "expected ~2 vocal entries, got {vocal_hits}");
    }
}

// ============================================================================
// Perceptual OKLab Artwork Palette Extractor + Separable Fast Stack Blur
// ============================================================================

#[inline(always)]
fn srgb_to_linear_channel(c: u8) -> f32 {
    let s = (c as f32) * (1.0 / 255.0);
    if s <= 0.04045 {
        s * (1.0 / 12.92)
    } else {
        ((s + 0.055) * (1.0 / 1.055)).powf(2.4)
    }
}

#[inline(always)]
fn linear_rgb_to_oklab(r: f32, g: f32, b: f32) -> (f32, f32, f32) {
    let l = (0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b).max(0.0).cbrt();
    let m = (0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b).max(0.0).cbrt();
    let s = (0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b).max(0.0).cbrt();
    (
        0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
        1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
        0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
    )
}

#[inline(always)]
fn rgb_to_hsl(r: f32, g: f32, b: f32) -> (f32, f32, f32) {
    let max_c = r.max(g).max(b);
    let min_c = r.min(g).min(b);
    let l = 0.5 * (max_c + min_c);
    let d = max_c - min_c;
    if d < 1e-5 {
        return (0.0, 0.0, l);
    }
    let s = d / (1.0 - (2.0 * l - 1.0).abs()).max(1e-5);
    let mut h = if (max_c - r).abs() < 1e-6 {
        (g - b) / d + if g < b { 6.0 } else { 0.0 }
    } else if (max_c - g).abs() < 1e-6 {
        (b - r) / d + 2.0
    } else {
        (r - g) / d + 4.0
    };
    h *= 60.0;
    (h.rem_euclid(360.0), s.clamp(0.0, 1.0), l.clamp(0.0, 1.0))
}

#[inline(always)]
fn readable_under_white_argb(argb: i32) -> i32 {
    let r = ((argb >> 16) & 0xFF) as f32;
    let g = ((argb >> 8) & 0xFF) as f32;
    let b = (argb & 0xFF) as f32;
    let mut best = argb | (0xFF << 24);
    for step in 0..=16 {
        let t = (step as f32) * 0.05;
        let k = 1.0 - t;
        let mr = (r * k).round().clamp(0.0, 255.0) as u8;
        let mg = (g * k).round().clamp(0.0, 255.0) as u8;
        let mb = (b * k).round().clamp(0.0, 255.0) as u8;
        let lum = 0.2126 * srgb_to_linear_channel(mr)
            + 0.7152 * srgb_to_linear_channel(mg)
            + 0.0722 * srgb_to_linear_channel(mb);
        best = (0xFF << 24) | ((mr as i32) << 16) | ((mg as i32) << 8) | (mb as i32);
        if lum <= 0.14 {
            break;
        }
    }
    best
}

#[derive(Clone, Copy)]
struct ColorCandidate {
    argb: i32,
    count: u32,
    reg: [u32; 4],
    bot_reg: [u32; 2],
    chroma: f32,
    hsl_h: f32,
    hsl_s: f32,
    hsl_l: f32,
    score: f32,
}

/// Neutral dark fallback: no invented hue. A cover that cannot be read leaves a graphite mesh,
/// never the stock purple/blue that made unloaded or neutral artwork look unrelated.
const FALLBACK_PALETTE: [i32; 6] = [
    0xFF17171Au32 as i32,
    0xFF232326u32 as i32,
    0xFF101013u32 as i32,
    0xFF2E2E33u32 as i32,
    0xFF141417u32 as i32,
    0xFF2A2A30u32 as i32,
];

/// Hue bins for the artwork's identity set (24 × 15°).
const HUE_BINS: usize = 24;
/// A hue bin is part of the identity set at this share of the colourful pixel weight.
const IDENTITY_SHARE: f32 = 0.07;
/// Hue distance within which a candidate counts as the artwork's own colour family.
const HUE_COHERENCE_DEG: f32 = 22.0;
/// Minimum share of sampled pixels for a cell to lead a quadrant on its own.
const PROMINENCE_SHARE: f32 = 0.015;
/// How strongly a cell below the prominence floor is discounted (it can still win a quadrant
/// where every cell is a small gradient step, but only after the prominent cells are considered).
const PROMINENCE_PENALTY: f32 = 0.10;
/// How strongly a chromatic cell outside every identity hue is discounted.
const OUTLIER_PENALTY: f32 = 0.05;
/// Cells this high in the global score ranking skip the prominence share floor.
const TOP_SCORE_CELLS: usize = 8;

#[inline(always)]
fn hue_distance(a: f32, b: f32) -> f32 {
    let d = (a - b).rem_euclid(360.0);
    d.min(360.0 - d)
}

/// Extracts `[mesh0, mesh1, mesh2, mesh3, darkTint, mutedAccent]` from ARGB pixels in one pass.
pub fn extract_artwork_colors(pixels: &[i32]) -> [i32; 6] {
    if pixels.is_empty() {
        return FALLBACK_PALETTE;
    }
    let side = (pixels.len() as f32).sqrt().round() as usize;
    if side > 0 && side * side == pixels.len() {
        extract_artwork_colors_grid(pixels, side, side)
    } else {
        extract_artwork_colors_grid(pixels, pixels.len(), 1)
    }
}

#[inline(always)]
fn candidate_region_weight(c: &ColorCandidate, local_count: u32) -> f32 {
    if local_count == 0 {
        return 0.0;
    }
    let extreme_penalty = if c.hsl_l > 0.88 && c.chroma < 0.06 {
        0.12
    } else if c.hsl_l < 0.06 && c.chroma < 0.04 {
        0.22
    } else {
        1.0
    };
    (local_count as f32) * (0.45 + 2.35 * c.chroma) * extreme_penalty
}

/// Spatial Apple-Music-style palette extractor: samples `(mesh0=TL, mesh1=TR, mesh2=BR, mesh3=BL)`
/// directly from the cover's quadrants with extra weight on the bottom edge strip so bottom
/// player/Canvas fades seamlessly continue the lower artwork color without outlier hues.
pub fn extract_artwork_colors_grid(pixels: &[i32], width: usize, height: usize) -> [i32; 6] {
    let total = pixels.len().min(width.saturating_mul(height));
    if total == 0 || width == 0 || height == 0 {
        return FALLBACK_PALETTE;
    }

    // 12-bit color cube (4 bits/channel -> 4096 cells). Sparse tracking avoids clearing/scanning blanks.
    const BUCKETS: usize = 4096;
    let mut counts = vec![0u32; BUCKETS];
    let mut reg_counts = vec![[0u32; 4]; BUCKETS];
    let mut bot_reg_counts = vec![[0u32; 2]; BUCKETS];
    let mut sum_r = vec![0u32; BUCKETS];
    let mut sum_g = vec![0u32; BUCKETS];
    let mut sum_b = vec![0u32; BUCKETS];
    let mut occupied: Vec<u16> = Vec::with_capacity(256);

    let step = if total <= 4096 {
        1usize
    } else {
        (((total / 4096) as f32).sqrt().floor() as usize).max(1)
    };
    let half_w = width / 2;
    let half_h = height / 2;
    let bot_band_y = (height * 70) / 100;

    let mut y = 0usize;
    while y < height {
        let row_off = y * width;
        if row_off >= total {
            break;
        }
        let is_bottom_half = y >= half_h;
        let is_bottom_edge = y >= bot_band_y;
        let mut x = 0usize;
        while x < width {
            let i = row_off + x;
            if i >= total {
                break;
            }
            let px = pixels[i];
            let a = (px >> 24) & 0xFF;
            if a >= 16 {
                let r = ((px >> 16) & 0xFF) as u32;
                let g = ((px >> 8) & 0xFF) as u32;
                let b = (px & 0xFF) as u32;
                let idx = ((((r >> 4) & 0xF) << 8) | (((g >> 4) & 0xF) << 4) | ((b >> 4) & 0xF)) as usize;
                if counts[idx] == 0 {
                    occupied.push(idx as u16);
                }
                counts[idx] += 1;
                let right = x >= half_w;
                let q = match (is_bottom_half, right) {
                    (false, false) => 0usize, // Top-Left
                    (false, true) => 1usize,  // Top-Right
                    (true, true) => 2usize,   // Bottom-Right (MeshAnchor 2)
                    (true, false) => 3usize,  // Bottom-Left  (MeshAnchor 3)
                };
                reg_counts[idx][q] += 1;
                if is_bottom_edge {
                    bot_reg_counts[idx][if right { 0 } else { 1 }] += 1;
                }
                sum_r[idx] += r;
                sum_g[idx] += g;
                sum_b[idx] += b;
            }
            x += step;
        }
        y += step;
    }

    if occupied.is_empty() {
        return FALLBACK_PALETTE;
    }

    let mut all: Vec<ColorCandidate> = Vec::with_capacity(occupied.len());
    for &cell in &occupied {
        let idx = cell as usize;
        let cnt = counts[idx];
        let r8 = ((sum_r[idx] + cnt / 2) / cnt).min(255) as u8;
        let g8 = ((sum_g[idx] + cnt / 2) / cnt).min(255) as u8;
        let b8 = ((sum_b[idx] + cnt / 2) / cnt).min(255) as u8;
        let lr = srgb_to_linear_channel(r8);
        let lg = srgb_to_linear_channel(g8);
        let lb = srgb_to_linear_channel(b8);
        let (_ok_l, ok_a, ok_b) = linear_rgb_to_oklab(lr, lg, lb);
        let chroma = (ok_a * ok_a + ok_b * ok_b).sqrt();
        let (hsl_h, hsl_s, hsl_l) = rgb_to_hsl(r8 as f32 / 255.0, g8 as f32 / 255.0, b8 as f32 / 255.0);
        let argb = (0xFF << 24) | ((r8 as i32) << 16) | ((g8 as i32) << 8) | (b8 as i32);
        let extremeness = if hsl_l > 0.88 && chroma < 0.06 {
            0.15
        } else if hsl_l < 0.06 && chroma < 0.04 {
            0.25
        } else {
            1.0
        };
        let score = (cnt as f32) * (0.45 + 2.4 * chroma) * extremeness;
        all.push(ColorCandidate {
            argb,
            count: cnt,
            reg: reg_counts[idx],
            bot_reg: bot_reg_counts[idx],
            chroma,
            hsl_h,
            hsl_s,
            hsl_l,
            score,
        });
    }

    all.sort_unstable_by(|a, b| b.score.total_cmp(&a.score));

    // The artwork's identity: which hue families actually make up the cover. A vivid detail
    // (a green reflection, a logo, a leaf) can hold a strong cell score while covering a few
    // percent of the art; without this, that sliver sets a mesh blob and the whole backdrop reads
    // as the wrong colour family. Hues below the share floor are kept only as minor support.
    let sampled: u32 = all.iter().map(|c| c.count).sum();
    let mut hue_weight = [0f32; HUE_BINS];
    let mut colourful_weight = 0f32;
    for c in &all {
        if c.chroma >= 0.025 && (0.08..=0.90).contains(&c.hsl_l) {
            let w = c.count as f32 * (0.6 + c.chroma);
            hue_weight[(c.hsl_h / 15.0) as usize % HUE_BINS] += w;
            colourful_weight += w;
        }
    }
    let mut identity_bins = [false; HUE_BINS];
    if colourful_weight > 0.0 {
        let top_bin = (0..HUE_BINS)
            .max_by(|&a, &b| hue_weight[a].total_cmp(&hue_weight[b]))
            .unwrap_or(0);
        identity_bins[top_bin] = true;
        let cut = colourful_weight * IDENTITY_SHARE;
        for (bin, &w) in hue_weight.iter().enumerate() {
            if w >= cut {
                identity_bins[bin] = true;
            }
        }
    }
    let identity_hues: Vec<f32> = (0..HUE_BINS)
        .filter(|&b| identity_bins[b])
        .map(|b| b as f32 * 15.0 + 7.5)
        .collect();
    let score_cut = all
        .get(TOP_SCORE_CELLS.saturating_sub(1))
        .map(|c| c.score)
        .unwrap_or(0.0);

    // Supporting multiplier for every candidate: prominent cells of an identity hue keep their
    // weight; small slices and unrelated hues are heavily discounted but not banned, so a cover
    // with no prominent colour still resolves to its best available cells.
    let gate = |c: &ColorCandidate| -> f32 {
        let share = c.count as f32 / sampled.max(1) as f32;
        let prominent = share >= PROMINENCE_SHARE || c.score >= score_cut;
        let prominence = if prominent { 1.0 } else { PROMINENCE_PENALTY };
        let coherent = c.chroma <= 0.03
            || identity_hues.is_empty()
            || identity_hues
                .iter()
                .any(|&h| hue_distance(c.hsl_h, h) <= HUE_COHERENCE_DEG);
        prominence * if coherent { 1.0 } else { OUTLIER_PENALTY }
    };

    let global_top = all
        .iter()
        .copied()
        .max_by(|a, b| {
            (a.score * gate(a)).total_cmp(&(b.score * gate(b)))
        })
        .unwrap_or(all[0]);

    let pick_quadrant = |q: usize| -> ColorCandidate {
        let best = all
            .iter()
            .copied()
            .filter(|c| match q {
                2 => c.reg[2] > 0 || c.bot_reg[0] > 0,
                3 => c.reg[3] > 0 || c.bot_reg[1] > 0,
                _ => c.reg[q] > 0,
            })
            .max_by(|a, b| {
                let wa = match q {
                    2 => {
                        let base = a.reg[2] + a.bot_reg[0].saturating_mul(3);
                        candidate_region_weight(a, base)
                    }
                    3 => {
                        let base = a.reg[3] + a.bot_reg[1].saturating_mul(3);
                        candidate_region_weight(a, base)
                    }
                    _ => candidate_region_weight(a, a.reg[q]),
                } * gate(a);
                let wb = match q {
                    2 => {
                        let base = b.reg[2] + b.bot_reg[0].saturating_mul(3);
                        candidate_region_weight(b, base)
                    }
                    3 => {
                        let base = b.reg[3] + b.bot_reg[1].saturating_mul(3);
                        candidate_region_weight(b, base)
                    }
                    _ => candidate_region_weight(b, b.reg[q]),
                } * gate(b);
                wa.total_cmp(&wb)
            });

        match best {
            Some(c) if c.hsl_l > 0.88 && c.chroma < 0.05 && global_top.chroma >= 0.06 => global_top,
            Some(c) => c,
            None => global_top,
        }
    };

    let mut out = [0i32; 6];
    for slot in 0..4 {
        out[slot] = pick_quadrant(slot).argb;
    }

    // Slot 4: dominant rich artwork tint readable under white text (WCAG <= 0.14 luminance),
    // weighted toward prominent mid/lower colors without allowing dark minor patches to dominate.
    let dark_pick = all
        .iter()
        .max_by(|a, b| {
            let la = if (0.14..=0.64).contains(&a.hsl_l) {
                1.35
            } else if a.hsl_l <= 0.78 {
                0.85
            } else {
                0.30
            };
            let lb = if (0.14..=0.64).contains(&b.hsl_l) {
                1.35
            } else if b.hsl_l <= 0.78 {
                0.85
            } else {
                0.30
            };
            let bot_a = (a.bot_reg[0] + a.bot_reg[1]) as f32;
            let bot_b = (b.bot_reg[0] + b.bot_reg[1]) as f32;
            let sa = (a.count as f32 + 0.65 * bot_a) * (0.45 + 2.2 * a.chroma) * la * gate(a);
            let sb = (b.count as f32 + 0.65 * bot_b) * (0.45 + 2.2 * b.chroma) * lb * gate(b);
            sa.total_cmp(&sb)
        })
        .unwrap_or(&global_top);
    out[4] = readable_under_white_argb(dark_pick.argb);

    // Slot 5: muted / mid-tone surface tint for headers and secondary cards.
    let muted_pick = all
        .iter()
        .max_by(|a, b| {
            let wa = if (0.18..=0.62).contains(&a.hsl_l) { 1.7 } else { 0.65 }
                * if (0.12..=0.65).contains(&a.hsl_s) { 1.45 } else { 0.85 }
                * (a.count as f32 + 0.4 * (a.bot_reg[0] + a.bot_reg[1]) as f32)
                * gate(a);
            let wb = if (0.18..=0.62).contains(&b.hsl_l) { 1.7 } else { 0.65 }
                * if (0.12..=0.65).contains(&b.hsl_s) { 1.45 } else { 0.85 }
                * (b.count as f32 + 0.4 * (b.bot_reg[0] + b.bot_reg[1]) as f32)
                * gate(b);
            wa.total_cmp(&wb)
        })
        .unwrap_or(&global_top);
    out[5] = muted_pick.argb;

    out
}

/// Fast area-box downscale on packed ARGB pixels into `dst` (`dst_w x dst_h`).
pub fn downscale_argb_box(
    src: &[i32],
    src_w: usize,
    src_h: usize,
    dst: &mut [i32],
    dst_w: usize,
    dst_h: usize,
) {
    if src_w == 0 || src_h == 0 || dst_w == 0 || dst_h == 0 {
        return;
    }
    if src.len() < src_w * src_h || dst.len() < dst_w * dst_h {
        return;
    }
    if src_w == dst_w && src_h == dst_h {
        let n = dst_w * dst_h;
        dst[..n].copy_from_slice(&src[..n]);
        return;
    }
    for dy in 0..dst_h {
        let sy0 = dy * src_h / dst_h;
        let sy1 = ((dy + 1) * src_h / dst_h).max(sy0 + 1).min(src_h);
        for dx in 0..dst_w {
            let sx0 = dx * src_w / dst_w;
            let sx1 = ((dx + 1) * src_w / dst_w).max(sx0 + 1).min(src_w);
            let mut sa = 0u32;
            let mut sr = 0u32;
            let mut sg = 0u32;
            let mut sb = 0u32;
            let mut count = 0u32;
            for sy in sy0..sy1 {
                let row = &src[sy * src_w..];
                for sx in sx0..sx1 {
                    let px = row[sx];
                    sa += ((px >> 24) & 0xFF) as u32;
                    sr += ((px >> 16) & 0xFF) as u32;
                    sg += ((px >> 8) & 0xFF) as u32;
                    sb += (px & 0xFF) as u32;
                    count += 1;
                }
            }
            let half = count / 2;
            dst[dy * dst_w + dx] = ((((sa + half) / count) as i32) << 24)
                | ((((sr + half) / count) as i32) << 16)
                | ((((sg + half) / count) as i32) << 8)
                | (((sb + half) / count) as i32);
        }
    }
}

/// Fast 3-pass separable box blur with clamp-to-edge on packed ARGB pixels (`O(W * H)` independent of radius),
/// using exact 64-bit reciprocal multiply-shift instead of integer division in the inner pixel loop.
pub fn blur_argb_in_place(pixels: &mut [i32], width: usize, height: usize, radius: i32) {
    if width < 2 || height < 2 || radius <= 0 || pixels.len() < width * height {
        return;
    }
    let rad = (radius as usize).min(width.max(height));
    let div = (rad * 2 + 1) as u64;
    let half = (div >> 1) as u64;
    // ceil(2^32 / div): exact for all channel sums in this bounded 8-bit sliding window.
    let recip = ((1u64 << 32) + div - 1) / div;
    let max_dim = width.max(height);
    let mut stack_line = [0i32; 512];
    let mut heap_line = if max_dim > 512 { vec![0i32; max_dim] } else { Vec::new() };
    let line: &mut [i32] = if max_dim <= 512 {
        &mut stack_line[..max_dim]
    } else {
        heap_line.as_mut_slice()
    };

    for _pass in 0..3 {
        // Horizontal pass
        for y in 0..height {
            let row_off = y * width;
            let row = &mut pixels[row_off..row_off + width];
            line[..width].copy_from_slice(row);

            let mut sa = 0u64;
            let mut sr = 0u64;
            let mut sg = 0u64;
            let mut sb = 0u64;
            for k in -(rad as isize)..=(rad as isize) {
                let x = k.clamp(0, (width - 1) as isize) as usize;
                let px = line[x];
                sa += ((px >> 24) & 0xFF) as u64;
                sr += ((px >> 16) & 0xFF) as u64;
                sg += ((px >> 8) & 0xFF) as u64;
                sb += (px & 0xFF) as u64;
            }
            for x in 0..width {
                let a = (((sa + half) * recip) >> 32) as i32;
                let r = (((sr + half) * recip) >> 32) as i32;
                let g = (((sg + half) * recip) >> 32) as i32;
                let b = (((sb + half) * recip) >> 32) as i32;
                row[x] = (a << 24) | (r << 16) | (g << 8) | b;

                let add_x = (x + rad + 1).min(width - 1);
                let rem_x = if x >= rad { x - rad } else { 0 };
                let p_add = line[add_x];
                let p_rem = line[rem_x];
                sa = sa + (((p_add >> 24) & 0xFF) as u64) - (((p_rem >> 24) & 0xFF) as u64);
                sr = sr + (((p_add >> 16) & 0xFF) as u64) - (((p_rem >> 16) & 0xFF) as u64);
                sg = sg + (((p_add >> 8) & 0xFF) as u64) - (((p_rem >> 8) & 0xFF) as u64);
                sb = sb + ((p_add & 0xFF) as u64) - ((p_rem & 0xFF) as u64);
            }
        }

        // Vertical pass
        for x in 0..width {
            for y in 0..height {
                line[y] = pixels[y * width + x];
            }
            let mut sa = 0u64;
            let mut sr = 0u64;
            let mut sg = 0u64;
            let mut sb = 0u64;
            for k in -(rad as isize)..=(rad as isize) {
                let y = k.clamp(0, (height - 1) as isize) as usize;
                let px = line[y];
                sa += ((px >> 24) & 0xFF) as u64;
                sr += ((px >> 16) & 0xFF) as u64;
                sg += ((px >> 8) & 0xFF) as u64;
                sb += (px & 0xFF) as u64;
            }
            for y in 0..height {
                let a = (((sa + half) * recip) >> 32) as i32;
                let r = (((sr + half) * recip) >> 32) as i32;
                let g = (((sg + half) * recip) >> 32) as i32;
                let b = (((sb + half) * recip) >> 32) as i32;
                pixels[y * width + x] = (a << 24) | (r << 16) | (g << 8) | b;

                let add_y = (y + rad + 1).min(height - 1);
                let rem_y = if y >= rad { y - rad } else { 0 };
                let p_add = line[add_y];
                let p_rem = line[rem_y];
                sa = sa + (((p_add >> 24) & 0xFF) as u64) - (((p_rem >> 24) & 0xFF) as u64);
                sr = sr + (((p_add >> 16) & 0xFF) as u64) - (((p_rem >> 16) & 0xFF) as u64);
                sg = sg + (((p_add >> 8) & 0xFF) as u64) - (((p_rem >> 8) & 0xFF) as u64);
                sb = sb + ((p_add & 0xFF) as u64) - ((p_rem & 0xFF) as u64);
            }
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeExtractArtworkColors(
    env: JNIEnv,
    _class: jclass,
    pixels_arr: jintArray,
    width: jint,
    height: jint,
) -> jintArray {
    if pixels_arr.is_null() || width <= 0 || height <= 0 {
        return ptr::null_mut();
    }
    let w = width as usize;
    let h = height as usize;
    let arr_len = jni_get_array_length(env, pixels_arr).max(0) as usize;
    let need = w.saturating_mul(h).min(arr_len);
    if need == 0 {
        return ptr::null_mut();
    }
    let mut stack_buf = [0i32; 8192];
    let mut heap_buf = if need > 8192 { vec![0i32; need] } else { Vec::new() };
    let pixels: &mut [i32] = if need <= 8192 {
        &mut stack_buf[..need]
    } else {
        heap_buf.as_mut_slice()
    };
    jni_get_int_array_region(env, pixels_arr, 0, need as jsize, pixels.as_mut_ptr());
    let colors = if w > 48 || h > 48 {
        let mut small = [0i32; 48 * 48];
        downscale_argb_box(pixels, w, h, &mut small, 48, 48);
        extract_artwork_colors_grid(&small, 48, 48)
    } else {
        extract_artwork_colors_grid(pixels, w, h)
    };
    let out = jni_new_int_array(env, colors.len() as jsize);
    if !out.is_null() {
        jni_set_int_array_region(env, out, 0, colors.len() as jsize, colors.as_ptr());
    }
    out
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeBlurArgb(
    env: JNIEnv,
    _class: jclass,
    pixels_arr: jintArray,
    width: jint,
    height: jint,
    radius: jint,
) -> jboolean {
    if pixels_arr.is_null() || width <= 1 || height <= 1 || radius <= 0 {
        return JNI_FALSE;
    }
    let w = width as usize;
    let h = height as usize;
    let need = w.saturating_mul(h);
    let arr_len = jni_get_array_length(env, pixels_arr).max(0) as usize;
    if need == 0 || arr_len < need {
        return JNI_FALSE;
    }
    let mut stack_buf = [0i32; 8192];
    let mut heap_buf = if need > 8192 { vec![0i32; need] } else { Vec::new() };
    let pixels: &mut [i32] = if need <= 8192 {
        &mut stack_buf[..need]
    } else {
        heap_buf.as_mut_slice()
    };
    jni_get_int_array_region(env, pixels_arr, 0, need as jsize, pixels.as_mut_ptr());
    blur_argb_in_place(pixels, w, h, radius);
    jni_set_int_array_region(env, pixels_arr, 0, need as jsize, pixels.as_ptr());
    JNI_TRUE
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeDownscaleAndBlurArgb(
    env: JNIEnv,
    _class: jclass,
    src_arr: jintArray,
    src_w: jint,
    src_h: jint,
    dst_arr: jintArray,
    dst_w: jint,
    dst_h: jint,
    radius: jint,
) -> jboolean {
    if src_arr.is_null() || dst_arr.is_null() || src_w <= 0 || src_h <= 0 || dst_w <= 1 || dst_h <= 1 || radius <= 0 {
        return JNI_FALSE;
    }
    let sw = src_w as usize;
    let sh = src_h as usize;
    let dw = dst_w as usize;
    let dh = dst_h as usize;
    let src_need = sw.saturating_mul(sh);
    let dst_need = dw.saturating_mul(dh);
    if src_need == 0 || dst_need == 0 {
        return JNI_FALSE;
    }
    let src_len = jni_get_array_length(env, src_arr).max(0) as usize;
    let dst_len = jni_get_array_length(env, dst_arr).max(0) as usize;
    if src_len < src_need || dst_len < dst_need {
        return JNI_FALSE;
    }
    let mut src_heap = if src_need > 8192 { vec![0i32; src_need] } else { Vec::new() };
    let mut src_stack = [0i32; 8192];
    let src: &mut [i32] = if src_need <= 8192 {
        &mut src_stack[..src_need]
    } else {
        src_heap.as_mut_slice()
    };
    let mut dst_heap = if dst_need > 8192 { vec![0i32; dst_need] } else { Vec::new() };
    let mut dst_stack = [0i32; 8192];
    let dst: &mut [i32] = if dst_need <= 8192 {
        &mut dst_stack[..dst_need]
    } else {
        dst_heap.as_mut_slice()
    };
    jni_get_int_array_region(env, src_arr, 0, src_need as jsize, src.as_mut_ptr());
    downscale_argb_box(src, sw, sh, dst, dw, dh);
    blur_argb_in_place(dst, dw, dh, radius);
    jni_set_int_array_region(env, dst_arr, 0, dst_need as jsize, dst.as_ptr());
    JNI_TRUE
}

// ============================================================================
// 8. Native Zero-Alloc Liquid Glass Pill Spring & Squash Physics Engine
// ============================================================================

const PILL_TRAVEL_STIFFNESS: f64 = 280.0;
const PILL_TRAVEL_DAMPING: f64 = 31.4;
const PILL_LIFT_STIFFNESS: f64 = 250.0;
const PILL_LIFT_DAMPING_X: f64 = 27.0;
const PILL_LIFT_DAMPING_Y: f64 = 27.0;
const PILL_MATERIAL_STIFFNESS: f64 = 1000.0;
const PILL_MATERIAL_DAMPING: f64 = 63.3;
const PILL_HANDOVER_START: f64 = 0.92;
const PILL_HANDOVER_TAU: f64 = 0.09;
const PILL_GLASS_RETURN_TAU: f64 = 0.05;
const PILL_STRETCH_RETURN_TAU: f64 = 0.06;
const PILL_FOLLOW_TAU: f64 = 0.022;
const PILL_SIGN_TAU: f64 = 0.25;

const SQUASH_CAP: usize = 32;
const SQUASH_WINDOW: f64 = 0.3;
const SQUASH_SENSITIVITY: f64 = 0.00007;
const SQUASH_MAX_DEF: f64 = 0.05;
const SQUASH_RESPONSE_TIME: f64 = 0.18;

pub struct RustGlassPill {
    index: i32,
    travel_pos: f64,
    travel_vel: f64,
    travel_target: f64,
    travel_from: f64,
    travel_active: bool,
    lifted: bool,
    lift_x_pos: f64,
    lift_x_vel: f64,
    lift_y_pos: f64,
    lift_y_vel: f64,
    lift_pos: f64,
    lift_vel: f64,
    dragging: bool,
    drag_target: f64,
    drag_follow: f64,
    travel_sign: f64,
    travel_sign_eased: f64,
    handover: f64,
    squash: f64,
    stretch_x_val: f64,
    stretch_y_val: f64,
    stretch_x_target: f64,
    stretch_y_target: f64,
    sq_xs: [f64; SQUASH_CAP],
    sq_ts: [f64; SQUASH_CAP],
    sq_head: usize,
    sq_count: usize,
    sq_tracking: bool,
    sq_value: f64,
}

impl RustGlassPill {
    pub fn new(initial_index: i32) -> Self {
        let p = initial_index as f64;
        Self {
            index: initial_index,
            travel_pos: p,
            travel_vel: 0.0,
            travel_target: p,
            travel_from: p,
            travel_active: false,
            lifted: false,
            lift_x_pos: 0.0,
            lift_x_vel: 0.0,
            lift_y_pos: 0.0,
            lift_y_vel: 0.0,
            lift_pos: 0.0,
            lift_vel: 0.0,
            dragging: false,
            drag_target: 0.0,
            drag_follow: 0.0,
            travel_sign: 0.0,
            travel_sign_eased: 0.0,
            handover: 1.0,
            squash: 0.0,
            stretch_x_val: 0.0,
            stretch_y_val: 0.0,
            stretch_x_target: 0.0,
            stretch_y_target: 0.0,
            sq_xs: [0.0; SQUASH_CAP],
            sq_ts: [0.0; SQUASH_CAP],
            sq_head: 0,
            sq_count: 0,
            sq_tracking: false,
            sq_value: 0.0,
        }
    }

    #[inline(always)]
    fn spring_step(x: f64, vel: f64, target: f64, dt: f64, stiffness: f64, damping: f64) -> (f64, f64) {
        let mut t = dt;
        let mut px = x;
        let mut pv = vel;
        while t > 0.0 {
            let step = if t > 1.0 / 240.0 { 1.0 / 240.0 } else { t };
            let accel = -stiffness * (px - target) - damping * pv;
            pv += accel * step;
            px += pv * step;
            t -= step;
        }
        (px, pv)
    }

    #[inline(always)]
    fn step_lift(x: f64, vel: f64, target: f64, dt: f64, stiffness: f64, damping: f64) -> (f64, f64) {
        let (px, pv) = Self::spring_step(x, vel, target, dt, stiffness, damping);
        if (px - target).abs() < 0.0008 && pv.abs() < 0.01 {
            (target, 0.0)
        } else {
            (px, pv)
        }
    }

    #[inline(always)]
    fn sign_of(span: f64) -> f64 {
        if span.abs() < 1e-6 { 0.0 } else if span > 0.0 { 1.0 } else { -1.0 }
    }

    fn sq_stop(&mut self) {
        self.sq_tracking = false;
        self.sq_head = 0;
        self.sq_count = 0;
        self.sq_value = 0.0;
    }

    fn sq_track(&mut self, x: f64, now: f64, dt: f64) -> f64 {
        if !self.sq_tracking {
            return self.sq_value;
        }
        if self.sq_count == SQUASH_CAP {
            self.sq_head = (self.sq_head + 1) % SQUASH_CAP;
            self.sq_count -= 1;
        }
        let tail = (self.sq_head + self.sq_count) % SQUASH_CAP;
        self.sq_xs[tail] = x;
        self.sq_ts[tail] = now;
        self.sq_count += 1;
        let cutoff = now - SQUASH_WINDOW;
        while self.sq_count > 0 && self.sq_ts[self.sq_head] < cutoff {
            self.sq_head = (self.sq_head + 1) % SQUASH_CAP;
            self.sq_count -= 1;
        }
        let raw = (self.sq_avg_accel() * SQUASH_SENSITIVITY).clamp(-SQUASH_MAX_DEF, SQUASH_MAX_DEF);
        let ease = (dt / SQUASH_RESPONSE_TIME).clamp(0.0, 1.0);
        self.sq_value += (raw - self.sq_value) * ease;
        self.sq_value
    }

    fn sq_avg_accel(&self) -> f64 {
        if self.sq_count < 3 {
            return 0.0;
        }
        let mut total = 0.0;
        let mut accel_count = 0u32;
        let mut has_prev = false;
        let mut prev_vel = 0.0;
        let mut prev_t_mid = 0.0;
        for i in 1..self.sq_count {
            let prev_idx = (self.sq_head + i - 1) % SQUASH_CAP;
            let curr_idx = (self.sq_head + i) % SQUASH_CAP;
            let dt1 = self.sq_ts[curr_idx] - self.sq_ts[prev_idx];
            if dt1 <= 0.0 {
                continue;
            }
            let vel = (self.sq_xs[curr_idx] - self.sq_xs[prev_idx]) / dt1;
            let t_mid = (self.sq_ts[curr_idx] + self.sq_ts[prev_idx]) * 0.5;
            if has_prev {
                let dtv = t_mid - prev_t_mid;
                if dtv > 0.0 {
                    total += (vel - prev_vel) / dtv;
                    accel_count += 1;
                }
            }
            has_prev = true;
            prev_vel = vel;
            prev_t_mid = t_mid;
        }
        if accel_count == 0 { 0.0 } else { total / (accel_count as f64) }
    }

    pub fn snap_to(&mut self, target: i32, out: &mut [f32; 9]) {
        self.index = target;
        let p = target as f64;
        self.travel_pos = p;
        self.travel_target = p;
        self.travel_from = p;
        self.travel_vel = 0.0;
        self.travel_active = false;
        self.dragging = false;
        self.lifted = false;
        self.lift_x_pos = 0.0;
        self.lift_x_vel = 0.0;
        self.lift_y_pos = 0.0;
        self.lift_y_vel = 0.0;
        self.lift_pos = 0.0;
        self.lift_vel = 0.0;
        self.handover = 1.0;
        self.squash = 0.0;
        self.sq_stop();
        self.stretch_x_val = 0.0;
        self.stretch_y_val = 0.0;
        self.stretch_x_target = 0.0;
        self.stretch_y_target = 0.0;
        self.travel_sign = 0.0;
        self.travel_sign_eased = 0.0;
        self.write_out(out, true);
    }

    pub fn animate_to(&mut self, next: i32) {
        self.index = next;
        self.travel_active = true;
        self.lifted = true;
        self.travel_from = self.travel_pos;
        self.travel_target = next as f64;
        self.travel_sign = Self::sign_of(self.travel_target - self.travel_from);
    }

    pub fn start_drag(&mut self, reduce_motion: bool) {
        self.dragging = true;
        self.travel_active = false;
        self.lifted = !reduce_motion;
        self.travel_sign = 0.0;
        self.drag_follow = self.travel_pos;
        self.drag_target = self.travel_pos;
        self.travel_vel = 0.0;
    }

    pub fn drag_to(&mut self, position: f64, immediate: bool) {
        if !self.dragging {
            return;
        }
        self.drag_target = position;
        if immediate {
            self.drag_follow = position;
        }
    }

    pub fn set_stretch(&mut self, sx: f64, sy: f64) {
        let cx = sx.clamp(-0.10, 0.10);
        let cy = sy.clamp(-0.10, 0.10);
        self.stretch_x_target = cx;
        self.stretch_y_target = cy;
        if self.dragging {
            self.stretch_x_val = cx;
            self.stretch_y_val = cy;
        }
    }

    pub fn release(&mut self, next: i32) {
        if !self.dragging {
            return;
        }
        let from = self.drag_follow;
        self.dragging = false;
        self.stretch_x_target = 0.0;
        self.stretch_y_target = 0.0;
        self.index = next;
        self.travel_active = true;
        self.travel_pos = from;
        self.travel_vel = 0.0;
        self.travel_from = from;
        self.travel_target = next as f64;
        self.travel_sign = Self::sign_of(self.travel_target - self.travel_from);
    }

    pub fn tick(&mut self, step_dp: f64, reduce_motion: bool, dt: f64, now: f64, out: &mut [f32; 9]) -> bool {
        let mut travel_settled = true;
        if self.travel_active {
            let (tp, tv) = Self::spring_step(
                self.travel_pos,
                self.travel_vel,
                self.travel_target,
                dt,
                PILL_TRAVEL_STIFFNESS,
                PILL_TRAVEL_DAMPING,
            );
            self.travel_pos = tp;
            self.travel_vel = tv;
            travel_settled = (tp - self.travel_target).abs() < 0.003 && tv.abs() < 0.05;
            if travel_settled {
                self.travel_pos = self.travel_target;
                self.travel_vel = 0.0;
            }
        }

        if self.dragging {
            if reduce_motion {
                self.drag_follow = self.drag_target;
            } else {
                self.drag_follow += (self.drag_target - self.drag_follow) * (1.0 - (-dt / PILL_FOLLOW_TAU).exp());
            }
        }

        let span = (self.travel_target - self.travel_from).abs();
        let travel_prog = if span < 1e-6 {
            1.0
        } else {
            (1.0 - (self.travel_target - self.travel_pos).abs() / span).clamp(0.0, 1.0)
        };
        if !self.dragging && (travel_settled || travel_prog >= PILL_HANDOVER_START) {
            self.lifted = false;
        }
        let lift_target = if self.lifted { 1.0 } else { 0.0 };
        let (lx, lxv) = Self::step_lift(self.lift_x_pos, self.lift_x_vel, lift_target, dt, PILL_LIFT_STIFFNESS, PILL_LIFT_DAMPING_X);
        self.lift_x_pos = lx;
        self.lift_x_vel = lxv;
        let (ly, lyv) = Self::step_lift(self.lift_y_pos, self.lift_y_vel, lift_target, dt, PILL_LIFT_STIFFNESS, PILL_LIFT_DAMPING_Y);
        self.lift_y_pos = ly;
        self.lift_y_vel = lyv;
        let (lp, lpv) = Self::step_lift(self.lift_pos, self.lift_vel, lift_target, dt, PILL_MATERIAL_STIFFNESS, PILL_MATERIAL_DAMPING);
        self.lift_pos = lp;
        self.lift_vel = lpv;
        let lift_settled = !self.lifted && lx == 0.0 && ly == 0.0 && lp == 0.0;

        if self.travel_active && travel_settled && lift_settled && !self.dragging {
            self.travel_active = false;
        }

        let frac = if self.dragging { self.drag_follow } else { self.travel_pos };
        if step_dp > 0.0 {
            if !self.sq_tracking {
                self.sq_head = 0;
                self.sq_count = 0;
                self.sq_value = 0.0;
                self.sq_tracking = true;
            }
            self.squash = self.sq_track(frac * step_dp, now, dt);
            if self.travel_sign_eased == 0.0 {
                self.travel_sign_eased = self.travel_sign;
            } else if self.travel_sign_eased != self.travel_sign {
                self.travel_sign_eased += (self.travel_sign - self.travel_sign_eased) * (1.0 - (-dt / PILL_SIGN_TAU).exp());
                if (self.travel_sign - self.travel_sign_eased).abs() < 0.01 {
                    self.travel_sign_eased = self.travel_sign;
                }
            }
            let key = self.travel_sign_eased;
            if key != 0.0 {
                self.squash = self.squash * (1.0 - key.abs()) - key * self.squash.abs();
            }
        }

        let handover_target = if self.lifted { 0.0 } else { 1.0 };
        let tau = if handover_target > self.handover { PILL_HANDOVER_TAU } else { PILL_GLASS_RETURN_TAU };
        self.handover += (handover_target - self.handover) * (1.0 - (-dt / tau).exp());
        if (handover_target - self.handover).abs() < 0.002 {
            self.handover = handover_target;
        }

        if self.dragging {
            self.stretch_x_val = self.stretch_x_target;
            self.stretch_y_val = self.stretch_y_target;
        } else {
            let s_alpha = 1.0 - (-dt / PILL_STRETCH_RETURN_TAU).exp();
            self.stretch_x_val += (self.stretch_x_target - self.stretch_x_val) * s_alpha;
            self.stretch_y_val += (self.stretch_y_target - self.stretch_y_val) * s_alpha;
            if (self.stretch_x_target - self.stretch_x_val).abs() < 0.001 {
                self.stretch_x_val = self.stretch_x_target;
            }
            if (self.stretch_y_target - self.stretch_y_val).abs() < 0.001 {
                self.stretch_y_val = self.stretch_y_target;
            }
        }
        let stretch_settled = self.stretch_x_val.abs() < 0.001 && self.stretch_y_val.abs() < 0.001;

        let settled = !self.travel_active
            && !self.dragging
            && lift_settled
            && self.squash.abs() < 0.0005
            && self.handover >= 1.0
            && stretch_settled;
        if settled {
            self.sq_stop();
            self.squash = 0.0;
            self.stretch_x_val = 0.0;
            self.stretch_y_val = 0.0;
            self.stretch_x_target = 0.0;
            self.stretch_y_target = 0.0;
            self.travel_sign = 0.0;
            self.travel_sign_eased = 0.0;
        }
        self.write_out(out, settled);
        !settled
    }

    #[inline(always)]
    fn write_out(&self, out: &mut [f32; 9], settled: bool) {
        out[0] = (if self.dragging { self.drag_follow } else { self.travel_pos }) as f32;
        out[1] = self.lift_x_pos as f32;
        out[2] = self.lift_y_pos as f32;
        out[3] = self.lift_pos.clamp(0.0, 1.0) as f32;
        out[4] = self.squash as f32;
        out[5] = self.stretch_x_val as f32;
        out[6] = self.stretch_y_val as f32;
        out[7] = (1.0 - self.handover).clamp(0.0, 1.0) as f32;
        out[8] = if settled { 1.0 } else { 0.0 };
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativePillCreate(
    _env: JNIEnv,
    _class: jclass,
    initial_index: jint,
) -> jlong {
    Box::into_raw(Box::new(RustGlassPill::new(initial_index))) as jlong
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativePillDestroy(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut RustGlassPill));
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativePillSnap(
    env: JNIEnv,
    _class: jclass,
    handle: jlong,
    target: jint,
    out_arr: jfloatArray,
) {
    if handle == 0 || out_arr.is_null() {
        return;
    }
    let pill = &mut *(handle as *mut RustGlassPill);
    let mut out = [0.0f32; 9];
    pill.snap_to(target, &mut out);
    if jni_get_array_length(env, out_arr) >= 9 {
        jni_set_float_array_region(env, out_arr, 0, 9, out.as_ptr());
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativePillAnimateTo(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
    next: jint,
) {
    if handle != 0 {
        (&mut *(handle as *mut RustGlassPill)).animate_to(next);
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativePillStartDrag(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
    reduce_motion: jboolean,
) {
    if handle != 0 {
        (&mut *(handle as *mut RustGlassPill)).start_drag(reduce_motion != 0);
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativePillDragTo(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
    position: jfloat,
    immediate: jboolean,
) {
    if handle != 0 {
        (&mut *(handle as *mut RustGlassPill)).drag_to(position as f64, immediate != 0);
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativePillSetDragStretch(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
    sx: jfloat,
    sy: jfloat,
) {
    if handle != 0 {
        (&mut *(handle as *mut RustGlassPill)).set_stretch(sx as f64, sy as f64);
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativePillRelease(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
    next: jint,
) {
    if handle != 0 {
        (&mut *(handle as *mut RustGlassPill)).release(next);
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativePillStep(
    env: JNIEnv,
    _class: jclass,
    handle: jlong,
    step_dp: jfloat,
    reduce_motion: jboolean,
    dt: jdouble,
    now: jdouble,
    out_arr: jfloatArray,
) -> jboolean {
    if handle == 0 || out_arr.is_null() {
        return JNI_FALSE;
    }
    let pill = &mut *(handle as *mut RustGlassPill);
    let mut out = [0.0f32; 9];
    let keep_going = pill.tick(step_dp as f64, reduce_motion != 0, dt, now, &mut out);
    if jni_get_array_length(env, out_arr) >= 9 {
        jni_set_float_array_region(env, out_arr, 0, 9, out.as_ptr());
    }
    if keep_going { JNI_TRUE } else { JNI_FALSE }
}

/// Clamped-dt 240Hz semi-implicit Euler damped spring step (`dt <= 25ms`) for frame-resilient UI navigation slides.
#[inline(always)]
pub fn step_clamped_spring(
    pos: f64,
    vel: f64,
    target: f64,
    dt: f64,
    stiffness: f64,
    damping: f64,
    pos_eps: f64,
    vel_eps: f64,
) -> (f64, f64, bool) {
    let clamped_dt = dt.clamp(0.0, 0.025);
    let mut px = pos;
    let mut pv = vel;
    let mut rem = clamped_dt;
    while rem > 0.0 {
        let step = if rem > 1.0 / 240.0 { 1.0 / 240.0 } else { rem };
        let accel = -stiffness * (px - target) - damping * pv;
        pv += accel * step;
        px += pv * step;
        rem -= step;
    }
    let settled = (px - target).abs() <= pos_eps && pv.abs() <= vel_eps;
    if settled {
        (target, 0.0, false)
    } else {
        (px, pv, true)
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeStepSpring(
    env: JNIEnv,
    _class: jclass,
    pos: jdouble,
    vel: jdouble,
    target: jdouble,
    dt: jdouble,
    stiffness: jdouble,
    damping: jdouble,
    pos_eps: jdouble,
    vel_eps: jdouble,
    out_arr: jfloatArray,
) -> jboolean {
    if out_arr.is_null() {
        return JNI_FALSE;
    }
    let (px, pv, active) = step_clamped_spring(pos, vel, target, dt, stiffness, damping, pos_eps, vel_eps);
    let out = [px as f32, pv as f32, if active { 0.0 } else { 1.0 }];
    if jni_get_array_length(env, out_arr) >= 3 {
        jni_set_float_array_region(env, out_arr, 0, 3, out.as_ptr());
    }
    if active { JNI_TRUE } else { JNI_FALSE }
}

const SEASONAL_STYLE_SNOW: i32 = 0;
const SEASONAL_STYLE_HALLOWEEN: i32 = 1;
const SEASONAL_STRIDE: usize = 5;

#[derive(Clone, Copy)]
struct SeasonalParticle {
    x_norm: f32,
    y_norm: f32,
    depth: f32,
    speed_mult: f32,
    sway_freq: f32,
    sway_phase: f32,
    sway_amp_dp: f32,
    alpha_base: f32,
    size_dp: f32,
    rand_u: f32,
    heading: f32,
}

pub struct RustSeasonalEngine {
    particles: Vec<SeasonalParticle>,
    scratch: Vec<f32>,
}

impl RustSeasonalEngine {
    pub fn new(capacity: usize, seed: u64) -> Self {
        let cap = capacity.clamp(1, 128);
        let mut s = if seed == 0 { 0x9E37_79B9_7F4A_7C15 } else { seed };
        let mut next_u01 = || -> f32 {
            s = s.wrapping_add(0x9E37_79B9_7F4A_7C15);
            let mut z = s;
            z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
            z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
            z ^= z >> 31;
            ((z >> 40) as u32) as f32 / ((1u32 << 24) as f32)
        };
        let mut particles = Vec::with_capacity(cap);
        for i in 0..cap {
            let tier = match i % 5 {
                0 | 1 => 0.24 + next_u01() * 0.24,
                2 | 3 => 0.48 + next_u01() * 0.27,
                _ => 0.75 + next_u01() * 0.25,
            };
            let u = next_u01();
            let base_dir = if (i + usize::from(u > 0.5)).is_multiple_of(2) {
                0.0
            } else {
                std::f32::consts::PI
            };
            particles.push(SeasonalParticle {
                x_norm: next_u01(),
                y_norm: {
                    let raw_y = next_u01();
                    if i % 7 == 1 { 0.08 + raw_y * 0.68 } else { raw_y }
                },
                depth: tier,
                speed_mult: 0.82 + next_u01() * 0.36,
                sway_freq: 0.55 + next_u01() * 1.15,
                sway_phase: next_u01() * std::f32::consts::TAU,
                sway_amp_dp: 5.0 + next_u01() * 13.0,
                alpha_base: 0.24 + tier * 0.30,
                size_dp: 1.6 + tier * 2.8 + if u > 0.84 { 1.4 } else { 0.0 },
                rand_u: u,
                heading: base_dir + (next_u01() - 0.5) * 1.15,
            });
        }
        Self {
            particles,
            scratch: vec![0.0; cap * SEASONAL_STRIDE],
        }
    }

    pub fn step(
        &mut self,
        active_count: usize,
        style: i32,
        width_px: f32,
        height_px: f32,
        density: f32,
        dt_sec: f32,
        time_sec: f32,
    ) -> usize {
        if width_px <= 1.0 || height_px <= 1.0 {
            return 0;
        }
        let d = density.clamp(0.75, 6.0);
        let w_dp = (width_px / d).max(160.0);
        let h_dp = (height_px / d).max(200.0);
        let dt = dt_sec.clamp(0.0, 0.064);
        let count = active_count.min(self.particles.len());
        let wind_dp = (time_sec * 0.28).sin() * 13.0 + (time_sec * 0.71 + 1.1).sin() * 5.5;

        for (i, p) in self.particles[..count].iter_mut().enumerate() {
            let (kind, x_dp, y_dp, alpha) = if style == SEASONAL_STYLE_HALLOWEEN {
                let is_bat = i % 7 == 1;
                if is_bat {
                    let turn = (time_sec * (0.55 + p.sway_freq * 0.45) + p.sway_phase).sin() * 0.72
                        + (time_sec * (0.31 + p.rand_u * 0.25) + p.sway_phase * 1.7).cos() * 0.48;
                    let mut h = p.heading + turn * dt;
                    let (mut sin_h, mut cos_h) = h.sin_cos();
                    let mut nudged = false;
                    if p.y_norm < 0.10 && sin_h < 0.0 {
                        h += if cos_h >= 0.0 { 1.8 } else { -1.8 } * dt;
                        nudged = true;
                    } else if p.y_norm > 0.76 && sin_h > 0.0 {
                        h += if cos_h >= 0.0 { -1.8 } else { 1.8 } * dt;
                        nudged = true;
                    }
                    if nudged {
                        (sin_h, cos_h) = h.sin_cos();
                    }
                    if h >= std::f32::consts::TAU {
                        h -= std::f32::consts::TAU;
                    } else if h < 0.0 {
                        h += std::f32::consts::TAU;
                    }
                    p.heading = h;
                    let bat_speed_dp = (28.0 + p.depth * 28.0) * p.speed_mult;
                    p.x_norm += (cos_h * bat_speed_dp * dt) / w_dp;
                    p.y_norm = (p.y_norm + (sin_h * bat_speed_dp * 0.78 * dt) / h_dp).clamp(0.05, 0.80);
                    if p.x_norm > 1.08 {
                        p.x_norm -= 1.16;
                    } else if p.x_norm < -0.08 {
                        p.x_norm += 1.16;
                    }
                    let y_swirl_dp = ((time_sec * 1.6 + p.sway_phase).sin() * 5.0) * p.depth;
                    let fade_x = if p.x_norm < 0.06 {
                        ((p.x_norm + 0.06) / 0.12).clamp(0.0, 1.0)
                    } else if p.x_norm > 0.94 {
                        ((1.06 - p.x_norm) / 0.12).clamp(0.0, 1.0)
                    } else {
                        1.0
                    };
                    (4.0, p.x_norm * width_px, p.y_norm * height_px + y_swirl_dp * d, (0.58 + p.depth * 0.14) * fade_x)
                } else {
                    let dy_norm = ((12.0 + p.depth * 26.0) * p.speed_mult * dt) / h_dp;
                    p.y_norm -= dy_norm;
                    if p.y_norm < -0.04 {
                        p.y_norm += 1.08;
                    }
                    let sway_x_dp = (time_sec * p.sway_freq + p.sway_phase).sin() * p.sway_amp_dp * p.depth
                        + wind_dp * 0.35 * p.depth;
                    let x_wrapped = ((p.x_norm + sway_x_dp / w_dp + 0.04).rem_euclid(1.08)) - 0.04;
                    let twinkle = 0.72 + 0.28 * (time_sec * 2.1 + p.sway_phase).sin();
                    let top_fade = ((p.y_norm + 0.04) / 0.12).clamp(0.0, 1.0);
                    let bot_fade = ((1.04 - p.y_norm) / 0.10).clamp(0.0, 1.0);
                    let k = if p.rand_u > 0.56 { 3.0 } else { 2.0 };
                    (k, x_wrapped * width_px, p.y_norm * height_px, p.alpha_base * 0.95 * twinkle * top_fade * bot_fade)
                }
            } else {
                let fall_dp = (24.0 + p.depth * 54.0) * p.speed_mult * dt;
                p.y_norm += fall_dp / h_dp;
                if p.y_norm > 1.04 {
                    p.y_norm -= 1.08;
                }
                p.x_norm += (wind_dp * 0.45 * p.depth * dt) / w_dp;
                if p.x_norm > 1.04 {
                    p.x_norm -= 1.08;
                } else if p.x_norm < -0.04 {
                    p.x_norm += 1.08;
                }
                let sway_x_dp = (time_sec * p.sway_freq + p.sway_phase).sin() * p.sway_amp_dp * p.depth;
                let x_px = (p.x_norm * w_dp + sway_x_dp) * d;
                let y_px = p.y_norm * height_px;
                let top_fade = ((p.y_norm + 0.04) / 0.09).clamp(0.0, 1.0);
                let bot_fade = ((1.04 - p.y_norm) / 0.12).clamp(0.0, 1.0);
                let shimmer = 0.88 + 0.12 * (time_sec * 1.4 + p.sway_phase).sin();
                let kind = if p.depth >= 0.74 && p.rand_u > 0.70 { 1.0 } else { 0.0 };
                (kind, x_px, y_px, p.alpha_base * shimmer * top_fade * bot_fade)
            };

            let r_dp = if kind >= 3.5 {
                6.8 + p.depth * 4.4
            } else if kind >= 0.5 && kind < 1.5 {
                p.size_dp * 1.15
            } else {
                p.size_dp
            };
            let off = i * SEASONAL_STRIDE;
            self.scratch[off] = x_dp;
            self.scratch[off + 1] = y_dp;
            self.scratch[off + 2] = r_dp * d;
            self.scratch[off + 3] = alpha.clamp(0.0, 1.0);
            self.scratch[off + 4] = kind;
        }
        count
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeSeasonalCreate(
    _env: JNIEnv,
    _class: jclass,
    capacity: jint,
    seed: jlong,
) -> jlong {
    let eng = Box::new(RustSeasonalEngine::new(capacity.max(1) as usize, seed as u64));
    Box::into_raw(eng) as jlong
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeSeasonalDestroy(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut RustSeasonalEngine));
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeSeasonalStep(
    env: JNIEnv,
    _class: jclass,
    handle: jlong,
    active_count: jint,
    style: jint,
    width_px: jfloat,
    height_px: jfloat,
    density: jfloat,
    dt_sec: jfloat,
    time_sec: jfloat,
    out_arr: jfloatArray,
) -> jint {
    if handle == 0 || out_arr.is_null() {
        return 0;
    }
    let eng = &mut *(handle as *mut RustSeasonalEngine);
    let max_out = (jni_get_array_length(env, out_arr).max(0) as usize) / SEASONAL_STRIDE;
    let count = (active_count.max(0) as usize).min(max_out);
    let n = eng.step(count, style, width_px, height_px, density, dt_sec, time_sec);
    if n > 0 {
        jni_set_float_array_region(env, out_arr, 0, (n * SEASONAL_STRIDE) as jsize, eng.scratch.as_ptr());
    }
    n as jint
}

/// Visual performance tier for the Kotlin [PerformanceMode]: 0 = full, 1 = low-end.
/// Pure; a Kotlin fallback mirrors the same rule when the library is missing.
fn perf_tier(cores: i32, memory_class_mb: i32, total_mem_mb: i32, low_ram: bool, sdk: i32) -> i32 {
    let weak = low_ram || memory_class_mb <= 192 || sdk < 31 || (cores <= 4 && total_mem_mb < 3584);
    if weak { 1 } else { 0 }
}

/// When section `index` of the Home feed may mount, in ms after the feed arrived. The first two
/// sections fill the first frame; the rest follow one at a time, so a weak phone never composes
/// every shelf at once.
fn reveal_delay_ms(index: i32, low: bool) -> i32 {
    if index <= 1 {
        return 0;
    }
    let step = if low { 80 } else { 44 };
    let cap = if low { 520 } else { 360 };
    ((index - 2) * step + step).min(cap)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativePerfTier(
    _env: JNIEnv,
    _class: jclass,
    cores: jint,
    memory_class_mb: jint,
    total_mem_mb: jint,
    low_ram: jboolean,
    sdk: jint,
) -> jint {
    perf_tier(cores, memory_class_mb, total_mem_mb, low_ram != 0, sdk)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_music_spotui_rust_DanyFyRustAudio_nativeRevealDelays(
    env: JNIEnv,
    _class: jclass,
    count: jint,
    low: jboolean,
) -> jintArray {
    let n = count.clamp(0, 64) as usize;
    let arr = jni_new_int_array(env, n as jsize);
    if arr.is_null() || n == 0 {
        return arr;
    }
    let mut delays = [0i32; 64];
    for (i, slot) in delays.iter_mut().enumerate().take(n) {
        *slot = reveal_delay_ms(i as i32, low != 0);
    }
    jni_set_int_array_region(env, arr, 0, n as jsize, delays.as_ptr());
    arr
}

#[cfg(test)]
mod visual_and_dsp_tests {
    use super::*;

    #[test]
    fn artwork_palette_separates_distinct_hues_and_handles_monochrome() {
        let mut img = vec![0i32; 64 * 64];
        for y in 0..64 {
            for x in 0..64 {
                img[y * 64 + x] = match (x < 32, y < 32) {
                    (true, true) => 0xFFE63946u32 as i32,
                    (false, true) => 0xFF457B9Du32 as i32,
                    (true, false) => 0xFF2A9D8Fu32 as i32,
                    (false, false) => 0xFFF4A261u32 as i32,
                };
            }
        }
        let colors = extract_artwork_colors(&img);
        for i in 0..4 {
            assert_eq!((colors[i] >> 24) & 0xFF, 0xFF);
        }
        // Dark tint must satisfy WCAG luminance <= 0.14 so white text stays crisp
        let d = colors[4];
        let lum = 0.2126 * srgb_to_linear_channel(((d >> 16) & 0xFF) as u8)
            + 0.7152 * srgb_to_linear_channel(((d >> 8) & 0xFF) as u8)
            + 0.0722 * srgb_to_linear_channel((d & 0xFF) as u8);
        assert!(lum <= 0.145, "dark tint luminance too high: {lum}");

        // Monochrome sleeve stays neutral gray/silver without falling back to purple
        let mono = vec![0xFF505050u32 as i32; 32 * 32];
        let mono_out = extract_artwork_colors(&mono);
        assert_eq!((mono_out[0] >> 16) & 0xFF, (mono_out[0] >> 8) & 0xFF);

        // Cover with upper pink/blue sky, small mid-upper green leaves, and warm orange bottom sand:
        // lower mesh slots [2] & [3] and dominant tint [4] must match warm orange, never minor green.
        let mut summer = vec![0i32; 48 * 48];
        for y in 0..48 {
            for x in 0..48 {
                summer[y * 48 + x] = if y < 16 {
                    0xFFD86B78u32 as i32 // upper coral pink sky
                } else if y < 28 && x >= 6 && x < 18 {
                    0xFF3DA637u32 as i32 // small green palm patch in mid-upper left
                } else if y < 26 {
                    0xFFA9C3EEu32 as i32 // mid sky/ocean
                } else {
                    0xFFEC7A00u32 as i32 // dominant warm orange sand across lower half
                };
            }
        }
        let summer_out = extract_artwork_colors_grid(&summer, 48, 48);
        for slot in [2usize, 3usize, 4usize] {
            let c = summer_out[slot];
            let r = (c >> 16) & 0xFF;
            let g = (c >> 8) & 0xFF;
            let b = c & 0xFF;
            assert!(r > g && g > b, "expected warm orange in slot {slot}, got #{:08X}", c as u32);
        }
    }

    #[test]
    fn artwork_palette_keeps_red_black_identity_and_ignores_small_teal_patch() {
        // My Dear Melancholy-shaped art: burnt orange, dark burnt red, black-brown, plus a small
        // teal detail. The teal must not tint any of the four mesh slots.
        let mut img = vec![0i32; 64 * 64];
        for y in 0..64 {
            for x in 0..64 {
                img[y * 64 + x] = if y < 26 {
                    0xFFB54A1Fu32 as i32 // burnt orange upper band
                } else if x < 34 {
                    0xFF5C1E12u32 as i32 // dark burnt red lower-left
                } else if x >= 50 && (40..52).contains(&y) {
                    0xFF1FA08Cu32 as i32 // small teal detail bottom-right
                } else {
                    0xFF120C0Au32 as i32 // black-brown
                };
            }
        }
        let out = extract_artwork_colors_grid(&img, 64, 64);
        for slot in 0..4 {
            let c = out[slot];
            let r = (c >> 16) & 0xFF;
            let g = (c >> 8) & 0xFF;
            let b = c & 0xFF;
            assert!(
                !(g > r + 12 && g > b + 12),
                "slot {slot} picked the minor teal detail: #{:06X}",
                c & 0xFFFFFF
            );
        }
        let warm = (0..4).any(|slot| {
            let c = out[slot];
            ((c >> 16) & 0xFF) > ((c >> 8) & 0xFF)
        });
        assert!(warm, "expected warm mesh slots, got {:08X?}", out);
    }

    #[test]
    fn artwork_palette_accepts_dominant_green_artwork() {
        let mut img = vec![0i32; 64 * 64];
        for y in 0..64 {
            for x in 0..64 {
                img[y * 64 + x] = if y < 44 {
                    0xFF1E4620u32 as i32 // forest green
                } else {
                    0xFF201A12u32 as i32 // dark bark
                };
            }
        }
        let out = extract_artwork_colors_grid(&img, 64, 64);
        let green_slot = (0..4).any(|slot| {
            let c = out[slot];
            let r = (c >> 16) & 0xFF;
            let g = (c >> 8) & 0xFF;
            let b = c & 0xFF;
            g > r + 8 && g > b + 8
        });
        assert!(green_slot, "dominant green artwork lost its hue: {:08X?}", out);
    }

    #[test]
    fn artwork_palette_blue_identity_and_neutral_fallback() {
        let mut img = vec![0i32; 64 * 64];
        for y in 0..64 {
            for x in 0..64 {
                img[y * 64 + x] = if x < 44 {
                    0xFF1E3A8Au32 as i32 // deep blue
                } else {
                    0xFF101014u32 as i32 // black
                };
            }
        }
        let out = extract_artwork_colors_grid(&img, 64, 64);
        let blue_slots = (0..4)
            .filter(|&slot| {
                let c = out[slot];
                let r = (c >> 16) & 0xFF;
                let g = (c >> 8) & 0xFF;
                let b = c & 0xFF;
                b > r + 12 && b > g + 8
            })
            .count();
        assert!(blue_slots >= 2, "blue artwork lost its identity: {:08X?}", out);

        let fallback = extract_artwork_colors(&[]);
        for slot in 0..4 {
            let c = fallback[slot];
            let r = ((c >> 16) & 0xFF) as i32;
            let g = ((c >> 8) & 0xFF) as i32;
            let b = (c & 0xFF) as i32;
            assert!(
                (r - g).abs() <= 8 && (g - b).abs() <= 10,
                "fallback slot {slot} is not neutral: #{:06X}",
                c & 0xFFFFFF
            );
        }
    }

    #[test]
    fn stack_blur_smooths_edges_and_preserves_opaque_alpha() {
        let mut px = vec![0xFF000000u32 as i32; 32 * 32];
        for y in 8..24 {
            for x in 8..24 {
                px[y * 32 + x] = 0xFFFFFFFFu32 as i32;
            }
        }
        blur_argb_in_place(&mut px, 32, 32, 4);
        let center_r = (px[16 * 32 + 16] >> 16) & 0xFF;
        let border_r = (px[16 * 32 + 7] >> 16) & 0xFF;
        assert!(center_r > 180 && border_r > 20 && border_r < center_r, "blur gradient center={center_r}, border={border_r}");
        assert_eq!((px[0] >> 24) & 0xFF, 0xFF);
    }

    #[test]
    fn downscale_and_pill_physics_run_cleanly() {
        let mut src = vec![0xFF102030u32 as i32; 64 * 64];
        for y in 0..32 {
            for x in 0..32 {
                src[y * 64 + x] = 0xFFE04060u32 as i32;
            }
        }
        let mut dst = vec![0i32; 16 * 16];
        downscale_argb_box(&src, 64, 64, &mut dst, 16, 16);
        assert_eq!(dst[0], 0xFFE04060u32 as i32);
        assert_eq!(dst[15 * 16 + 15], 0xFF102030u32 as i32);

        let mut pill = RustGlassPill::new(0);
        let mut out = [0.0f32; 9];
        pill.animate_to(2);
        let mut active = true;
        let mut t = 0.0;
        for _ in 0..240 {
            t += 1.0 / 120.0;
            active = pill.tick(96.0, false, 1.0 / 120.0, t, &mut out);
            if !active {
                break;
            }
        }
        assert!(!active, "pill should settle cleanly within 2s: pos={}", out[0]);
        assert!((out[0] - 2.0).abs() < 0.01);
        assert_eq!(out[8], 1.0);
    }

    #[test]
    fn clamped_ui_spring_steps_smoothly_despite_frame_stall() {
        let (p, _v, active) = step_clamped_spring(1.0, 0.0, 0.0, 0.300, 560.0, 44.0, 0.002, 0.01);
        assert!(active);
        assert!(p > 0.80, "clamped spring must still visibly slide after a 300ms stall: p={p}");
    }

    #[test]
    fn seasonal_engine_steps_snow_and_halloween_with_dt_clamp() {
        let mut eng = RustSeasonalEngine::new(48, 42);
        let n_snow = eng.step(48, SEASONAL_STYLE_SNOW, 1080.0, 2400.0, 3.0, 0.500, 1.0);
        assert_eq!(n_snow, 48);
        for chunk in eng.scratch[..n_snow * SEASONAL_STRIDE].chunks_exact(SEASONAL_STRIDE) {
            assert!(chunk[0].is_finite() && chunk[1].is_finite());
            assert!(chunk[2] > 0.0, "radiusPx must be positive: {}", chunk[2]);
            assert!((0.0..=1.0).contains(&chunk[3]), "alpha out of range: {}", chunk[3]);
        }

        // Advance many ticks and ensure particles stay cleanly wrapped in viewport bands
        let mut t = 1.0f32;
        for _ in 0..300 {
            t += 0.016;
            let n = eng.step(48, SEASONAL_STYLE_SNOW, 1080.0, 2400.0, 3.0, 0.016, t);
            assert_eq!(n, 48);
            for chunk in eng.scratch[..n * SEASONAL_STRIDE].chunks_exact(SEASONAL_STRIDE) {
                assert!(chunk[1] >= -140.0 && chunk[1] <= 2540.0, "y wrapped out of range: {}", chunk[1]);
            }
        }

        // Halloween style exercises upward embers + multiple randomly flying bats cleanly
        let n_hw = eng.step(28, SEASONAL_STYLE_HALLOWEEN, 1080.0, 2400.0, 3.0, 0.016, t);
        assert_eq!(n_hw, 28);
        let kinds: Vec<i32> = eng.scratch[..n_hw * SEASONAL_STRIDE]
            .chunks_exact(SEASONAL_STRIDE)
            .map(|c| c[4] as i32)
            .collect();
        let bat_count = kinds.iter().filter(|&&k| k == 4).count();
        assert!(bat_count >= 3, "expected at least 3 bats, got {bat_count}");
        assert!(kinds.iter().any(|&k| k == 2 || k == 3));
        let bat_xs_before: Vec<f32> = eng.scratch[..n_hw * SEASONAL_STRIDE]
            .chunks_exact(SEASONAL_STRIDE)
            .filter(|c| c[4] as i32 == 4)
            .map(|c| c[0])
            .collect();
        let bat_rs_before: Vec<f32> = eng.scratch[..n_hw * SEASONAL_STRIDE]
            .chunks_exact(SEASONAL_STRIDE)
            .filter(|c| c[4] as i32 == 4)
            .map(|c| c[2])
            .collect();
        let _ = eng.step(28, SEASONAL_STYLE_HALLOWEEN, 1080.0, 2400.0, 3.0, 0.032, t + 0.032);
        let bat_xs_after: Vec<f32> = eng.scratch[..n_hw * SEASONAL_STRIDE]
            .chunks_exact(SEASONAL_STRIDE)
            .filter(|c| c[4] as i32 == 4)
            .map(|c| c[0])
            .collect();
        let bat_rs_after: Vec<f32> = eng.scratch[..n_hw * SEASONAL_STRIDE]
            .chunks_exact(SEASONAL_STRIDE)
            .filter(|c| c[4] as i32 == 4)
            .map(|c| c[2])
            .collect();
        assert_eq!(bat_rs_before, bat_rs_after, "bat sizes must stay static across steps");
        let moved_left = bat_xs_before.iter().zip(&bat_xs_after).any(|(a, b)| b < a);
        let moved_right = bat_xs_before.iter().zip(&bat_xs_after).any(|(a, b)| b > a);
        assert!(moved_left && moved_right, "bats should fly in mixed directions: before={bat_xs_before:?}, after={bat_xs_after:?}");
    }
}

#[cfg(test)]
mod performance_tests {
    use super::*;

    #[test]
    fn perf_tier_flags_potato_devices_only() {
        // A healthy phone stays FULL.
        assert_eq!(perf_tier(8, 512, 8192, false, 34), 0);
        // Low-RAM flag, a tight heap, an old SDK, or four cores under 3.5 GB: LOW.
        assert_eq!(perf_tier(8, 512, 8192, true, 34), 1);
        assert_eq!(perf_tier(8, 192, 4096, false, 33), 1);
        assert_eq!(perf_tier(8, 512, 8192, false, 30), 1);
        assert_eq!(perf_tier(4, 256, 2048, false, 33), 1);
        // Four cores with enough RAM is still fine.
        assert_eq!(perf_tier(4, 256, 4096, false, 33), 0);
    }

    #[test]
    fn reveal_schedule_starts_immediately_and_is_capped() {
        assert_eq!(reveal_delay_ms(0, false), 0);
        assert_eq!(reveal_delay_ms(1, false), 0);
        assert_eq!(reveal_delay_ms(2, false), 44);
        assert_eq!(reveal_delay_ms(5, false), 176);
        assert_eq!(reveal_delay_ms(50, false), 360);
        // Low tier spreads the same reveal over a little more time.
        assert_eq!(reveal_delay_ms(2, true), 80);
        assert_eq!(reveal_delay_ms(50, true), 520);
        // Monotonic either way.
        for low in [false, true] {
            let mut last = -1;
            for i in 0..32 {
                let d = reveal_delay_ms(i, low);
                assert!(d >= last);
                last = d;
            }
        }
    }
}
