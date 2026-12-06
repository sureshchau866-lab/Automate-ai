package com.example.data

import android.content.Context
import android.util.Log
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "StudioRepository"

class StudioRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun currentBillingCycleKey(): String {
        val formatter = SimpleDateFormat("yyyy-MM", Locale.US)
        return formatter.format(Date())
    }

    fun observeWallet(userId: String): Flow<UserCreditWallet?> = flow {
        require(userId.isNotBlank()) { "User ID must not be blank" }
        val docRef = db.collection("users").document(userId)
        emitAll(
            docRef.snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            UserCreditWallet::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else {
                        null
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, docRef.path)
                    }
                    throw error
                }
        )
    }

    fun observeTransactions(userId: String): Flow<List<CreditTransaction>> = flow {
        require(userId.isNotBlank()) { "User ID must not be blank" }
        val path = "users/$userId/transactions"
        emitAll(
            db.collection("users").document(userId).collection("transactions")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(50)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CreditTransaction::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeProjects(userId: String): Flow<List<DraftProject>> = flow {
        require(userId.isNotBlank()) { "User ID must not be blank" }
        val path = "users/$userId/projects"
        emitAll(
            db.collection("users").document(userId).collection("projects")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(30)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        DraftProject::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun ensureMonthlyWallet(
        userId: String,
        displayName: String,
        email: String?
    ): Result<Unit> {
        val docPath = "users/$userId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch." }
            val userRef = db.collection("users").document(uid)
            val safeName = displayName.trim().ifBlank { "Creator" }.take(100)
            val safeEmail = email?.trim()?.takeIf { it.isNotEmpty() }?.take(160)
            val cycleKey = currentBillingCycleKey()

            val snap = userRef.get().await()
            if (!snap.exists()) {
                val batch = db.batch()
                val walletPayload = buildMap<String, Any> {
                    put("userId", uid)
                    put("displayName", safeName)
                    if (safeEmail != null) put("email", safeEmail)
                    put("planName", PLAN_PRO_1B_MONTHLY)
                    put("monthlyQuota", ONE_BILLION_CREDITS)
                    put("creditsRemaining", ONE_BILLION_CREDITS)
                    put("creditsUsed", 0L)
                    put("billingCycleKey", cycleKey)
                    put("syncStatus", "SYNCED")
                    put("sessionVerified", true)
                    put("createdAt", FieldValue.serverTimestamp())
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                batch.set(userRef, walletPayload)

                val txRef = userRef.collection("transactions").document()
                batch.set(
                    txRef,
                    mapOf(
                        "userId" to uid,
                        "actionType" to "MONTHLY_RESET",
                        "title" to "1B Monthly Credit Allowance ($cycleKey)",
                        "modelUsed" to "autodraft-billing-sync",
                        "creditsDelta" to ONE_BILLION_CREDITS,
                        "balanceAfter" to ONE_BILLION_CREDITS,
                        "status" to "COMMITTED",
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                batch.commit().await()
            } else {
                val existingCycle = snap.getString("billingCycleKey") ?: ""
                if (existingCycle != cycleKey) {
                    val batch = db.batch()
                    batch.update(
                        userRef,
                        mapOf(
                            "creditsRemaining" to ONE_BILLION_CREDITS,
                            "creditsUsed" to 0L,
                            "billingCycleKey" to cycleKey,
                            "syncStatus" to "SYNCED",
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    val txRef = userRef.collection("transactions").document()
                    batch.set(
                        txRef,
                        mapOf(
                            "userId" to uid,
                            "actionType" to "MONTHLY_RESET",
                            "title" to "Monthly Cycle Renewal ($cycleKey)",
                            "modelUsed" to "autodraft-billing-sync",
                            "creditsDelta" to ONE_BILLION_CREDITS,
                            "balanceAfter" to ONE_BILLION_CREDITS,
                            "status" to "COMMITTED",
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    batch.commit().await()
                } else {
                    val updatePayload = buildMap<String, Any> {
                        put("displayName", safeName)
                        if (safeEmail != null) put("email", safeEmail)
                        put("syncStatus", "SYNCED")
                        put("sessionVerified", true)
                        put("updatedAt", FieldValue.serverTimestamp())
                    }
                    userRef.update(updatePayload).await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun commitStudioGeneration(
        userId: String,
        mode: StudioMode,
        artStyle: String,
        title: String,
        prompt: String,
        outputText: String?,
        imageBase64Preview: String?
    ): Result<String> {
        val docPath = "users/$userId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch." }
            val safeTitle = title.trim().ifBlank { "${mode.label} Draft" }.take(120)
            val safeStyle = artStyle.trim().ifBlank { "2D Cartoon" }.take(40)
            val safePrompt = prompt.trim().take(1000)
            require(safePrompt.isNotEmpty()) { "Prompt must not be empty." }
            val safeOutput = outputText?.trim()?.takeIf { it.isNotEmpty() }?.take(8000)
            val safeThumb = imageBase64Preview?.takeIf { it.length <= 300_000 }

            val userRef = db.collection("users").document(uid)
            val txRef = userRef.collection("transactions").document()
            val projRef = userRef.collection("projects").document()

            db.runTransaction { transaction ->
                val walletSnap = transaction.get(userRef)
                if (!walletSnap.exists()) {
                    throw IllegalStateException("Credit wallet is not initialized yet.")
                }
                val currentRemaining = walletSnap.getLong("creditsRemaining") ?: 0L
                val cost = mode.creditCost
                if (currentRemaining < cost) {
                    throw IllegalStateException(
                        "Insufficient credits ($currentRemaining remaining, $cost required)."
                    )
                }
                val newRemaining = currentRemaining - cost
                val newUsed = ONE_BILLION_CREDITS - newRemaining

                transaction.update(
                    userRef,
                    mapOf(
                        "creditsRemaining" to newRemaining,
                        "creditsUsed" to newUsed,
                        "syncStatus" to "SYNCED",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )

                transaction.set(
                    txRef,
                    mapOf(
                        "userId" to uid,
                        "actionType" to mode.actionType,
                        "title" to safeTitle,
                        "modelUsed" to mode.modelName.take(80),
                        "creditsDelta" to -cost,
                        "balanceAfter" to newRemaining,
                        "status" to "COMMITTED",
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )

                val projectPayload = buildMap<String, Any> {
                    put("userId", uid)
                    put("title", safeTitle)
                    put("studioMode", mode.wireValue)
                    put("artStyle", safeStyle)
                    put("prompt", safePrompt)
                    if (safeOutput != null) put("outputText", safeOutput)
                    if (safeThumb != null) put("imageBase64Preview", safeThumb)
                    put("creditsCost", cost)
                    put("createdAt", FieldValue.serverTimestamp())
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                transaction.set(projRef, projectPayload)
            }.await()

            Result.success(projRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun forceServerSync(userId: String): Result<Long> {
        val docPath = "users/$userId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch." }
            val startMs = System.currentTimeMillis()

            // Verify live Firebase Auth session token
            auth.currentUser?.getIdToken(false)?.await()

            val userRef = db.collection("users").document(uid)
            val serverSnap = userRef.get(Source.SERVER).await()
            val remaining = serverSnap.getLong("creditsRemaining") ?: ONE_BILLION_CREDITS

            val batch = db.batch()
            batch.update(
                userRef,
                mapOf(
                    "syncStatus" to "SYNCED",
                    "sessionVerified" to true,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            val txRef = userRef.collection("transactions").document()
            batch.set(
                txRef,
                mapOf(
                    "userId" to uid,
                    "actionType" to "API_SYNC_CHECK",
                    "title" to "Real-Time Server Balance Verified",
                    "modelUsed" to "firestore-server-sync",
                    "creditsDelta" to 0L,
                    "balanceAfter" to remaining,
                    "status" to "COMMITTED",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            batch.commit().await()

            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            Log.d(TAG, "Server credit sync completed in ${latency}ms; balance=$remaining")
            Result.success(latency)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteProject(userId: String, projectId: String): Result<Unit> {
        val docPath = "users/$userId/projects/$projectId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch." }
            require(projectId.isNotBlank()) { "Project ID must not be blank." }
            db.collection("users").document(uid)
                .collection("projects").document(projectId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }
}
