//! On-demand diagnostics and the most recent day of measurements. No sampling outside /v1/events.
use crate::proto::Monitor;
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

#[derive(Default)]
struct Average {
    total: u128,
    count: u64,
}
impl Average {
    fn add(&mut self, value: u64) {
        self.total += value as u128;
        self.count += 1;
    }

    fn get(&self) -> Option<u64> {
        (self.total + (self.count / 2) as u128)
            .checked_div(self.count as u128)
            .map(|value| value as u64)
    }
}

#[derive(Default)]
struct Minute {
    at: i64,
    cpu: Average,
    ram: Average,
    down: Average,
    up: Average,
    gpu: Average,
    vram: Average,
    temperature: Average,
    watts: Average,
}

#[derive(Serialize, Deserialize, Debug, PartialEq)]
pub struct Point {
    at: i64,
    cpu: u64,
    ram: Option<u64>,
    down: u64,
    up: u64,
    gpu: Option<u64>,
    vram: Option<u64>,
    temperature: Option<u64>,
    watts: Option<u64>,
}

#[derive(Default)]
pub struct Trends(VecDeque<Minute>);
const DAY: i64 = 1440;

impl Trends {
    pub fn record(&mut self, now: i64, sample: &Monitor) {
        let at = now.div_euclid(60);
        if self.0.back().is_some_and(|m| m.at > at) {
            self.0.clear();
        }
        while self.0.front().is_some_and(|m| m.at <= at - DAY) {
            self.0.pop_front();
        }
        if self.0.back().is_none_or(|m| m.at != at) {
            self.0.push_back(Minute {
                at,
                ..Default::default()
            });
        }
        let m = self.0.back_mut().unwrap();
        let percent =
            |used: u64, total: u64| (used as f64 / total as f64 * 100.).round().min(100.) as u64;
        m.cpu.add(sample.cpu_load as u64);
        if sample.memory_total > 0 {
            m.ram.add(percent(sample.memory_used, sample.memory_total));
        }
        m.down.add(sample.net_down);
        m.up.add(sample.net_up);
        if let Some(g) = &sample.gpu {
            m.gpu.add(g.load as u64);
            m.temperature.add(g.temp as u64);
            if g.vram_total > 0 {
                m.vram.add(percent(g.vram_used, g.vram_total));
            }
            if let Some(mw) = g.milliwatts {
                m.watts.add((mw as u64 + 500) / 1000);
            }
        }
    }

    pub fn points(&self, now: i64) -> Vec<Point> {
        let at = now.div_euclid(60);
        self.0
            .iter()
            .filter(|m| m.at > at - DAY && m.at <= at)
            .map(|m| Point {
                at: m.at * 60,
                cpu: m.cpu.get().unwrap_or_default(),
                ram: m.ram.get(),
                down: m.down.get().unwrap_or_default(),
                up: m.up.get().unwrap_or_default(),
                gpu: m.gpu.get(),
                vram: m.vram.get(),
                temperature: m.temperature.get(),
                watts: m.watts.get(),
            })
            .collect()
    }
}

#[derive(Serialize, Deserialize, Default, Debug, PartialEq)]
pub struct Health {
    pub at: i64,
    pub points: Vec<Point>,
    pub drives: Vec<Drive>,
    pub error: Option<Event>,
    pub shutdown: Option<Event>,
}

#[derive(Serialize, Deserialize, Default, Debug, PartialEq)]
pub struct Drive {
    pub index: u32,
    pub model: String,
    pub warning: Option<bool>,
    pub temperature: Option<i16>,
    pub wear: Option<u8>,
    pub hours: Option<u64>,
}

#[derive(Serialize, Deserialize, Debug, PartialEq)]
pub struct Event {
    pub at: i64,
    pub source: String,
    pub id: u32,
    pub reason: Option<String>,
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::agent::tests::rig;
    use crate::proto::Gpu;

    #[test]
    fn health_needs_a_pair_and_limits_samples_to_the_day() {
        let r = rig();
        assert_eq!(r.send("GET", "/v1/health", None, "").status, 401);
        let response = r.ok("GET", "/v1/health", "");
        assert_eq!(response.status, 200);
        let report: Health = serde_json::from_slice(&response.body).unwrap();
        assert!(report.points.is_empty());

        let mut trends = Trends::default();
        for i in 0..=DAY {
            trends.record(i * 60, &Monitor::default());
        }
        assert_eq!(trends.points(DAY * 60).len(), DAY as usize);
        assert_eq!(trends.points(DAY * 60)[0].at, 60);
        assert!(trends.points(2 * DAY * 60).is_empty());
        trends.record(60, &Monitor::default());
        assert_eq!(trends.points(60).len(), 1);
    }

    #[test]
    fn minute_means_exclude_missing_sensors_and_gaps() {
        let report: Health =
            serde_json::from_str(include_str!("../../protocol/fixtures/health.json")).unwrap();
        let gpu: Gpu =
            serde_json::from_str(include_str!("../../protocol/fixtures/gpu-sensors.json")).unwrap();
        assert_eq!(gpu.fan, Some(64));
        assert_eq!(gpu.throttled, Some(false));
        let mut trends = Trends::default();
        let at = report.points[0].at;
        let mut sample = Monitor {
            cpu_load: 20,
            memory_total: 100,
            memory_used: 45,
            net_down: 500000,
            net_up: 75000,
            gpu: Some(gpu),
            ..Monitor::default()
        };
        trends.record(at, &sample);
        sample.gpu = None;
        sample.cpu_load = 60;
        trends.record(at + 29, &sample);
        trends.record(at + 180, &sample);
        assert_eq!(trends.points(at + 180)[0], report.points[0]);
        assert_eq!(trends.points(at + 180).len(), 2);
        assert_eq!(trends.points(at + 180)[1].gpu, None);
        assert_eq!(report.drives[0].temperature, Some(39));
        assert_eq!(report.shutdown.unwrap().id, 1074);
    }
}
