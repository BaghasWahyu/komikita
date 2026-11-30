//! Quantized Int8 vector similarity ranking for semantic library search.

use jni::{
    JNIEnv,
    objects::{JByteArray, JClass, JFloatArray},
    sys::{jint, jintArray},
};
use std::collections::TryReserveError;
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr;

const MAX_NATIVE_MATRIX_BYTES: usize = 64 * 1024 * 1024;

/// Computes the signed Int8 dot product of two equal-length slices.
#[must_use]
#[inline]
pub fn dot_i8(a: &[i8], b: &[i8]) -> i32 {
    debug_assert_eq!(a.len(), b.len());
    #[cfg(target_arch = "aarch64")]
    {
        // SAFETY: NEON is mandatory on all aarch64 targets and slice lengths match.
        unsafe { dot_i8_neon(a, b) }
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

    let a_chunks = a.chunks_exact(8);
    let b_chunks = b.chunks_exact(8);
    let a_rem = a_chunks.remainder();
    let b_rem = b_chunks.remainder();

    for (ac, bc) in a_chunks.zip(b_chunks) {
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
#[target_feature(enable = "neon")]
unsafe fn dot_i8_neon(a: &[i8], b: &[i8]) -> i32 {
    use std::arch::aarch64::{
        vaddq_s32, vaddvq_s32, vdupq_n_s32, vget_high_s8, vget_low_s8, vld1q_s8, vmull_s8,
        vpadalq_s16,
    };

    let mut acc_lo = vdupq_n_s32(0);
    let mut acc_hi = vdupq_n_s32(0);
    let a_chunks = a.chunks_exact(16);
    let b_chunks = b.chunks_exact(16);
    let a_rem = a_chunks.remainder();
    let b_rem = b_chunks.remainder();

    for (ac, bc) in a_chunks.zip(b_chunks) {
        // SAFETY: chunks_exact(16) guarantees 16 readable bytes; vld1q_s8 supports 1-byte alignment.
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

/// Ranks `scales.len()` quantized unit vectors in `documents` (row-major `doc_count * dim`)
/// against a quantized `query` vector, returning the top `top_k` document indices descending
/// by approximate cosine similarity (`scale * dot(query, doc)`).
///
/// Returns `Ok(None)` when input dimensions are inconsistent.
///
/// # Errors
///
/// Returns `TryReserveError` if temporary ranking storage cannot be allocated.
#[allow(clippy::cast_precision_loss)]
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

    let mut scored: Vec<(f32, i32)> = Vec::new();
    scored.try_reserve_exact(doc_count)?;

    for (index, (doc, &scale)) in documents.chunks_exact(dim).zip(scales).enumerate() {
        let dot = dot_i8(query, doc);
        let score = if scale.is_finite() {
            (dot as f32) * scale
        } else {
            f32::NEG_INFINITY
        };
        let index_i32 = i32::try_from(index).unwrap_or(i32::MAX);
        scored.push((score, index_i32));
    }

    let cmp = |a: &(f32, i32), b: &(f32, i32)| b.0.total_cmp(&a.0).then_with(|| a.1.cmp(&b.1));

    if result_len < doc_count {
        // O(N) partition around the top-K boundary, then O(K log K) sort of the top K.
        scored.select_nth_unstable_by(result_len - 1, cmp);
        scored.truncate(result_len);
    }
    scored.sort_unstable_by(cmp);

    let mut ranked = Vec::new();
    ranked.try_reserve_exact(result_len)?;
    ranked.extend(scored.into_iter().map(|(_, index)| index));
    Ok(Some(ranked))
}

fn read_byte_array(env: &JNIEnv<'_>, array: &JByteArray<'_>, max_len: usize) -> Option<Vec<i8>> {
    if array.is_null() {
        return None;
    }
    let len = usize::try_from(env.get_array_length(array).ok()?).ok()?;
    if len > max_len {
        return None;
    }
    let mut buffer = Vec::new();
    buffer.try_reserve_exact(len).ok()?;
    buffer.resize(len, 0_i8);
    env.get_byte_array_region(array, 0, &mut buffer).ok()?;
    Some(buffer)
}

fn read_float_array(env: &JNIEnv<'_>, array: &JFloatArray<'_>, max_len: usize) -> Option<Vec<f32>> {
    if array.is_null() {
        return None;
    }
    let len = usize::try_from(env.get_array_length(array).ok()?).ok()?;
    if len > max_len {
        return None;
    }
    let mut buffer = Vec::new();
    buffer.try_reserve_exact(len).ok()?;
    buffer.resize(len, 0.0_f32);
    env.get_float_array_region(array, 0, &mut buffer).ok()?;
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
        if dim_usize == 0 || dim_usize > MAX_NATIVE_MATRIX_BYTES {
            return ptr::null_mut();
        }
        let max_docs = MAX_NATIVE_MATRIX_BYTES / dim_usize;

        let Some(query_buf) = read_byte_array(&env, &query, dim_usize) else {
            return ptr::null_mut();
        };
        let Some(scales_buf) = read_float_array(&env, &scales, max_docs) else {
            return ptr::null_mut();
        };
        let Some(docs_buf) = read_byte_array(&env, &documents, MAX_NATIVE_MATRIX_BYTES) else {
            return ptr::null_mut();
        };

        let Ok(Some(ranked)) =
            try_rank_int8_cosine(&query_buf, &docs_buf, &scales_buf, dim_usize, top_k_usize)
        else {
            return ptr::null_mut();
        };

        let Ok(out_len) = jint::try_from(ranked.len()) else {
            return ptr::null_mut();
        };
        let Ok(output) = env.new_int_array(out_len) else {
            return ptr::null_mut();
        };
        if env.set_int_array_region(&output, 0, &ranked).is_err() {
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
}
