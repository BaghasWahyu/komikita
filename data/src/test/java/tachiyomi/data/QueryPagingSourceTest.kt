package tachiyomi.data

import androidx.paging.PagingSource.LoadParams
import androidx.paging.PagingSource.LoadResult
import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class QueryPagingSourceTest {

    @Test
    fun `loads forward and restores a partial previous page without overlap`() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            val source = fixture(driver)

            source.load(LoadParams.Refresh(4L, 3, false)) shouldBe LoadResult.Page(listOf(4L, 5L, 6L), 4L, 7L)
            source.load(LoadParams.Append(7L, 3, false)) shouldBe LoadResult.Page(listOf(7L, 8L), 7L, null)
            source.load(LoadParams.Prepend(4L, 3, false)) shouldBe LoadResult.Page(listOf(1L, 2L, 3L), 1L, 4L)
            source.load(LoadParams.Prepend(1L, 3, false)) shouldBe LoadResult.Page(listOf(0L), null, 1L)
            source.invalidate()
        }
    }

    @Test
    fun `refresh beyond the last row starts again and query changes invalidate the source`() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            val source = fixture(driver)

            source.load(LoadParams.Refresh(20L, 3, false)) shouldBe LoadResult.Page(listOf(0L, 1L, 2L), null, 3L)
            driver.notifyListeners("fixture")
            source.invalid shouldBe true
        }
    }

    private fun fixture(driver: JdbcSqliteDriver) = QueryPagingSource { limit, offset ->
        object : Query<Long>({ requireNotNull(it.getLong(0)) }) {
            override fun addListener(listener: Listener) = driver.addListener("fixture", listener = listener)

            override fun removeListener(listener: Listener) = driver.removeListener("fixture", listener = listener)

            override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> = driver.executeQuery(
                identifier = null,
                sql = """
                    WITH RECURSIVE fixture(id) AS (SELECT 0 UNION ALL SELECT id + 1 FROM fixture WHERE id < 8)
                    SELECT id FROM fixture ORDER BY id LIMIT $limit OFFSET $offset
                """.trimIndent(),
                mapper = mapper,
                parameters = 0,
            )
        }
    }
}
