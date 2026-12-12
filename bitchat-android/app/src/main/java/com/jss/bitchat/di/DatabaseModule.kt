package com.jss.bitchat.di

import android.content.Context
import androidx.room.Room
import com.jss.bitchat.data.local.db.BitChatDao
import com.jss.bitchat.data.local.db.BitChatDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideBitChatDatabase(
        @ApplicationContext context: Context
    ): BitChatDatabase {
        return Room.databaseBuilder(
            context,
            BitChatDatabase::class.java,
            "jss_bitchat.db"
        )
            .addMigrations(BitChatDatabase.MIGRATION_3_4)
            .fallbackToDestructiveMigration()
            .build()
    }

    @Provides
    @Singleton
    fun provideBitChatDao(database: BitChatDatabase): BitChatDao {
        return database.bitChatDao()
    }
}
