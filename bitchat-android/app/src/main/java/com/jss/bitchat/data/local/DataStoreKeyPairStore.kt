package com.jss.bitchat.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.jss.bitchat.core.security.E2eeKeyPair
import com.jss.bitchat.core.security.LocalKeyPairStore
import com.jss.bitchat.core.security.MeshE2eeCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Persists this device's ECDH P-256 key pair in app-private DataStore so
 * multi-hop 1-to-1 BLE messages remain end-to-end encrypted across restarts.
 */
class DataStoreKeyPairStore(
    private val dataStore: DataStore<Preferences>
) : LocalKeyPairStore {

    override suspend fun getOrCreateKeyPair(): E2eeKeyPair = withContext(Dispatchers.IO) {
        readStored()?.let { return@withContext it }

        val generated = MeshE2eeCrypto.generateKeyPair()
        val updated = dataStore.edit { prefs ->
            if (prefs[PRIV_KEY].isNullOrBlank() || prefs[PUB_KEY].isNullOrBlank()) {
                prefs[PRIV_KEY] = generated.privateKeyBase64
                prefs[PUB_KEY] = generated.publicKeyBase64
            }
        }
        val priv = updated[PRIV_KEY] ?: error("Failed to persist private key")
        val pub = updated[PUB_KEY] ?: error("Failed to persist public key")
        E2eeKeyPair(privateKeyBase64 = priv, publicKeyBase64 = pub)
    }

    private suspend fun readStored(): E2eeKeyPair? {
        val prefs = dataStore.data
            .catch { error ->
                if (error is IOException) emit(emptyPreferences()) else throw error
            }
            .first()
        val priv = prefs[PRIV_KEY]
        val pub = prefs[PUB_KEY]
        return if (!priv.isNullOrBlank() && !pub.isNullOrBlank()) {
            E2eeKeyPair(privateKeyBase64 = priv, publicKeyBase64 = pub)
        } else {
            null
        }
    }

    companion object {
        private val PRIV_KEY = stringPreferencesKey("e2ee_ecdh_priv")
        private val PUB_KEY = stringPreferencesKey("e2ee_ecdh_pub")
    }
}

internal val Context.localKeyPairDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "local_e2ee_keys",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)
