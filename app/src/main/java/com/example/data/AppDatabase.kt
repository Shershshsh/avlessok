package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [VlessProfile::class, RoutingRule::class], version = 4, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao
    abstract fun routingRuleDao(): RoutingRuleDao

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
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .fallbackToDestructiveMigration(false)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
