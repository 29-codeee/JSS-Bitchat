package com.jss.bitchat.di

import android.content.Context
import com.jss.bitchat.core.identity.LocalIdentityStore
import com.jss.bitchat.data.local.DataStoreLocalIdentityStore
import com.jss.bitchat.data.local.localIdentityDataStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Provides the app-level identity contract backed by DataStore.
 *
 * Identity persistence stays in the data layer; BLE code depends only on
 * [com.jss.bitchat.core.identity.LocalPeerIdentity].
 */
@Module
@InstallIn(SingletonComponent::class)
object IdentityModule {

    @Provides
    @Singleton
    fun provideLocalIdentityStore(
        @ApplicationContext context: Context
    ): LocalIdentityStore {
        return DataStoreLocalIdentityStore(context.localIdentityDataStore)
    }
}
