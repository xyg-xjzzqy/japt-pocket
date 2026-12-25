package com.japt.pocket.v2.data.countdown

import com.japt.pocket.v2.data.chat.ChatClient
import com.japt.pocket.v2.data.chat.ServerExamEntryDto
import javax.inject.Inject
import javax.inject.Singleton

data class ServerExamClassOption(
    val className: String,
    val classKey: String,
    val examCount: Int,
)

data class ServerExamClassCatalog(
    val term: String,
    val classes: List<ServerExamClassOption>,
)

data class ServerExamSyncResult(
    val hasServerBatch: Boolean,
    val term: String,
    val matchedClassName: String,
    val matchedByStudentId: Boolean,
    val serverExamCount: Int,
    val activeServerExamCount: Int,
    val modifiedCount: Int,
)

/**
 * 服务器考试安排同步仓库：复用聊天服务器的固定证书 HTTPS 通道，无需聊天室开通审批。
 */
@Singleton
class ServerExamSyncRepository @Inject constructor(
    private val chatClient: ChatClient,
    private val countdownRepository: CountdownRepository,
) {
    suspend fun listClasses(query: String = ""): ServerExamClassCatalog {
        val payload = chatClient.listServerExamClasses(query)
        return ServerExamClassCatalog(
            term = payload.batch?.term.orEmpty(),
            classes = payload.classes.map {
                ServerExamClassOption(
                    className = it.className,
                    classKey = it.classKey,
                    examCount = it.examCount,
                )
            },
        )
    }

    suspend fun syncForClass(
        className: String,
        studentId: String = "",
        resetUserOverrides: Boolean = false,
    ): ServerExamSyncResult {
        val cleanClass = className.trim()
        val payload = chatClient.queryServerExams(
            className = cleanClass,
            studentId = studentId.trim(),
        )
        val batch = payload.batch
        if (batch == null) {
            return ServerExamSyncResult(
                hasServerBatch = false,
                term = "",
                matchedClassName = "",
                matchedByStudentId = false,
                serverExamCount = 0,
                activeServerExamCount = 0,
                modifiedCount = 0,
            )
        }
        val mapped = payload.exams.map { it.toCountdown() }
        val meta = ServerExamSyncMeta(
            term = batch.term,
            selectedClassName = cleanClass,
            matchedClassName = payload.matchedClassName,
            matchedByStudentId = payload.matchedByStudentId,
            syncedAtMillis = System.currentTimeMillis(),
            serverRowCount = mapped.size,
        )
        val merged = countdownRepository.applyServerExams(
            incoming = mapped,
            meta = meta,
            resetUserOverrides = resetUserOverrides,
        )
        val serverItems = merged.items.filter { it.isFromServer }
        return ServerExamSyncResult(
            hasServerBatch = true,
            term = batch.term,
            matchedClassName = payload.matchedClassName,
            matchedByStudentId = payload.matchedByStudentId,
            serverExamCount = mapped.size,
            activeServerExamCount = serverItems.size,
            modifiedCount = serverItems.count { it.userModified },
        )
    }

    internal companion object {
        fun ServerExamEntryDto.toCountdown(): CampusCountdown {
            val noteParts = buildList {
                if (teacher.isNotBlank()) add("任课：$teacher")
                if (weekNo.isNotBlank()) {
                    val dayPart = if (weekday.isNotBlank()) "周$weekday" else ""
                    add("第${weekNo}周$dayPart")
                }
                if (note.isNotBlank()) add(note)
            }
            return CampusCountdown(
                title = courseName,
                category = CountdownCategory.EXAM,
                date = examDate,
                time = timeRange.ifBlank { startTime },
                location = location.ifBlank {
                    listOf(roomPrimary, roomSecondary).filter { it.isNotBlank() }.joinToString(" / ")
                },
                note = noteParts.joinToString(" · "),
                sourceKey = sourceKey,
                userModified = false,
            )
        }
    }
}
