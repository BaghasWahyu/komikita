use komikita_native::missing_chapters_count;
use std::{collections::HashSet, hint::black_box, time::Instant};

#[allow(clippy::cast_possible_truncation)]
fn sort_baseline(numbers: &[f64]) -> i32 {
    let mut chapters: Vec<i32> = numbers
        .iter()
        .copied()
        .filter(|n| n.is_finite() && *n >= 0.0 && *n <= f64::from(i32::MAX))
        .map(|n| n as i32)
        .collect();
    chapters.sort_unstable();
    let mut previous = 0_i64;
    let mut missing = 0_i64;
    for chapter in chapters {
        let current = i64::from(chapter);
        if current > previous + 1 {
            missing += current - previous - 1;
        }
        previous = current;
    }
    i32::try_from(missing).unwrap_or(i32::MAX)
}

#[allow(clippy::cast_possible_truncation)]
fn main() {
    for size in [100, 1_000, 10_000, 100_000] {
        let descending: Vec<f64> = (0..size).rev().map(|i| f64::from(i * 2)).collect();
        let mut shuffled = descending.clone();
        let mut seed = 0x9E37_79B9_7F4A_7C15_u64 ^ u64::try_from(size).unwrap();
        for i in (1..shuffled.len()).rev() {
            seed = seed.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1);
            let j = usize::try_from(seed >> 33).unwrap() % (i + 1);
            shuffled.swap(i, j);
        }

        let rounds = 100;
        for (label, numbers) in [("desc", &descending), ("shuf", &shuffled)] {
            let start = Instant::now();
            for _ in 0..rounds {
                black_box(missing_chapters_count(black_box(numbers)));
            }
            let bitset = start.elapsed();

            let start = Instant::now();
            for _ in 0..rounds {
                black_box(sort_baseline(black_box(numbers)));
            }
            let sort = start.elapsed();

            let start = Instant::now();
            for _ in 0..rounds {
                let unique: HashSet<i32> = black_box(numbers).iter().map(|n| *n as i32).collect();
                let mut values: Vec<i32> = unique.into_iter().collect();
                values.sort_unstable();
                black_box(values);
            }
            println!(
                "chapters={size} order={label} iterations={rounds} bitset={bitset:?} sort={sort:?} hash_then_sort={:?}",
                start.elapsed()
            );
        }
    }
}
