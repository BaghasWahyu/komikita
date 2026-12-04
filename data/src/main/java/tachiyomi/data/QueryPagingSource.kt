package tachiyomi.data

import androidx.paging.PagingSource
import androidx.paging.PagingState
import app.cash.sqldelight.Query
import app.cash.sqldelight.async.coroutines.awaitAsList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class QueryPagingSource<RowType : Any>(
    private val queryProvider: (limit: Long, offset: Long) -> Query<RowType>,
) : PagingSource<Long, RowType>(), Query.Listener {

    init {
        val query = queryProvider(1, 0)
        query.addListener(this)
        registerInvalidatedCallback { query.removeListener(this) }
    }

    override suspend fun load(params: LoadParams<Long>): LoadResult<Long, RowType> {
        return try {
            val key = params.key ?: 0L
            val loadSize = params.loadSize.toLong()
            if (params is LoadParams.Prepend) {
                val limit = minOf(key, loadSize)
                val offset = key - limit
                val rows = queryRows(limit, offset)
                LoadResult.Page(rows, offset.takeIf { it > 0 }, key)
            } else {
                loadForward(key, loadSize, refresh = params is LoadParams.Refresh)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    private suspend fun loadForward(offset: Long, limit: Long, refresh: Boolean): LoadResult.Page<Long, RowType> {
        val rows = queryRows(limit + 1, offset)
        if (refresh && rows.isEmpty() && offset > 0) return loadForward(0, limit, refresh = false)
        return LoadResult.Page(
            data = rows.take(limit.toInt()),
            prevKey = offset.takeIf { it > 0 },
            nextKey = (offset + limit).takeIf { rows.size > limit },
        )
    }

    private suspend fun queryRows(limit: Long, offset: Long) = withContext(Dispatchers.IO) {
        queryProvider(limit, offset).awaitAsList()
    }

    override fun getRefreshKey(state: PagingState<Long, RowType>): Long? {
        val anchor = state.anchorPosition ?: return null
        val page = state.closestPageToPosition(anchor) ?: return null
        val center = (page.prevKey ?: 0L) + page.data.size / 2
        return (center - state.config.initialLoadSize / 2).coerceAtLeast(0)
    }

    override fun queryResultsChanged() = invalidate()
}
