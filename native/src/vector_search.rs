//! Quantized Int8 vector similarity ranking for semantic library search.

use crate::clear_jni_exception;
use jni::{
    JNIEnv,
    objects::{JByteArray, JClass, JFloatArray},
    sys::{jint, jintArray, jsize},
};
use std::cmp::Ordering;
use std::collections::{BinaryHeap, TryReserveError};
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr;

const MAX_NATIVE_MATRIX_BYTES: usize = 64 * 1024 * 1024;
const JNI_DOC_CHUNK_BYTES: usize = 256 * 1024;

/// Computes the signed Int8 dot product of two equal-length slices.
#[must_use]
#[inline]
#[cfg_attr(target_arch = "aarch64", allow(unsafe_code))]
pub fn dot_i8(a: &[i8], b: &[i8]) -> i32 {
    debug_assert_eq!(a.len(), b.len());
    #[cfg(target_arch = "aarch64")]
    {
        if std::arch::is_aarch64_feature_detected!("dotprod") {
            // SAFETY: Runtime check confirmed ARMv8.2 dotprod support and slice lengths match.
            unsafe { dot_i8_neon_dotprod(a, b) }
        } else {
            // SAFETY: NEON is mandatory on all aarch64 targets and slice lengths match.
            unsafe { dot_i8_neon(a, b) }
        }
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        dot_i8_portable(a, b)
    }
}

#[cfg(not(target_arch = "aarch64"))]
#[inline]
fn dot_i8_portable(a: &[i8], b: &[i8]) -> i32 {
    let mut acc0 = 0_i32;
    let mut acc1 = 0_i32;
    let mut acc2 = 0_i32;
    let mut acc3 = 0_i32;
    let mut acc4 = 0_i32;
    let mut acc5 = 0_i32;
    let mut acc6 = 0_i32;
    let mut acc7 = 0_i32;

    let (a_chunks, a_rem) = a.as_chunks::<8>();
    let (b_chunks, b_rem) = b.as_chunks::<8>();

    for (ac, bc) in a_chunks.iter().zip(b_chunks) {
        acc0 += i32::from(ac[0]) * i32::from(bc[0]);
        acc1 += i32::from(ac[1]) * i32::from(bc[1]);
        acc2 += i32::from(ac[2]) * i32::from(bc[2]);
        acc3 += i32::from(ac[3]) * i32::from(bc[3]);
        acc4 += i32::from(ac[4]) * i32::from(bc[4]);
        acc5 += i32::from(ac[5]) * i32::from(bc[5]);
        acc6 += i32::from(ac[6]) * i32::from(bc[6]);
        acc7 += i32::from(ac[7]) * i32::from(bc[7]);
    }

    let mut sum = ((acc0 + acc1) + (acc2 + acc3)) + ((acc4 + acc5) + (acc6 + acc7));
    for (&x, &y) in a_rem.iter().zip(b_rem) {
        sum += i32::from(x) * i32::from(y);
    }
    sum
}

#[cfg(target_arch = "aarch64")]
#[allow(unsafe_code)]
#[target_feature(enable = "neon,dotprod")]
unsafe fn dot_i8_neon_dotprod(a: &[i8], b: &[i8]) -> i32 {
    use std::arch::aarch64::{vaddq_s32, vaddvq_s32, vdotq_s32, vdupq_n_s32, vld1q_s8};

    let mut acc0 = vdupq_n_s32(0);
    let mut acc1 = vdupq_n_s32(0);
    let (a_chunks, mut a_rem) = a.as_chunks::<32>();
    let (b_chunks, mut b_rem) = b.as_chunks::<32>();

    for (ac, bc) in a_chunks.iter().zip(b_chunks) {
        // SAFETY: as_chunks::<32> guarantees 32 readable bytes; vld1q_s8 supports 1-byte alignment.
        let (va0, va1, vb0, vb1) = unsafe {
            (
                vld1q_s8(ac.as_ptr()),
                vld1q_s8(ac.as_ptr().add(16)),
                vld1q_s8(bc.as_ptr()),
                vld1q_s8(bc.as_ptr().add(16)),
            )
        };
        acc0 = vdotq_s32(acc0, va0, vb0);
        acc1 = vdotq_s32(acc1, va1, vb1);
    }

    if a_rem.len() >= 16 && b_rem.len() >= 16 {
        // SAFETY: length check above guarantees 16 readable bytes in both remainders.
        let (va, vb) = unsafe { (vld1q_s8(a_rem.as_ptr()), vld1q_s8(b_rem.as_ptr())) };
        acc0 = vdotq_s32(acc0, va, vb);
        a_rem = &a_rem[16..];
        b_rem = &b_rem[16..];
    }

    let mut sum = vaddvq_s32(vaddq_s32(acc0, acc1));
    for (&x, &y) in a_rem.iter().zip(b_rem) {
        sum += i32::from(x) * i32::from(y);
    }
    sum
}

#[cfg(target_arch = "aarch64")]
#[allow(unsafe_code)]
#[target_feature(enable = "neon")]
unsafe fn dot_i8_neon(a: &[i8], b: &[i8]) -> i32 {
    use std::arch::aarch64::{
        vaddq_s32, vaddvq_s32, vdupq_n_s32, vget_high_s8, vget_low_s8, vld1q_s8, vmull_s8,
        vpadalq_s16,
    };

    let mut acc_lo = vdupq_n_s32(0);
    let mut acc_hi = vdupq_n_s32(0);
    let (a_chunks, a_rem) = a.as_chunks::<16>();
    let (b_chunks, b_rem) = b.as_chunks::<16>();

    for (ac, bc) in a_chunks.iter().zip(b_chunks) {
        // SAFETY: as_chunks::<16> guarantees 16 readable bytes; vld1q_s8 supports 1-byte alignment.
        let va = unsafe { vld1q_s8(ac.as_ptr()) };
        let vb = unsafe { vld1q_s8(bc.as_ptr()) };
        let prod_lo = vmull_s8(vget_low_s8(va), vget_low_s8(vb));
        let prod_hi = vmull_s8(vget_high_s8(va), vget_high_s8(vb));
        acc_lo = vpadalq_s16(acc_lo, prod_lo);
        acc_hi = vpadalq_s16(acc_hi, prod_hi);
    }

    let mut sum = vaddvq_s32(vaddq_s32(acc_lo, acc_hi));
    for (&x, &y) in a_rem.iter().zip(b_rem) {
        sum += i32::from(x) * i32::from(y);
    }
    sum
}

/// Orders entries so the worst candidate (lowest score, or highest index on tie) compares greatest.
/// Used both as a min-heap (worst at top) and for `sort_unstable` (best first).
#[derive(Clone, Copy)]
struct RankedEntry {
    score: f32,
    index: i32,
}

impl PartialEq for RankedEntry {
    fn eq(&self, other: &Self) -> bool {
        self.score.to_bits() == other.score.to_bits() && self.index == other.index
    }
}

impl Eq for RankedEntry {}

impl PartialOrd for RankedEntry {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

impl Ord for RankedEntry {
    fn cmp(&self, other: &Self) -> Ordering {
        other
            .score
            .total_cmp(&self.score)
            .then_with(|| self.index.cmp(&other.index))
    }
}

enum RankBuffer {
    Heap {
        heap: BinaryHeap<RankedEntry>,
        top_k: usize,
    },
    Full {
        entries: Vec<RankedEntry>,
        top_k: usize,
    },
}

struct TopKRanker {
    buffer: RankBuffer,
}

impl TopKRanker {
    fn new(doc_count: usize, top_k: usize) -> Result<Self, TryReserveError> {
        // Bounded heap saves memory and avoids full-array partitioning when top_k << doc_count.
        let buffer = if top_k < doc_count / 4 {
            let mut vec = Vec::new();
            vec.try_reserve_exact(top_k)?;
            RankBuffer::Heap {
                heap: BinaryHeap::from(vec),
                top_k,
            }
        } else {
            let mut entries = Vec::new();
            entries.try_reserve_exact(doc_count)?;
            RankBuffer::Full { entries, top_k }
        };
        Ok(Self { buffer })
    }

    #[allow(clippy::cast_precision_loss)]
    fn push_chunk(
        &mut self,
        query: &[i8],
        documents: &[i8],
        scales: &[f32],
        dim: usize,
        base_index: usize,
    ) {
        for (offset, (doc, &scale)) in documents.chunks_exact(dim).zip(scales).enumerate() {
            let score = if scale.is_finite() {
                (dot_i8(query, doc) as f32) * scale
            } else {
                f32::NEG_INFINITY
            };
            let entry = RankedEntry {
                score,
                index: i32::try_from(base_index + offset).unwrap_or(i32::MAX),
            };
            match &mut self.buffer {
                RankBuffer::Heap { heap, top_k } => {
                    if heap.len() < *top_k {
                        heap.push(entry);
                    } else if let Some(mut worst) = heap.peek_mut()
                        && entry < *worst
                    {
                        *worst = entry;
                    }
                }
                RankBuffer::Full { entries, .. } => entries.push(entry),
            }
        }
    }

    fn finish(self) -> Result<Vec<i32>, TryReserveError> {
        let mut entries = match self.buffer {
            RankBuffer::Heap { heap, .. } => heap.into_vec(),
            RankBuffer::Full { mut entries, top_k } => {
                if top_k < entries.len() {
                    entries.select_nth_unstable(top_k - 1);
                    entries.truncate(top_k);
                }
                entries
            }
        };
        entries.sort_unstable();
        let mut ranked = Vec::new();
        ranked.try_reserve_exact(entries.len())?;
        ranked.extend(entries.into_iter().map(|entry| entry.index));
        Ok(ranked)
    }
}

/// Ranks `scales.len()` quantized unit vectors in `documents` (row-major `doc_count * dim`)
/// against a quantized `query` vector, returning the top `top_k` document indices descending
/// by approximate cosine similarity (`scale * dot(query, doc)`).
///
/// Returns `Ok(None)` when input dimensions are inconsistent.
///
/// # Errors
///
/// Returns `TryReserveError` if temporary ranking storage cannot be allocated.
pub fn try_rank_int8_cosine(
    query: &[i8],
    documents: &[i8],
    scales: &[f32],
    dim: usize,
    top_k: usize,
) -> Result<Option<Vec<i32>>, TryReserveError> {
    let doc_count = scales.len();
    if dim == 0 || query.len() != dim {
        return Ok(None);
    }
    let Some(expected_len) = doc_count.checked_mul(dim) else {
        return Ok(None);
    };
    if documents.len() != expected_len {
        return Ok(None);
    }
    let result_len = top_k.min(doc_count);
    if result_len == 0 {
        return Ok(Some(Vec::new()));
    }
    if i32::try_from(doc_count).is_err() {
        return Ok(None);
    }

    let mut ranker = TopKRanker::new(doc_count, result_len)?;
    ranker.push_chunk(query, documents, scales, dim, 0);
    Ok(Some(ranker.finish()?))
}

fn read_byte_array(env: &JNIEnv<'_>, array: &JByteArray<'_>, max_len: usize) -> Option<Vec<i8>> {
    if array.is_null() {
        return None;
    }
    let Ok(raw_len) = env.get_array_length(array) else {
        clear_jni_exception(env);
        return None;
    };
    let len = usize::try_from(raw_len).ok()?;
    if len > max_len {
        return None;
    }
    let mut buffer = Vec::new();
    buffer.try_reserve_exact(len).ok()?;
    buffer.resize(len, 0_i8);
    if env.get_byte_array_region(array, 0, &mut buffer).is_err() {
        clear_jni_exception(env);
        return None;
    }
    Some(buffer)
}

fn read_float_array(env: &JNIEnv<'_>, array: &JFloatArray<'_>, max_len: usize) -> Option<Vec<f32>> {
    if array.is_null() {
        return None;
    }
    let Ok(raw_len) = env.get_array_length(array) else {
        clear_jni_exception(env);
        return None;
    };
    let len = usize::try_from(raw_len).ok()?;
    if len > max_len {
        return None;
    }
    let mut buffer = Vec::new();
    buffer.try_reserve_exact(len).ok()?;
    buffer.resize(len, 0.0_f32);
    if env.get_float_array_region(array, 0, &mut buffer).is_err() {
        clear_jni_exception(env);
        return None;
    }
    Some(buffer)
}

// SAFETY: This unique symbol is called only by the matching JVM static native method.
// JNI references stay within this call; null is returned on invalid input, OOM, or panic.
#[allow(unsafe_code, clippy::needless_pass_by_value)]
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_komikita_core_nativecore_NativeVectorEngine_nativeRankInt8Cosine(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    query: JByteArray<'_>,
    documents: JByteArray<'_>,
    scales: JFloatArray<'_>,
    dim: jint,
    top_k: jint,
) -> jintArray {
    catch_unwind(AssertUnwindSafe(|| {
        let (Ok(dim_usize), Ok(top_k_usize)) = (usize::try_from(dim), usize::try_from(top_k))
        else {
            return ptr::null_mut();
        };
        if dim_usize == 0 || dim_usize > MAX_NATIVE_MATRIX_BYTES || documents.is_null() {
            return ptr::null_mut();
        }
        let max_docs = MAX_NATIVE_MATRIX_BYTES / dim_usize;

        let Some(query_buf) = read_byte_array(&env, &query, dim_usize) else {
            return ptr::null_mut();
        };
        if query_buf.len() != dim_usize {
            return ptr::null_mut();
        }
        let Some(scales_buf) = read_float_array(&env, &scales, max_docs) else {
            return ptr::null_mut();
        };
        let doc_count = scales_buf.len();
        let Some(expected_doc_bytes) = doc_count.checked_mul(dim_usize) else {
            return ptr::null_mut();
        };
        let Ok(raw_doc_len) = env.get_array_length(&documents) else {
            clear_jni_exception(&env);
            return ptr::null_mut();
        };
        let Ok(doc_len) = usize::try_from(raw_doc_len) else {
            return ptr::null_mut();
        };
        if doc_len != expected_doc_bytes || doc_len > MAX_NATIVE_MATRIX_BYTES {
            return ptr::null_mut();
        }

        let result_len = top_k_usize.min(doc_count);
        let ranked = if result_len == 0 {
            Vec::new()
        } else {
            if i32::try_from(doc_count).is_err() {
                return ptr::null_mut();
            }
            let Ok(mut ranker) = TopKRanker::new(doc_count, result_len) else {
                return ptr::null_mut();
            };
            let chunk_docs = (JNI_DOC_CHUNK_BYTES / dim_usize).max(1).min(doc_count);
            let mut chunk_buf = Vec::new();
            if chunk_buf.try_reserve_exact(chunk_docs * dim_usize).is_err() {
                return ptr::null_mut();
            }
            chunk_buf.resize(chunk_docs * dim_usize, 0_i8);

            let mut doc_offset = 0;
            while doc_offset < doc_count {
                let this_docs = (doc_count - doc_offset).min(chunk_docs);
                let byte_len = this_docs * dim_usize;
                let Ok(byte_start) = jsize::try_from(doc_offset * dim_usize) else {
                    return ptr::null_mut();
                };
                let slice = &mut chunk_buf[..byte_len];
                if env
                    .get_byte_array_region(&documents, byte_start, slice)
                    .is_err()
                {
                    clear_jni_exception(&env);
                    return ptr::null_mut();
                }
                ranker.push_chunk(
                    &query_buf,
                    slice,
                    &scales_buf[doc_offset..doc_offset + this_docs],
                    dim_usize,
                    doc_offset,
                );
                doc_offset += this_docs;
            }
            let Ok(indices) = ranker.finish() else {
                return ptr::null_mut();
            };
            indices
        };

        let Ok(out_len) = jint::try_from(ranked.len()) else {
            return ptr::null_mut();
        };
        let Ok(output) = env.new_int_array(out_len) else {
            clear_jni_exception(&env);
            return ptr::null_mut();
        };
        if env.set_int_array_region(&output, 0, &ranked).is_err() {
            clear_jni_exception(&env);
            return ptr::null_mut();
        }
        output.into_raw()
    }))
    .unwrap_or(ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::{dot_i8, try_rank_int8_cosine};

    #[test]
    fn dot_product_handles_exact_chunks_and_remainders() {
        for len in [0_usize, 1, 7, 8, 15, 16, 17, 31, 32, 768] {
            let a: Vec<i8> = (0..len)
                .map(|i| i8::try_from(i32::try_from(i % 251).unwrap() - 125).unwrap())
                .collect();
            let b: Vec<i8> = (0..len)
                .map(|i| i8::try_from(i32::try_from((i * 7) % 251).unwrap() - 125).unwrap())
                .collect();
            let expected: i32 = a
                .iter()
                .zip(&b)
                .map(|(&x, &y)| i32::from(x) * i32::from(y))
                .sum();
            assert_eq!(dot_i8(&a, &b), expected, "mismatch at len={len}");
        }
    }

    #[test]
    fn ranks_descending_with_scales_and_deterministic_ties() {
        // Query points along dim 0.
        let query = [127_i8, 0, 0, 0];
        let documents = [
            60_i8, 0, 0, 0, // doc 0: score 7620 * 1.0 = 7620
            127, 0, 0, 0, // doc 1: score 16129 * 0.25 = 4032.25
            127, 0, 0, 0, // doc 2: score 16129 * 1.0 = 16129
            60, 0, 0, 0, // doc 3: score 7620 * 1.0 = 7620 (tie with doc 0)
            -127, 0, 0, 0, // doc 4: negative score
        ];
        let scales = [1.0_f32, 0.25, 1.0, 1.0, 1.0];

        let all = try_rank_int8_cosine(&query, &documents, &scales, 4, 10)
            .unwrap()
            .unwrap();
        assert_eq!(all, vec![2, 0, 3, 1, 4]);

        let top2 = try_rank_int8_cosine(&query, &documents, &scales, 4, 2)
            .unwrap()
            .unwrap();
        assert_eq!(top2, vec![2, 0]);
    }

    #[test]
    fn rejects_invalid_dimensions_and_handles_empty() {
        assert_eq!(try_rank_int8_cosine(&[], &[], &[], 0, 5).unwrap(), None);
        assert_eq!(
            try_rank_int8_cosine(&[1, 2], &[1, 2, 3], &[1.0], 2, 5).unwrap(),
            None
        );
        assert_eq!(
            try_rank_int8_cosine(&[1, 2], &[], &[], 2, 5).unwrap(),
            Some(vec![])
        );
        assert_eq!(
            try_rank_int8_cosine(&[1, 2], &[1, 2], &[1.0], 2, 0).unwrap(),
            Some(vec![])
        );
    }

    #[test]
    fn heap_top_k_and_chunked_streaming_match_full_ranking() {
        let dim = 4;
        let query = [100_i8, 50, -25, 10];
        let mut documents = Vec::new();
        let mut scales = Vec::new();
        for i in 0..40_i32 {
            // Include duplicate scores to exercise deterministic tie-breaking and non-finite scales.
            let v = i8::try_from((i % 10) * 10 - 40).unwrap();
            documents.extend_from_slice(&[v, v / 2, -v / 4, 5]);
            let scale = match i {
                5 => f32::NAN,
                15 => f32::INFINITY,
                25 => f32::NEG_INFINITY,
                _ => 1.0,
            };
            scales.push(scale);
        }

        let full = try_rank_int8_cosine(&query, &documents, &scales, dim, 40)
            .unwrap()
            .unwrap();
        // top_k = 5 < 40 / 4 exercises the bounded heap path.
        let top5 = try_rank_int8_cosine(&query, &documents, &scales, dim, 5)
            .unwrap()
            .unwrap();
        assert_eq!(top5, full[..5]);

        // Chunked streaming into TopKRanker must produce identical results.
        let mut ranker = super::TopKRanker::new(scales.len(), 5).unwrap();
        let mut offset = 0;
        for chunk_docs in [7_usize, 13, 20] {
            let doc_slice = &documents[offset * dim..(offset + chunk_docs) * dim];
            let scale_slice = &scales[offset..offset + chunk_docs];
            ranker.push_chunk(&query, doc_slice, scale_slice, dim, offset);
            offset += chunk_docs;
        }
        assert_eq!(ranker.finish().unwrap(), top5);
    }
}
