use komikita_native::vector_search::try_rank_int8_cosine;
use std::{hint::black_box, time::Instant};

fn fp32_cosine(a: &[f32], b: &[f32]) -> f64 {
    let mut dot = 0.0_f64;
    let mut norm_a = 0.0_f64;
    let mut norm_b = 0.0_f64;
    for (&x, &y) in a.iter().zip(b) {
        let xf = f64::from(x);
        let yf = f64::from(y);
        dot += xf * yf;
        norm_a += xf * xf;
        norm_b += yf * yf;
    }
    let denom = norm_a.sqrt() * norm_b.sqrt();
    if denom == 0.0 { 0.0 } else { dot / denom }
}

#[allow(clippy::cast_possible_truncation, clippy::cast_precision_loss)]
fn quantize_unit(values: &[f32]) -> (Vec<i8>, f32) {
    let norm = values.iter().map(|&v| v * v).sum::<f32>().sqrt();
    if norm == 0.0 {
        return (vec![0; values.len()], 0.0);
    }
    let inv_norm = 1.0 / norm;
    let max_abs = values
        .iter()
        .map(|&v| (v * inv_norm).abs())
        .fold(0.0_f32, f32::max);
    if max_abs == 0.0 {
        return (vec![0; values.len()], 0.0);
    }
    let scale = max_abs / 127.0;
    let inv_scale = 127.0 / max_abs;
    let quantized = values
        .iter()
        .map(|&v| ((v * inv_norm) * inv_scale).round().clamp(-127.0, 127.0) as i8)
        .collect();
    (quantized, scale)
}

#[allow(clippy::cast_precision_loss)]
fn main() {
    const DIM: usize = 768;
    let mut seed = 0x1234_5678_9ABC_DEF0_u64;
    let mut next_f32 = || {
        seed = seed.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1);
        let bits = u32::try_from(seed >> 40).unwrap();
        (bits as f32) / 8_388_608.0 - 1.0
    };

    let query_fp32: Vec<f32> = (0..DIM).map(|_| next_f32()).collect();
    let (query_i8, _) = quantize_unit(&query_fp32);

    for doc_count in [500_usize, 2_000, 10_000] {
        let mut docs_fp32 = Vec::with_capacity(doc_count * DIM);
        let mut docs_i8 = Vec::with_capacity(doc_count * DIM);
        let mut scales = Vec::with_capacity(doc_count);

        for _ in 0..doc_count {
            let start = docs_fp32.len();
            for _ in 0..DIM {
                docs_fp32.push(next_f32());
            }
            let (q, scale) = quantize_unit(&docs_fp32[start..]);
            docs_i8.extend_from_slice(&q);
            scales.push(scale);
        }

        let rounds = 50;
        let start = Instant::now();
        for _ in 0..rounds {
            black_box(
                try_rank_int8_cosine(
                    black_box(&query_i8),
                    black_box(&docs_i8),
                    black_box(&scales),
                    DIM,
                    doc_count,
                )
                .unwrap()
                .unwrap(),
            );
        }
        let int8_full = start.elapsed();

        let start = Instant::now();
        for _ in 0..rounds {
            black_box(
                try_rank_int8_cosine(
                    black_box(&query_i8),
                    black_box(&docs_i8),
                    black_box(&scales),
                    DIM,
                    50,
                )
                .unwrap()
                .unwrap(),
            );
        }
        let int8_top50 = start.elapsed();

        let start = Instant::now();
        for _ in 0..rounds {
            let mut scored: Vec<(f64, usize)> = black_box(&docs_fp32)
                .as_chunks::<DIM>()
                .0
                .iter()
                .enumerate()
                .map(|(i, doc)| (fp32_cosine(black_box(&query_fp32), doc), i))
                .collect();
            scored.sort_by(|a, b| b.0.total_cmp(&a.0));
            black_box(scored);
        }
        let fp32_full = start.elapsed();

        println!(
            "docs={doc_count} dim={DIM} iterations={rounds} int8_full={int8_full:?} int8_top50={int8_top50:?} fp32_cosine={fp32_full:?}"
        );
    }
}
