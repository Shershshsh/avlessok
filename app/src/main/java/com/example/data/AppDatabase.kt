package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [VlessProfile::class, RoutingRule::class, Subscription::class],
    version = 7,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao
    abstract fun routingRuleDao(): RoutingRuleDao
    abstract fun subscriptionDao(): SubscriptionDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DELETE FROM routing_rules WHERE value IN ('private', 'localhost', 'geolocation-!cn', 'telegram')")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN flow TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN alpn TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN allowInsecure INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN xhttpMode TEXT NOT NULL DEFAULT 'auto'")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN spiderX TEXT NOT NULL DEFAULT '/'")
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN extra TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN protocol TEXT NOT NULL DEFAULT 'vless'")
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN subscriptionId INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN obfsType TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN obfsPasswordEncrypted TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN upMbps INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN downMbps INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN mport TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS subscriptions (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        url TEXT NOT NULL,
                        lastUpdatedMs INTEGER NOT NULL,
                        uploadBytes INTEGER NOT NULL,
                        downloadBytes INTEGER NOT NULL,
                        totalBytes INTEGER NOT NULL,
                        expireEpochSec INTEGER NOT NULL,
                        profileCount INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_subscriptions_url ON subscriptions (url)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN encryption TEXT NOT NULL DEFAULT 'none'")
                db.execSQL("ALTER TABLE vless_profiles ADD COLUMN pqv TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "vpn_client_database"
                )
                    .addCallback(object : RoomDatabase.Callback() {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            super.onCreate(db)
                            try {
                                db.execSQL("INSERT INTO routing_rules (type, value, action) VALUES ('GEOSITE', 'category-ads-all', 'BLOCK')")
                            } catch (e: Exception) {
                                android.util.Log.e("AppDatabase", "Error populating default routing rules", e)
                            }
                        }
                    })
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7
                    )
                    .fallbackToDestructiveMigration(false)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
