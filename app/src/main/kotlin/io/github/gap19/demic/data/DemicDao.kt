package io.github.gap19.demic.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface DemicDao {

    @Query("SELECT * FROM articles ORDER BY lastReadAtEpochMs DESC, addedAtEpochMs DESC")
    fun observeArticles(): Flow<List<ArticleEntity>>

    @Query("SELECT * FROM articles WHERE id = :id LIMIT 1")
    suspend fun getArticle(id: String): ArticleEntity?

    @Upsert
    suspend fun upsertArticle(article: ArticleEntity)

    @Query(
        "UPDATE articles SET currentChapterIndex = :chapterIndex, currentProgressRatio = :progressRatio, " +
            "currentAnchorId = :anchorId, currentCharOffset = :charOffset, currentPdfPage = :pdfPage, " +
            "readingStatus = :status, lastReadAtEpochMs = :lastReadMs WHERE id = :id"
    )
    suspend fun updateReadingPosition(
        id: String,
        chapterIndex: Int,
        progressRatio: Float,
        anchorId: String,
        charOffset: Int,
        pdfPage: Int,
        status: String,
        lastReadMs: Long
    )

    @Query("UPDATE articles SET readingStatus = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)

    @Query("DELETE FROM articles WHERE id = :id")
    suspend fun deleteArticle(id: String)

    @Query("SELECT * FROM annotations WHERE articleId = :articleId ORDER BY pdfPage ASC, createdAtEpochMs ASC")
    fun observeAnnotations(articleId: String): Flow<List<AnnotationEntity>>

    @Query("SELECT * FROM annotations WHERE articleId = :articleId ORDER BY pdfPage ASC, createdAtEpochMs ASC")
    suspend fun getAnnotations(articleId: String): List<AnnotationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAnnotation(annotation: AnnotationEntity): Long

    @Query("DELETE FROM annotations WHERE id = :annotationId")
    suspend fun deleteAnnotation(annotationId: Long)
}
