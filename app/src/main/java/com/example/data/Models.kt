package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

const val ONE_BILLION_CREDITS: Long = 1_000_000_000L
const val PLAN_PRO_1B_MONTHLY: String = "PRO_1B_MONTHLY"

enum class StudioMode(
    val wireValue: String,
    val label: String,
    val actionType: String,
    val creditCost: Long,
    val modelName: String,
    val description: String
) {
    CHARACTER(
        wireValue = "CHARACTER",
        label = "2D Character",
        actionType = "CHARACTER_GEN",
        creditCost = 12_500L,
        modelName = "gemini-4-hydrogen",
        description = "Consistent character bible, poses & lip-sync cues"
    ),
    SCENE(
        wireValue = "SCENE",
        label = "Scene Art",
        actionType = "SCENE_IMAGE",
        creditCost = 45_000L,
        modelName = "gemini-nano-banana-2.1",
        description = "Generate 2D cartoon or anime keyframe artwork"
    ),
    STORYBOARD(
        wireValue = "STORYBOARD",
        label = "Storyboard",
        actionType = "STORYBOARD_DRAFT",
        creditCost = 18_000L,
        modelName = "gemini-4-hydrogen",
        description = "Multi-panel shot list, timing & camera moves"
    ),
    VOICEOVER(
        wireValue = "VOICEOVER",
        label = "Voiceover",
        actionType = "VOICEOVER_SCRIPT",
        creditCost = 8_500L,
        modelName = "gemini-4-hydrogen",
        description = "Dialogue script, pacing & SFX direction"
    );

    companion object {
        fun fromWire(raw: String?): StudioMode =
            entries.firstOrNull { it.wireValue == raw } ?: CHARACTER
    }
}

@Keep
@IgnoreExtraProperties
data class UserCreditWallet(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String? = null,
    val planName: String = PLAN_PRO_1B_MONTHLY,
    val monthlyQuota: Long = ONE_BILLION_CREDITS,
    val creditsRemaining: Long = ONE_BILLION_CREDITS,
    val creditsUsed: Long = 0L,
    val billingCycleKey: String = "",
    val syncStatus: String = "SYNCED",
    val sessionVerified: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CreditTransaction(
    @DocumentId val id: String = "",
    val userId: String = "",
    val actionType: String = "CHARACTER_GEN",
    val title: String = "",
    val modelUsed: String = "gemini-4-hydrogen",
    val creditsDelta: Long = 0L,
    val balanceAfter: Long = ONE_BILLION_CREDITS,
    val status: String = "COMMITTED",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class DraftProject(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val studioMode: String = StudioMode.CHARACTER.wireValue,
    val artStyle: String = "2D Cartoon",
    val prompt: String = "",
    val outputText: String? = null,
    val imageBase64Preview: String? = null,
    val creditsCost: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}
