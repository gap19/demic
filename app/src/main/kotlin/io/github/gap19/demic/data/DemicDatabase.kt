package io.github.gap19.demic.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ArticleEntity::class, AnnotationEntity::class],
    version = 3,
    exportSchema = false
)
abstract class DemicDatabase : RoomDatabase() {
    abstract fun demicDao(): DemicDao

    companion object {
        /** v0.2.0: precise in-paragraph reading position and offset-based highlights. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE articles ADD COLUMN currentCharOffset INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE annotations ADD COLUMN startOffset INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE annotations ADD COLUMN endOffset INTEGER NOT NULL DEFAULT -1")
            }
        }

        /** v0.3.0: persisted document conversion profile (article vs dissertation/preprint). */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE articles ADD COLUMN documentProfile TEXT NOT NULL DEFAULT 'article'")
            }
        }

        @Volatile
        private var instance: DemicDatabase? = null

        fun getInstance(context: Context): DemicDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DemicDatabase::class.java,
                    "demic_library.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
