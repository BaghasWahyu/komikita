//! Native engines for `KomiKita`.
mod ad_block;
pub mod vector_search;

use jni::{
    JNIEnv,
    objects::{JClass, JDoubleArray},
    sys::{jint, jsize},
};
use std::collections::TryReserveError;
use std::panic::{AssertUnwindSafe, catch_unwind};

const MAX_NATIVE_CHAPTERS: usize = 1_000_000;
const STACK_BITSET_WORDS: usize = 64; // chapters 1..=4,095 (512 B on stack; bit 0 unused)
const STACK_BITSET_LIMIT: usize = STACK_BITSET_WORDS * 64;
const MAX_HEAP_BITSET_WORDS: usize = 65_536; // up to chapter 4,194,303 (512 KiB max)
const JNI_STACK_BUFFER: usize = 1_024;

pub(crate) fn clear_jni_exception(env: &JNIEnv<'_>) {
    let _ = env.exception_clear();
}

#[inline]
#[allow(clippy::cast_possible_truncation, clippy::cast_sign_loss)]
fn to_positive_chapter(number: f64) -> Option<u32> {
    if (1.0..=f64::from(i32::MAX)).contains(&number) {
        Some(number as i32 as u32)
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
fn grow_heap_bitset(
    bits: &mut Vec<u64>,
    word_index: usize,
    max_allowed_words: usize,
) -> Result<bool, TryReserveError> {
    let needed = word_index + 1;
    if needed > max_allowed_words {
        return Ok(false);
    }
    let new_len = needed.next_power_of_two().min(max_allowed_words);
    bits.try_reserve(new_len - bits.len())?;
    bits.resize(new_len, 0_u64);
    Ok(true)
}

#[cold]
#[inline(never)]
fn bitset_to_sparse(words: &[u64], remaining_hint: usize) -> Result<Vec<u32>, TryReserveError> {
    let existing: usize = words.iter().map(|word| word.count_ones() as usize).sum();
    let mut chapters = Vec::new();
    chapters.try_reserve_exact(existing.saturating_add(remaining_hint))?;
    for (word_idx, &word) in words.iter().enumerate() {
        let mut remaining = word;
        let base = u32::try_from(word_idx << 6).unwrap_or(u32::MAX);
        while remaining != 0 {
            chapters.push(base + remaining.trailing_zeros());
            remaining &= remaining - 1;
        }
    }
    Ok(chapters)
}

// The stack variant is intentionally unboxed so typical manga avoid heap allocation.
#[allow(clippy::large_enum_variant)]
enum ChapterStorage {
    Stack([u64; STACK_BITSET_WORDS]),
    Heap(Vec<u64>),
    Sparse(Vec<u32>),
}

struct ChapterCounter {
    storage: ChapterStorage,
    max_allowed_words: usize,
}

impl ChapterCounter {
    fn new(expected_len: usize) -> Self {
        Self {
            storage: ChapterStorage::Stack([0_u64; STACK_BITSET_WORDS]),
            max_allowed_words: expected_len
                .saturating_mul(2)
                .clamp(STACK_BITSET_WORDS, MAX_HEAP_BITSET_WORDS),
        }
    }

    fn push_slice(&mut self, numbers: &[f64]) -> Result<(), TryReserveError> {
        let mut remaining = numbers;
        loop {
            match &mut self.storage {
                ChapterStorage::Stack(stack_bits) => {
                    let mut overflow = None;
                    for (index, &number) in remaining.iter().enumerate() {
                        if let Some(chapter) = to_positive_chapter(number) {
                            let ch = chapter as usize;
                            if ch < STACK_BITSET_LIMIT {
                                stack_bits[ch >> 6] |= 1_u64 << (ch & 63);
                            } else {
                                overflow = Some((index, ch >> 6));
                                break;
                            }
                        }
                    }
                    let Some((index, word_index)) = overflow else {
                        return Ok(());
                    };
                    let tail = &remaining[index..];
                    if word_index < self.max_allowed_words {
                        let new_len = (word_index + 1).max(STACK_BITSET_WORDS);
                        let mut bits = Vec::new();
                        bits.try_reserve(new_len)?;
                        bits.extend_from_slice(stack_bits);
                        bits.resize(new_len, 0_u64);
                        self.storage = ChapterStorage::Heap(bits);
                    } else {
                        let chapters = bitset_to_sparse(stack_bits, tail.len())?;
                        self.storage = ChapterStorage::Sparse(chapters);
                    }
                    remaining = tail;
                }
                ChapterStorage::Heap(bits) => {
                    let mut overflow = None;
                    for (index, &number) in remaining.iter().enumerate() {
                        if let Some(chapter) = to_positive_chapter(number) {
                            let word_index = (chapter as usize) >> 6;
                            if word_index >= bits.len()
                                && !grow_heap_bitset(bits, word_index, self.max_allowed_words)?
                            {
                                overflow = Some(index);
                                break;
                            }
                            bits[word_index] |= 1_u64 << (chapter & 63);
                        }
                    }
                    let Some(index) = overflow else {
                        return Ok(());
                    };
                    let tail = &remaining[index..];
                    let chapters = bitset_to_sparse(bits, tail.len())?;
                    self.storage = ChapterStorage::Sparse(chapters);
                    remaining = tail;
                }
                ChapterStorage::Sparse(chapters) => {
                    chapters.try_reserve(remaining.len())?;
                    chapters.extend(remaining.iter().copied().filter_map(to_positive_chapter));
                    return Ok(());
                }
            }
        }
    }

    fn finish(self) -> i32 {
        match self.storage {
            ChapterStorage::Stack(words) => missing_from_bitset(&words),
            ChapterStorage::Heap(words) => missing_from_bitset(&words),
            ChapterStorage::Sparse(mut chapters) => {
                if chapters.is_empty() {
                    return 0;
                }
                chapters.sort_unstable();
                chapters.dedup();
                let max_chapter = i32::try_from(*chapters.last().unwrap_or(&0)).unwrap_or(i32::MAX);
                let unique = i32::try_from(chapters.len()).unwrap_or(i32::MAX);
                max_chapter - unique
            }
        }
    }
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
    let mut counter = ChapterCounter::new(numbers.len());
    counter.push_slice(numbers)?;
    Ok(counter.finish())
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
            clear_jni_exception(&env);
            return -1;
        };
        let Ok(length) = usize::try_from(length) else {
            return -1;
        };
        // Keep native temporary storage bounded; Kotlin handles larger inputs.
        if length > MAX_NATIVE_CHAPTERS {
            return -1;
        }
        if length == 0 {
            return 0;
        }
        let mut counter = ChapterCounter::new(length);
        let mut chunk = [0.0_f64; JNI_STACK_BUFFER];
        let mut offset = 0;
        while offset < length {
            let count = (length - offset).min(JNI_STACK_BUFFER);
            let slice = &mut chunk[..count];
            let Ok(start) = jsize::try_from(offset) else {
                return -1;
            };
            if env.get_double_array_region(&numbers, start, slice).is_err() {
                clear_jni_exception(&env);
                return -1;
            }
            if counter.push_slice(slice).is_err() {
                return -1;
            }
            offset += count;
        }
        counter.finish()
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

    #[test]
    fn chunked_counter_matches_single_slice_across_transitions() {
        let mut mixed: Vec<f64> = (1..=6_000).map(|i| f64::from(i * 2)).collect();
        mixed.push(f64::from(i32::MAX));
        mixed.push(3.5);

        let expected = missing_chapters_count(&mixed);
        for chunk_size in [1_usize, 17, 1_024] {
            let mut counter = super::ChapterCounter::new(mixed.len());
            for chunk in mixed.chunks(chunk_size) {
                counter.push_slice(chunk).unwrap();
            }
            assert_eq!(counter.finish(), expected, "chunk_size={chunk_size}");
        }
    }
}
