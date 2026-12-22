package io.github.gap19.demic.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [ArticleEntity::class, AnnotationEntity::class],
    version = 1,
    exportSchema = false
)
abstract class DemicDatabase : RoomDatabase() {
    abstract fun demicDao(): DemicDao

    companion object {
        @Volatile
        private var instance: DemicDatabase? = null

        fun getInstance(context: Context): DemicDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DemicDatabase::class.java,
                    "demic_library.db"
                ).build().also { instance = it }
            }
        }
    }
}
