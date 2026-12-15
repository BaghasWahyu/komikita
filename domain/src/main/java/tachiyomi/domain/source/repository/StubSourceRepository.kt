package tachiyomi.domain.source.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.source.model.StubSource

interface StubSourceRepository {
    fun subscribeAll(): Flow<List<StubSource>>

    suspend fun getStubSource(id: Long): StubSource?

    suspend fun getStubSourcesByIds(ids: Collection<Long>): List<StubSource>

    suspend fun upsertStubSource(id: Long, language: String, name: String)

    suspend fun upsertStubSources(sources: List<StubSource>)
}
