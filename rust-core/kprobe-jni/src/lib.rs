// rust-core/kprobe-jni/src/lib.rs
use jni::objects::{JByteArray, JClass, JShortArray, JString};
use jni::sys::{jboolean, jdouble, jstring};
use jni::JNIEnv;
use kprobe_common::{compare_snapshots, KernelSnapshot};
use std::f64::consts::PI;

#[no_mangle]
pub extern "system" fn Java_com_x6812_kprobe_core_RustBridge_diffSnapshotsJson<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    stock_json: JString<'local>,
    custom_json: JString<'local>,
) -> jstring {
    let stock_str: String = env.get_string(&stock_json).expect("Invalid stock_json").into();
    let custom_str: String = env.get_string(&custom_json).expect("Invalid custom_json").into();

    let stock: KernelSnapshot = serde_json::from_str(&stock_str).expect("Parse stock failed");
    let custom: KernelSnapshot = serde_json::from_str(&custom_str).expect("Parse custom failed");

    let report = compare_snapshots(&stock, &custom);
    let out_json = serde_json::to_string(&report).unwrap_or_else(|_| "{}".to_string());

    env.new_string(out_json).expect("Failed to create JNI string").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_x6812_kprobe_core_RustBridge_compressZstd<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    raw_bytes: JByteArray<'local>,
) -> JByteArray<'local> {
    let input = env.convert_byte_array(&raw_bytes).unwrap_or_default();
    let compressed = zstd::encode_all(input.as_slice(), 6).unwrap_or_default();
    env.byte_array_from_slice(&compressed).unwrap()
}

#[no_mangle]
pub extern "system" fn Java_com_x6812_kprobe_core_RustBridge_decompressZstd<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    compressed_bytes: JByteArray<'local>,
) -> JByteArray<'local> {
    let input = env.convert_byte_array(&compressed_bytes).unwrap_or_default();
    let decompressed = zstd::decode_all(input.as_slice()).unwrap_or_default();
    env.byte_array_from_slice(&decompressed).unwrap()
}

/// Goertzel DFT detector: computes SNR (dB) of target_freq_hz in captured mic PCM samples.
/// Used to prove Earpiece/Speaker physically produced the test tone on X6812.
#[no_mangle]
pub extern "system" fn Java_com_x6812_kprobe_core_RustBridge_detectToneSnrDb<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    pcm_samples: JShortArray<'local>,
    sample_rate: jdouble,
    target_freq_hz: jdouble,
) -> jdouble {
    let len = env.get_array_length(&pcm_samples).unwrap_or(0) as usize;
    if len == 0 {
        return -100.0;
    }
    let mut buf = vec![0i16; len];
    let _ = env.get_short_array_region(&pcm_samples, 0, &mut buf);

    let n = len as f64;
    let k = (0.5 + ((n * target_freq_hz) / sample_rate)).floor();
    let omega = (2.0 * PI * k) / n;
    let coeff = 2.0 * omega.cos();

    let mut q1 = 0.0;
    let mut q2 = 0.0;
    let mut total_energy = 0.0;

    for &sample in &buf {
        let x = (sample as f64) / 32768.0;
        total_energy += x * x;
        let q0 = coeff * q1 - q2 + x;
        q2 = q1;
        q1 = q0;
    }

    let target_power = (q1 * q1 + q2 * q2 - q1 * q2 * coeff) / (n * n);
    let avg_noise_power = (total_energy / n).max(1e-12);
    10.0 * (target_power / avg_noise_power).max(1e-12).log10()
}

/// Verifies that a captured Camera frame is not all-black/corrupted (checks luma variance)
#[no_mangle]
pub extern "system" fn Java_com_x6812_kprobe_core_RustBridge_verifyFrameNonBlank<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    luma_plane: JByteArray<'local>,
) -> jboolean {
    let bytes = env.convert_byte_array(&luma_plane).unwrap_or_default();
    if bytes.is_empty() {
        return 0;
    }
    let step = (bytes.len() / 4096).max(1);
    let mut sum = 0u64;
    let mut count = 0u64;
    for &b in bytes.iter().step_by(step) {
        sum += b as u64;
        count += 1;
    }
    let mean = (sum as f64) / (count as f64);
    let mut var_sum = 0.0;
    for &b in bytes.iter().step_by(step) {
        let diff = (b as f64) - mean;
        var_sum += diff * diff;
    }
    let std_dev = (var_sum / (count as f64)).sqrt();
    if mean > 5.0 && std_dev > 3.0 { 1 } else { 0 }
}