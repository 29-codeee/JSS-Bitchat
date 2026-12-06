package com.jss.bitchat.data.local

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.jss.bitchat.core.mesh.PeerId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DataStoreLocalIdentityStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `identity persists across store instances`() = runBlocking {
        val file = File(temporaryFolder.root, "identity.preferences_pb")

        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val first = DataStoreLocalIdentityStore(
            PreferenceDataStoreFactory.create(
                scope = firstScope,
                produceFile = { file }
            )
        ).getOrCreate()
        firstScope.cancel()
        firstScope.coroutineContext[Job]?.join()

        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val second = DataStoreLocalIdentityStore(
            PreferenceDataStoreFactory.create(
                scope = secondScope,
                produceFile = { file }
            )
        ).getOrCreate()
        secondScope.cancel()
        secondScope.coroutineContext[Job]?.join()

        assertEquals(first, second)
        assertEquals(32, second.value.length)
    }

    @Test
    fun `repeated calls on one store return the same identity`() = runBlocking {
        val file = File(temporaryFolder.root, "identity.preferences_pb")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = DataStoreLocalIdentityStore(
            PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { file }
            )
        )

        val first = store.getOrCreate()
        val second = store.getOrCreate()
        scope.cancel()
        scope.coroutineContext[Job]?.join()

        assertEquals(first, second)
    }

    @Test
    fun `invalid stored identity is replaced`() = runBlocking {
        val file = File(temporaryFolder.root, "identity.preferences_pb")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file }
        )
        dataStore.edit { preferences ->
            preferences[PEER_ID_KEY] = "not-a-valid-peer-id"
        }

        val id = DataStoreLocalIdentityStore(dataStore).getOrCreate()
        val persisted = dataStore.data.first()[PEER_ID_KEY]
        scope.cancel()
        scope.coroutineContext[Job]?.join()

        assertEquals(id.value, persisted)
        assertEquals(32, id.value.length)
    }

    @Test
    fun `reserved broadcast identity is replaced`() = runBlocking {
        val file = File(temporaryFolder.root, "identity.preferences_pb")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file }
        )
        dataStore.edit { preferences ->
            preferences[PEER_ID_KEY] = PeerId.BROADCAST.value
        }

        val id = DataStoreLocalIdentityStore(dataStore).getOrCreate()
        val persisted = dataStore.data.first()[PEER_ID_KEY]
        scope.cancel()
        scope.coroutineContext[Job]?.join()

        assertNotEquals(PeerId.BROADCAST, id)
        assertEquals(id.value, persisted)
        assertEquals(32, id.value.length)
    }

    @Test
    fun `concurrent first run returns one persisted identity`() = runBlocking {
        val file = File(temporaryFolder.root, "identity.preferences_pb")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = DataStoreLocalIdentityStore(
            PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { file }
            )
        )

        val results = (1..8)
            .map { async(Dispatchers.IO) { store.getOrCreate() } }
            .awaitAll()
        scope.cancel()
        scope.coroutineContext[Job]?.join()

        assertEquals(1, results.toSet().size)
    }
}
