package tachiyomi.data.source

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class StubSourceRepositoryImpl(
    private val database: Database,
) : StubSourceRepository {

    override fun subscribeAll(): Flow<List<StubSource>> {
        return database.sourceQueries
            .findAll(::mapStubSource)
            .subscribeToList()
    }

    override suspend fun getStubSource(id: Long): StubSource? {
        return database.sourceQueries
            .findOne(id, ::mapStubSource)
            .awaitAsOneOrNull()
    }

    override suspend fun getStubSourcesByIds(ids: Collection<Long>): List<StubSource> {
        if (ids.isEmpty()) return emptyList()
        return ids.distinct().chunked(500).flatMap { chunk ->
            database.sourceQueries
                .findByIds(chunk, ::mapStubSource)
                .awaitAsList()
        }
    }

    override suspend fun upsertStubSource(id: Long, language: String, name: String) {
        database.sourceQueries.upsert(id = id, name = name, language = language)
    }

    override suspend fun upsertStubSources(sources: List<StubSource>) {
        if (sources.isEmpty()) return
        database.transaction {
            sources.forEach { source ->
                database.sourceQueries.upsert(id = source.id, name = source.name, language = source.language)
            }
        }
    }

    private fun mapStubSource(
        id: Long,
        name: String,
        language: String,
    ): StubSource = StubSource(id = id, language = language, name = name)
}
