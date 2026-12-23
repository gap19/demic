package io.github.gap19.demic.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "articles")
data class ArticleEntity(
    @PrimaryKey val id: String,
    val title: String,
    val authors: String,
    val sourceFormat: String,
    val localSourcePath: String,
    val cacheDirPath: String,
    val coverThumbPath: String?,
    val pageCount: Int,
    val detectedColumns: Int,
    val language: String,
    val readingStatus: String,
    val currentChapterIndex: Int = 0,
    val currentProgressRatio: Float = 0f,
    val currentAnchorId: String = "",
    val currentPdfPage: Int = 0,
    val addedAtEpochMs: Long,
    val lastReadAtEpochMs: Long,
    @ColumnInfo(defaultValue = "0") val currentCharOffset: Int = 0,
    @ColumnInfo(defaultValue = "article") val documentProfile: String = "article"
) {
    companion object {
        const val STATUS_UNREAD = "UNREAD"
        const val STATUS_READING = "READING"
        const val STATUS_COMPLETED = "COMPLETED"

        private val STATUS_RANK = mapOf(STATUS_UNREAD to 0, STATUS_READING to 1, STATUS_COMPLETED to 2)

        /** Automatic progress may promote a status but never demote one chosen by the reader. */
        fun promote(current: String, computed: String): String =
            if ((STATUS_RANK[computed] ?: 0) > (STATUS_RANK[current] ?: 0)) computed else current
    }
}

@Entity(
    tableName = "annotations",
    foreignKeys = [
        ForeignKey(
            entity = ArticleEntity::class,
            parentColumns = ["id"],
            childColumns = ["articleId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("articleId")]
)
data class AnnotationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val articleId: String,
    val chapterIndex: Int,
    val paragraphId: String,
    val pdfPage: Int,
    val selectedText: String,
    val noteText: String,
    val colorKey: String,
    val createdAtEpochMs: Long,
    @ColumnInfo(defaultValue = "-1") val startOffset: Int = -1,
    @ColumnInfo(defaultValue = "-1") val endOffset: Int = -1
)
