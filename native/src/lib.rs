//! Native engines for `KomiKita`.
mod ad_block;
pub mod vector_search;

use jni::{
    JNIEnv,
    objects::{JClass, JDoubleArray},
    sys::jint,
};
use std::collections::TryReserveError;
use std::panic::{AssertUnwindSafe, catch_unwind};

const MAX_NATIVE_CHAPTERS: usize = 1_000_000;
const STACK_BITSET_WORDS: usize = 64; // chapters 1..=4,095 (512 B on stack; bit 0 unused)
const STACK_BITSET_LIMIT: usize = STACK_BITSET_WORDS * 64;
const MAX_HEAP_BITSET_WORDS: usize = 65_536; // up to chapter 4,194,303 (512 KiB max)
const JNI_STACK_BUFFER: usize = 1_024;

#[inline]
#[allow(clippy::cast_possible_truncation, clippy::cast_sign_loss)]
fn to_positive_chapter(number: f64) -> Option<usize> {
    if (1.0..=f64::from(i32::MAX)).contains(&number) {
        Some(number as i32 as usize)
    } else {
        None
    }
}

#[inline]
fn missing_from_bitset(words: &[u64]) -> i32 {
    let Some((last_idx, &last_word)) = words.iter().enumerate().rev().find(|&(_, &w)| w != 0)
    else {
        return 0;
    };
    let max_chapter = (last_idx << 6) + (63 - last_word.leading_zeros() as usize);
    let unique: u32 = words[..=last_idx]
        .iter()
        .map(|word| word.count_ones())
        .sum();
    // Each set bit corresponds to a distinct chapter in 1..=i32::MAX.
    let max_i32 = i32::try_from(max_chapter).unwrap_or(i32::MAX);
    let unique_i32 = i32::try_from(unique).unwrap_or(i32::MAX);
    max_i32 - unique_i32
}

#[cold]
#[inline(never)]
fn grow_bitset(
    bits: &mut Vec<u64>,
    stack_bits: &[u64; STACK_BITSET_WORDS],
    word_index: usize,
    max_allowed_words: usize,
) -> Result<bool, TryReserveError> {
    let needed = word_index + 1;
    if needed > max_allowed_words {
        return Ok(false);
    }
    let new_len = if bits.is_empty() {
        needed.max(STACK_BITSET_WORDS)
    } else {
        needed.next_power_of_two().min(max_allowed_words)
    };
    bits.try_reserve(new_len - bits.len())?;
    if bits.is_empty() {
        bits.extend_from_slice(stack_bits);
    }
    bits.resize(new_len, 0_u64);
    Ok(true)
}

/// Counts gaps between non-negative chapter numbers, starting at chapter one.
/// Fractions share their base chapter. Invalid numbers are ignored and counts saturate.
///
/// # Panics
///
/// Panics if the chapter buffer cannot be allocated.
#[must_use]
pub fn missing_chapters_count(numbers: &[f64]) -> i32 {
    try_missing_chapters_count(numbers).expect("could not allocate the chapter buffer")
}

fn try_missing_chapters_count(numbers: &[f64]) -> Result<i32, TryReserveError> {
    if numbers.is_empty() {
        return Ok(0);
    }

    // Missing chapters from 1..=max form a telescoping sum: max - distinct_positive_count.
    // Single-pass optimistic stack bitset for typical manga (chapters 1..=4,095).
    let mut stack_bits = [0_u64; STACK_BITSET_WORDS];
    let mut overflow_index = None;

    for (index, &number) in numbers.iter().enumerate() {
        if let Some(chapter) = to_positive_chapter(number) {
            if chapter < STACK_BITSET_LIMIT {
                stack_bits[chapter >> 6] |= 1_u64 << (chapter & 63);
            } else {
                overflow_index = Some(index);
                break;
            }
        }
    }

    let Some(overflow_start) = overflow_index else {
        return Ok(missing_from_bitset(&stack_bits));
    };

    // Continue in a single pass with a bounded heap bitset while chapters remain dense.
    let max_allowed_words = numbers
        .len()
        .saturating_mul(2)
        .clamp(STACK_BITSET_WORDS, MAX_HEAP_BITSET_WORDS);
    let mut bits: Vec<u64> = Vec::new();
    let mut sparse = false;

    for &number in &numbers[overflow_start..] {
        if let Some(chapter) = to_positive_chapter(number) {
            let word_index = chapter >> 6;
            if word_index >= bits.len()
                && !grow_bitset(&mut bits, &stack_bits, word_index, max_allowed_words)?
            {
                sparse = true;
                break;
            }
            bits[word_index] |= 1_u64 << (chapter & 63);
        }
    }

    if !sparse {
        return Ok(missing_from_bitset(&bits));
    }

    // Sparse fallback for extreme chapter numbers (e.g. a few entries near i32::MAX).
    let mut chapters = Vec::new();
    chapters.try_reserve_exact(numbers.len())?;
    chapters.extend(numbers.iter().copied().filter_map(to_positive_chapter));
    if chapters.is_empty() {
        return Ok(0);
    }
    chapters.sort_unstable();
    chapters.dedup();
    let max_chapter = i32::try_from(*chapters.last().unwrap_or(&0)).unwrap_or(i32::MAX);
    let unique = i32::try_from(chapters.len()).unwrap_or(i32::MAX);
    Ok(max_chapter - unique)
}

// SAFETY: This unique symbol is called only by the matching JVM static native method.
// JNI wrappers retain JVM lifetimes; no Java references or buffers escape this call.
#[allow(unsafe_code, clippy::needless_pass_by_value)]
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_komikita_core_nativecore_NativeChapterEngine_nativeMissingChaptersCount(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    numbers: JDoubleArray<'_>,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        if numbers.is_null() {
            return -1;
        }
        let Ok(length) = env.get_array_length(&numbers) else {
            return -1;
        };
        let Ok(length) = usize::try_from(length) else {
            return -1;
        };
        // Keep native temporary storage bounded; Kotlin handles larger inputs.
        if length > MAX_NATIVE_CHAPTERS {
            return -1;
        }
        if length <= JNI_STACK_BUFFER {
            let mut values = [0.0_f64; JNI_STACK_BUFFER];
            let slice = &mut values[..length];
            if env.get_double_array_region(&numbers, 0, slice).is_err() {
                return -1;
            }
            return try_missing_chapters_count(slice).unwrap_or(-1);
        }
        let mut values = Vec::new();
        if values.try_reserve_exact(length).is_err() {
            return -1;
        }
        values.resize(length, 0.0);
        if env
            .get_double_array_region(&numbers, 0, &mut values)
            .is_err()
        {
            return -1;
        }
        try_missing_chapters_count(&values).unwrap_or(-1)
    }))
    .unwrap_or(-1)
}

#[cfg(test)]
mod tests {
    use super::missing_chapters_count;
    #[test]
    fn empty_and_unknown() {
        assert_eq!(missing_chapters_count(&[]), 0);
        assert_eq!(
            missing_chapters_count(&[-1.0, -2.0, f64::NAN, f64::INFINITY]),
            0
        );
    }
    #[test]
    fn fractions_and_duplicates_share_a_chapter() {
        assert_eq!(missing_chapters_count(&[1.0, 1.1, 1.5, 1.99, 1.0]), 0);
    }
    #[test]
    fn unsorted_gaps() {
        assert_eq!(
            missing_chapters_count(&[11.0, 1.0, -1.0, 4.0, 2.2, 6.0, 10.0, 2.0]),
            5
        );
    }
    #[test]
    fn chapter_zero_and_large_gaps() {
        assert_eq!(missing_chapters_count(&[0.0, 1.0, 3.0]), 1);
        assert_eq!(missing_chapters_count(&[f64::from(i32::MAX)]), i32::MAX - 1);
    }
    #[test]
    fn ignores_values_outside_chapter_range() {
        assert_eq!(
            missing_chapters_count(&[-0.5, 1e30, f64::NEG_INFINITY, 2.0]),
            1
        );
    }
    #[test]
    fn stack_bitset_boundary_and_heap_transition() {
        assert_eq!(missing_chapters_count(&[0.0, 0.5, 0.999]), 0);
        // Exact upper bound of the stack bitset (4,095) and first heap word (4,096).
        let stack_max = i32::try_from(super::STACK_BITSET_LIMIT - 1).unwrap();
        assert_eq!(
            missing_chapters_count(&[1.0, f64::from(stack_max)]),
            stack_max - 2
        );
        assert_eq!(
            missing_chapters_count(&[1.0, f64::from(stack_max + 1)]),
            stack_max - 1
        );
        // Transition from stack bitset to heap bitset (ascending, descending, and mixed).
        let ascending: Vec<f64> = (1..=10_000).map(|i| f64::from(i * 2)).collect();
        assert_eq!(missing_chapters_count(&ascending), 10_000);
        let descending: Vec<f64> = (1..=10_000).rev().map(|i| f64::from(i * 2)).collect();
        assert_eq!(missing_chapters_count(&descending), 10_000);
        // Heap bitset transitions to sparse fallback mid-scan.
        let mut heap_then_sparse: Vec<f64> = (1..=6_000).map(|i| f64::from(i * 2)).collect();
        heap_then_sparse.push(f64::from(i32::MAX));
        assert_eq!(missing_chapters_count(&heap_then_sparse), i32::MAX - 6_001);
    }

    #[test]
    fn sparse_fallback_handles_extreme_chapters() {
        let huge = f64::from(i32::MAX);
        assert_eq!(
            missing_chapters_count(&[1.0, 1.5, 5.0, huge, huge, 5.9]),
            i32::MAX - 3
        );
        // Mixed small chapters (stack bitset) then huge sparse chapter (fallback).
        assert_eq!(
            missing_chapters_count(&[1.0, 2.0, 3.0, 10_000_000.0, 10_000_000.2]),
            9_999_996
        );
    }

    #[test]
    #[allow(clippy::cast_possible_truncation)]
    fn matches_reference_over_varied_lists() {
        let mut seed = 42_u64;
        for length in 0..300 {
            let numbers: Vec<f64> = (0..length)
                .map(|_| {
                    seed = seed.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1);
                    f64::from(u32::try_from(seed >> 32).unwrap() % 600) / 2.0
                })
                .collect();
            let mut unique: Vec<i32> = numbers.iter().map(|n| *n as i32).collect();
            unique.sort_unstable();
            unique.dedup();
            let expected = unique.last().copied().unwrap_or(0)
                - i32::try_from(unique.iter().filter(|n| **n > 0).count()).unwrap();
            assert_eq!(missing_chapters_count(&numbers), expected);
        }
    }
}
