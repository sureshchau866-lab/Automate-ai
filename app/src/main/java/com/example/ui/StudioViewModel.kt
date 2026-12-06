package com.example.ui

import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.R
import com.example.ai.AutoDraftAiService
import com.example.data.CreditTransaction
import com.example.data.DraftProject
import com.example.data.ONE_BILLION_CREDITS
import com.example.data.StudioMode
import com.example.data.StudioRepository
import com.example.data.UiState
import com.example.data.UserCreditWallet
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "StudioViewModel"
private const val STOP_TIMEOUT_MS = 5000L

sealed interface GenerationUiState {
    data object Idle : GenerationUiState
    data class Loading(val mode: StudioMode) : GenerationUiState
    data class Streaming(val mode: StudioMode, val text: String) : GenerationUiState
    data class SuccessText(val title: String, val text: String, val creditsSpent: Long) : GenerationUiState
    data class SuccessImage(val title: String, val bitmap: Bitmap, val creditsSpent: Long) : GenerationUiState
    data class Error(val message: String) : GenerationUiState
}

data class SyncTelemetry(
    val isSyncing: Boolean = false,
    val lastLatencyMs: Long? = null,
    val errorMessage: String? = null
)

class StudioViewModel(
    private val repository: StudioRepository,
    private val aiService: AutoDraftAiService,
    val currentUserId: String,
    val displayName: String,
    val email: String?
) : ViewModel() {

    val walletState: StateFlow<UiState<UserCreditWallet?>> = repository.observeWallet(currentUserId)
        .map<UserCreditWallet?, UiState<UserCreditWallet?>> { UiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing wallet", rootError)
            emit(UiState.Error(rootError.localizedMessage ?: "Failed to sync credit wallet."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = UiState.Loading
        )

    val transactionsState: StateFlow<UiState<List<CreditTransaction>>> =
        repository.observeTransactions(currentUserId)
            .map<List<CreditTransaction>, UiState<List<CreditTransaction>>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing credit transactions", rootError)
                emit(UiState.Error(rootError.localizedMessage ?: "Failed to load credit ledger."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = UiState.Loading
            )

    val projectsState: StateFlow<UiState<List<DraftProject>>> =
        repository.observeProjects(currentUserId)
            .map<List<DraftProject>, UiState<List<DraftProject>>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing projects", rootError)
                emit(UiState.Error(rootError.localizedMessage ?: "Failed to load studio projects."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = UiState.Loading
            )

    private val _generationState = MutableStateFlow<GenerationUiState>(GenerationUiState.Idle)
    val generationState: StateFlow<GenerationUiState> = _generationState.asStateFlow()

    private val _syncTelemetry = MutableStateFlow(SyncTelemetry())
    val syncTelemetry: StateFlow<SyncTelemetry> = _syncTelemetry.asStateFlow()

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    init {
        initializeWallet()
    }

    fun initializeWallet() {
        viewModelScope.launch {
            _syncTelemetry.value = _syncTelemetry.value.copy(isSyncing = true, errorMessage = null)
            val result = repository.ensureMonthlyWallet(currentUserId, displayName, email)
            _syncTelemetry.value = if (result.isSuccess) {
                SyncTelemetry(isSyncing = false, lastLatencyMs = _syncTelemetry.value.lastLatencyMs)
            } else {
                SyncTelemetry(
                    isSyncing = false,
                    errorMessage = result.exceptionOrNull()?.localizedMessage ?: "Wallet sync failed."
                )
            }
        }
    }

    fun syncCreditsNow() {
        viewModelScope.launch {
            _syncTelemetry.value = _syncTelemetry.value.copy(isSyncing = true, errorMessage = null)
            val ensureResult = repository.ensureMonthlyWallet(currentUserId, displayName, email)
            if (ensureResult.isFailure) {
                _syncTelemetry.value = SyncTelemetry(
                    isSyncing = false,
                    errorMessage = ensureResult.exceptionOrNull()?.localizedMessage ?: "Sync failed."
                )
                return@launch
            }
            val syncResult = repository.forceServerSync(currentUserId)
            _syncTelemetry.value = syncResult.fold(
                onSuccess = { latency ->
                    _actionMessage.value = "Credit ledger synced with server (${latency}ms)"
                    SyncTelemetry(isSyncing = false, lastLatencyMs = latency)
                },
                onFailure = { err ->
                    SyncTelemetry(
                        isSyncing = false,
                        errorMessage = err.localizedMessage ?: "Server sync failed."
                    )
                }
            )
        }
    }

    fun generateDraft(
        mode: StudioMode,
        artStyle: String,
        rawTitle: String,
        rawPrompt: String
    ) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) {
            _generationState.value = GenerationUiState.Error("Please enter a creative prompt first.")
            return
        }

        val currentWallet = (walletState.value as? UiState.Success)?.data
        val availableCredits = currentWallet?.creditsRemaining ?: ONE_BILLION_CREDITS
        if (availableCredits < mode.creditCost) {
            _generationState.value = GenerationUiState.Error(
                "Insufficient credits: ${mode.creditCost} required, $availableCredits remaining."
            )
            return
        }

        val title = rawTitle.trim().ifBlank {
            prompt.lineSequence().firstOrNull()?.take(48) ?: "${mode.label} Draft"
        }.take(120)

        viewModelScope.launch {
            _generationState.value = GenerationUiState.Loading(mode)
            try {
                if (mode == StudioMode.SCENE) {
                    val bitmap = aiService.generateSceneBitmap(artStyle, prompt)
                    if (bitmap == null) {
                        _generationState.value = GenerationUiState.Error(
                            "No artwork was returned by the model. Please adjust your prompt."
                        )
                        return@launch
                    }
                    val previewBase64 = aiService.encodeThumbnailBase64(bitmap)
                    val commitResult = repository.commitStudioGeneration(
                        userId = currentUserId,
                        mode = mode,
                        artStyle = artStyle,
                        title = title,
                        prompt = prompt,
                        outputText = "Generated 2D $artStyle scene keyframe via ${mode.modelName}.",
                        imageBase64Preview = previewBase64
                    )
                    if (commitResult.isSuccess) {
                        _generationState.value = GenerationUiState.SuccessImage(
                            title = title,
                            bitmap = bitmap,
                            creditsSpent = mode.creditCost
                        )
                    } else {
                        _generationState.value = GenerationUiState.Error(
                            commitResult.exceptionOrNull()?.localizedMessage
                                ?: "Failed to sync credit deduction to cloud."
                        )
                    }
                } else {
                    val generatedText = aiService.streamStudioDraft(
                        mode = mode,
                        artStyle = artStyle,
                        prompt = prompt,
                        onChunk = { partial ->
                            _generationState.value = GenerationUiState.Streaming(mode, partial)
                        }
                    )
                    if (generatedText.isBlank()) {
                        _generationState.value = GenerationUiState.Error(
                            "Model returned an empty draft. Please try again."
                        )
                        return@launch
                    }
                    val commitResult = repository.commitStudioGeneration(
                        userId = currentUserId,
                        mode = mode,
                        artStyle = artStyle,
                        title = title,
                        prompt = prompt,
                        outputText = generatedText,
                        imageBase64Preview = null
                    )
                    if (commitResult.isSuccess) {
                        _generationState.value = GenerationUiState.SuccessText(
                            title = title,
                            text = generatedText,
                            creditsSpent = mode.creditCost
                        )
                    } else {
                        _generationState.value = GenerationUiState.Error(
                            commitResult.exceptionOrNull()?.localizedMessage
                                ?: "Draft generated, but failed to sync credit ledger."
                        )
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI generation timed out", e)
                _generationState.value = GenerationUiState.Error(
                    "Generation timed out. Please try a shorter prompt or retry."
                )
            } catch (e: QuotaExceededException) {
                Log.e(TAG, "AI quota exceeded", e)
                _generationState.value = GenerationUiState.Error(
                    "Gemini AI rate limit reached. Please retry shortly."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Generation failed", e)
                _generationState.value = GenerationUiState.Error(
                    e.localizedMessage ?: "Generation failed."
                )
            }
        }
    }

    fun deleteProject(projectId: String) {
        viewModelScope.launch {
            val result = repository.deleteProject(currentUserId, projectId)
            if (result.isFailure) {
                _actionMessage.value = result.exceptionOrNull()?.localizedMessage ?: "Failed to delete project."
            } else {
                _actionMessage.value = "Draft deleted"
            }
        }
    }

    fun clearGenerationResult() {
        _generationState.value = GenerationUiState.Idle
    }

    fun clearActionMessage() {
        _actionMessage.value = null
    }

    companion object {
        fun provideFactory(
            currentUserId: String,
            displayName: String,
            email: String?
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                StudioViewModel(
                    repository = StudioRepository(db),
                    aiService = AutoDraftAiService(),
                    currentUserId = currentUserId,
                    displayName = displayName,
                    email = email
                )
            }
        }
    }
}
