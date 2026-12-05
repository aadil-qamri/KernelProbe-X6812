// rust-core/kprobe-common/src/lib.rs
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
pub enum Subsystem {
    Camera = 0,              // 1. C
    Audio = 1,               // 2. A
    DisplayTouch = 2,        // 3. D&T
    ConnectivitySensors = 3, // 4. C&S
    PowerThermal = 4,        // 5. P&T
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum KernelTier {
    StockLike,           // 90% - 100%
    MostlyFunctional,    // 75% - 89%
    PartialSupport,      // 50% - 74%
    BrokenFunctionality, // < 50%
}

impl KernelTier {
    pub fn from_score(score: f32) -> Self {
        if score >= 90.0 {
            KernelTier::StockLike
        } else if score >= 75.0 {
            KernelTier::MostlyFunctional
        } else if score >= 50.0 {
            KernelTier::PartialSupport
        } else {
            KernelTier::BrokenFunctionality
        }
    }

    pub fn label(&self) -> &'static str {
        match self {
            KernelTier::StockLike => "Stock Like",
            KernelTier::MostlyFunctional => "Mostly Functional",
            KernelTier::PartialSupport => "Partial Support",
            KernelTier::BrokenFunctionality => "Broken Functionality",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DmesgEvent {
    pub timestamp_us: u64,
    pub level: u8, // <= 3 is KERN_ERR / CRIT / ALERT / EMERG
    pub subsystem_tag: String,
    pub message: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FlowSignature {
    pub flow_id: String,          // e.g., "camera_back_autofocus", "audio_earpiece_tone"
    pub subsystem: Subsystem,
    pub api_passed: bool,
    pub primary_metric: f64,      // e.g., AF lock ms, Preview FPS, FFT SNR dB
    pub metric_unit: String,
    pub lower_is_better: bool,
    pub hal_error_count: u32,
    pub hal_crashed: bool,
    pub dmesg_errors: Vec<DmesgEvent>,
    pub kernel_oops_detected: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct KernelSnapshot {
    pub device_codename: String,  // "X6812"
    pub is_stock_baseline: bool,
    pub kernel_release: String,   // uname -r
    pub proc_version: String,     // /proc/version
    pub timestamp_epoch_ms: u64,
    pub sysfs_nodes: BTreeMap<String, String>,
    pub flows: BTreeMap<String, FlowSignature>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FlowComparison {
    pub flow_id: String,
    pub subsystem: Subsystem,
    pub score: f32,
    pub tier: KernelTier,
    pub stock_metric: f64,
    pub custom_metric: f64,
    pub metric_unit: String,
    pub new_dmesg_errors: Vec<String>,
    pub notes: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SubsystemReport {
    pub subsystem: Subsystem,
    pub score: f32,
    pub tier: KernelTier,
    pub flows: Vec<FlowComparison>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct KernelDiffReport {
    pub stock_kernel: String,
    pub custom_kernel: String,
    pub overall_score: f32,
    pub overall_tier: KernelTier,
    pub subsystems: Vec<SubsystemReport>,
    pub missing_sysfs_nodes: Vec<String>,
}

pub fn compare_snapshots(stock: &KernelSnapshot, custom: &KernelSnapshot) -> KernelDiffReport {
    let mut missing_sysfs = Vec::new();
    for key in stock.sysfs_nodes.keys() {
        if !custom.sysfs_nodes.contains_key(key) {
            missing_sysfs.push(key.clone());
        }
    }

    let mut by_subsystem: BTreeMap<Subsystem, Vec<FlowComparison>> = BTreeMap::new();

    for (flow_id, stock_flow) in &stock.flows {
        let comp = match custom.flows.get(flow_id) {
            None => FlowComparison {
                flow_id: flow_id.clone(),
                subsystem: stock_flow.subsystem,
                score: 0.0,
                tier: KernelTier::BrokenFunctionality,
                stock_metric: stock_flow.primary_metric,
                custom_metric: 0.0,
                metric_unit: stock_flow.metric_unit.clone(),
                new_dmesg_errors: vec![],
                notes: vec!["Flow not executed or crashed on Custom Kernel".into()],
            },
            Some(custom_flow) => score_single_flow(stock_flow, custom_flow),
        };
        by_subsystem.entry(stock_flow.subsystem).or_default().push(comp);
    }

    let ordered_subsystems = [
        Subsystem::Camera,
        Subsystem::Audio,
        Subsystem::DisplayTouch,
        Subsystem::ConnectivitySensors,
        Subsystem::PowerThermal,
    ];

    let mut subsystem_reports = Vec::new();
    let mut total_score_sum = 0.0f32;
    let mut counted_subsystems = 0usize;

    for sub in ordered_subsystems {
        if let Some(flows) = by_subsystem.remove(&sub) {
            let avg = if flows.is_empty() {
                0.0
            } else {
                flows.iter().map(|f| f.score).sum::<f32>() / (flows.len() as f32)
            };
            total_score_sum += avg;
            counted_subsystems += 1;
            subsystem_reports.push(SubsystemReport {
                subsystem: sub,
                score: avg,
                tier: KernelTier::from_score(avg),
                flows,
            });
        }
    }

    let overall_score = if counted_subsystems > 0 {
        total_score_sum / (counted_subsystems as f32)
    } else {
        0.0
    };

    KernelDiffReport {
        stock_kernel: stock.kernel_release.clone(),
        custom_kernel: custom.kernel_release.clone(),
        overall_score,
        overall_tier: KernelTier::from_score(overall_score),
        subsystems: subsystem_reports,
        missing_sysfs_nodes: missing_sysfs,
    }
}

fn score_single_flow(stock: &FlowSignature, custom: &FlowSignature) -> FlowComparison {
    let mut notes = Vec::new();

    // 1. Base Functionality (50 pts)
    let mut score = if custom.api_passed { 50.0 } else {
        notes.push("Functional API or physical output verification failed".into());
        0.0
    };

    // 2. Performance Parity vs Stock (25 pts)
    if custom.api_passed && stock.primary_metric > 0.0 {
        let ratio = if stock.lower_is_better {
            stock.primary_metric / custom.primary_metric.max(0.0001)
        } else {
            custom.primary_metric / stock.primary_metric
        };

        if ratio >= 0.85 {
            score += 25.0;
        } else {
            let perf_pts = (25.0 * (ratio as f32)).clamp(0.0, 25.0);
            score += perf_pts;
            notes.push(format!(
                "Performance regression vs stock ({:.1} {} vs {:.1} {})",
                custom.primary_metric, custom.metric_unit, stock.primary_metric, stock.metric_unit
            ));
        }
    }

    // 3. HAL Stability (15 pts)
    if custom.hal_crashed {
        notes.push("HAL service crashed/restarted during flow".into());
    } else if custom.hal_error_count == 0 {
        score += 15.0;
    } else {
        let hal_pts = (15.0 - (custom.hal_error_count as f32 * 3.0)).max(0.0);
        score += hal_pts;
        notes.push(format!("{} HAL errors recorded in logcat", custom.hal_error_count));
    }

    // 4. Kernel dmesg Hygiene (10 pts)
    let stock_err_msgs: std::collections::HashSet<&str> =
        stock.dmesg_errors.iter().map(|e| e.message.as_str()).collect();
    let new_dmesg: Vec<String> = custom
        .dmesg_errors
        .iter()
        .filter(|e| !stock_err_msgs.contains(e.message.as_str()))
        .map(|e| e.message.clone())
        .collect();

    if new_dmesg.is_empty() {
        score += 10.0;
    } else {
        let k_pts = (10.0 - (new_dmesg.len() as f32 * 2.5)).max(0.0);
        score += k_pts;
        notes.push(format!("{} new kernel dmesg error(s)", new_dmesg.len()));
    }

    // Fatal overrides
    if !custom.api_passed || custom.kernel_oops_detected {
        score = score.min(35.0); // Force into Broken Functionality (< 50%)
        if custom.kernel_oops_detected {
            notes.push("CRITICAL: Kernel Oops / driver panic detected in dmesg".into());
        }
    }

    FlowComparison {
        flow_id: stock.flow_id.clone(),
        subsystem: stock.subsystem,
        score,
        tier: KernelTier::from_score(score),
        stock_metric: stock.primary_metric,
        custom_metric: custom.primary_metric,
        metric_unit: stock.metric_unit.clone(),
        new_dmesg_errors: new_dmesg,
        notes,
    }
}