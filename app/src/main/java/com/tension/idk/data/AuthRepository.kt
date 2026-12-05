package com.tension.idk.data

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.SetOptions
import com.tension.idk.R
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout

sealed class AuthState {
    object Initial : AuthState()
    object Loading : AuthState()
    data class Authenticated(val user: FirebaseUser) : AuthState()
    data class TrialActive(val email: String, val trialEndMillis: Long, val remainingMillis: Long, val deviceId: String) : AuthState()
    data class DeviceMismatchError(val message: String) : AuthState()
    data class Error(val message: String) : AuthState()
}

sealed class TrialResult {
    data class Success(val email: String, val trialEndMillis: Long, val remainingMillis: Long) : TrialResult()
    data class Expired(val message: String = "Your free trial on this device has expired. Please contact the developer to get an authorized account.") : TrialResult()
    data class Error(val message: String) : TrialResult()
}

sealed class SignOutResult {
    object Success : SignOutResult()
    data class NetworkError(val message: String = "Internet connection required to unlink this device.") : SignOutResult()
    data class Error(val message: String) : SignOutResult()
}

class AuthRepository(private val context: Context) {

    private val auth: FirebaseAuth by lazy {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        FirebaseAuth.getInstance()
    }

    private val firestore: FirebaseFirestore by lazy {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        val databaseId = try {
            context.getString(R.string.firestore_database_id).takeIf { it.isNotBlank() && it != "(default)" }
        } catch (e: Exception) {
            null
        }
        if (!databaseId.isNullOrEmpty()) {
            FirebaseFirestore.getInstance(FirebaseApp.getInstance(), databaseId)
        } else {
            FirebaseFirestore.getInstance()
        }
    }

    private val prefs: SharedPreferences = context.getSharedPreferences("auth_prefs", Context.MODE_PRIVATE)
    private val TAG = "AuthRepository"

    val currentDeviceId: String
        get() = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown_device"

    val currentUser: FirebaseUser?
        get() = auth.currentUser

    val savedEmail: String
        get() = prefs.getString("saved_email", "") ?: ""

    val isRememberMe: Boolean
        get() = prefs.getBoolean("remember_me", false)

    val savedPassword: String
        get() = if (isRememberMe) prefs.getString("saved_password", "") ?: "" else ""

    val isTrialActive: Boolean
        get() = prefs.getBoolean("is_trial_active", false)

    val trialEmail: String
        get() = prefs.getString("trial_email", "") ?: ""

    val trialEndMillis: Long
        get() = prefs.getLong("trial_end_ms", 0L)

    fun setTrialActive(active: Boolean, email: String = "", trialEndMillis: Long = 0L) {
        val editor = prefs.edit()
        editor.putBoolean("is_trial_active", active)
        if (active) {
            editor.putString("trial_email", email)
            editor.putLong("trial_end_ms", trialEndMillis)
        } else {
            editor.remove("trial_email")
            editor.remove("trial_end_ms")
        }
        editor.apply()
    }

    fun saveEmail(email: String) {
        if (email.isNotBlank()) {
            prefs.edit().putString("saved_email", email.trim()).apply()
        }
    }

    fun saveCredentials(email: String, password: String, rememberMe: Boolean) {
        val editor = prefs.edit()
        editor.putBoolean("remember_me", rememberMe)
        if (email.isNotBlank()) {
            editor.putString("saved_email", email.trim())
        }
        if (rememberMe) {
            editor.putString("saved_password", password)
        } else {
            editor.remove("saved_password")
        }
        editor.apply()
    }

    fun isNetworkAvailable(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(network) ?: return false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (e: Exception) {
            false
        }
    }

    suspend fun verifyDeviceAndSignIn(user: FirebaseUser, emailHint: String? = null): AuthState {
        val uid = user.uid
        val rawEmail = emailHint?.takeIf { it.isNotBlank() } ?: user.email?.takeIf { it.isNotBlank() } ?: savedEmail
        val normalizedEmail = rawEmail.trim().lowercase()
        val deviceId = currentDeviceId
        val userDocRef = firestore.collection("users").document(normalizedEmail)

        return try {
            val snapshot = userDocRef.get().await()
            val boundDeviceId = snapshot.getString("boundDeviceId")

            if (boundDeviceId.isNullOrEmpty()) {
                // First login or previously unlinked: bind this device
                val userData = hashMapOf(
                    "userId" to uid,
                    "email" to normalizedEmail,
                    "boundDeviceId" to deviceId,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                userDocRef.set(userData).await()
                Log.i(TAG, "Bound user $normalizedEmail to device $deviceId")
                saveEmail(normalizedEmail)
                AuthState.Authenticated(user)
            } else if (boundDeviceId == deviceId) {
                // Matches bound device
                Log.i(TAG, "User $normalizedEmail device verified ($deviceId)")
                val userData = hashMapOf(
                    "userId" to uid,
                    "email" to normalizedEmail,
                    "boundDeviceId" to deviceId,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                userDocRef.set(userData, SetOptions.merge()).await()
                saveEmail(normalizedEmail)
                AuthState.Authenticated(user)
            } else {
                // Device mismatch!
                Log.w(TAG, "Device mismatch for user $normalizedEmail! Bound: $boundDeviceId, Current: $deviceId")
                auth.signOut()
                AuthState.DeviceMismatchError("Access denied: This account is already registered on a different device.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error verifying device ID: ${e.message}", e)
            auth.signOut()
            AuthState.Error(e.localizedMessage ?: "Failed to verify device authorization.")
        }
    }

    suspend fun signInWithEmailAndPassword(
        email: String,
        password: String,
        rememberMe: Boolean = false
    ): AuthState {
        return try {
            val cleanEmail = email.trim()
            val result = auth.signInWithEmailAndPassword(cleanEmail, password).await()
            val user = result.user ?: throw Exception("User object is null after sign in")
            val state = verifyDeviceAndSignIn(user, cleanEmail)
            if (state is AuthState.Authenticated) {
                saveCredentials(cleanEmail, password, rememberMe)
            }
            state
        } catch (e: Exception) {
            Log.e(TAG, "Sign in failed: ${e.message}", e)
            AuthState.Error(e.localizedMessage ?: "Invalid email or password.")
        }
    }

    suspend fun signInWithDeviceBinding(
        email: String,
        password: String,
        rememberMe: Boolean = false
    ): AuthState = signInWithEmailAndPassword(email, password, rememberMe)

    /**
     * Explicit Sign Out handler from Settings screen:
     * 1. Verifies internet connection. If offline, aborts and returns NetworkError without signing out.
     * 2. Updates users/{normalizedEmail} in Firestore by removing/clearing boundDeviceId.
     * 3. Only after the Firestore update succeeds, calls FirebaseAuth.signOut().
     */
    suspend fun unlinkDeviceAndSignOut(): SignOutResult {
        val user = auth.currentUser
        if (user == null) {
            auth.signOut()
            return SignOutResult.Success
        }

        // 1. Verify network connection first
        if (!isNetworkAvailable()) {
            Log.w(TAG, "Cannot sign out: No internet connection to unlink device.")
            return SignOutResult.NetworkError("Internet connection required to unlink this device.")
        }

        val rawEmail = user.email?.takeIf { it.isNotBlank() } ?: savedEmail
        val normalizedEmail = rawEmail.trim().lowercase()
        if (normalizedEmail.isEmpty()) {
            auth.signOut()
            return SignOutResult.Success
        }

        val userDocRef = firestore.collection("users").document(normalizedEmail)

        return try {
            // First, update the user's Firestore document (users/{normalizedEmail}) setting boundDeviceId to null/deleted.
            // Using transaction with timeout ensures it executes online against the server and fails immediately if offline.
            withTimeout(15000L) {
                firestore.runTransaction { transaction ->
                    val snapshot = transaction.get(userDocRef)
                    if (snapshot.exists()) {
                        transaction.update(userDocRef, "boundDeviceId", FieldValue.delete())
                        transaction.update(userDocRef, "updatedAt", FieldValue.serverTimestamp())
                    } else {
                        transaction.set(userDocRef, mapOf(
                            "email" to normalizedEmail,
                            "userId" to user.uid,
                            "boundDeviceId" to null,
                            "updatedAt" to FieldValue.serverTimestamp()
                        ), SetOptions.merge())
                    }
                }.await()
            }
            Log.i(TAG, "Successfully unlinked boundDeviceId in Firestore for user $normalizedEmail")

            // Only after the Firestore update succeeds, call FirebaseAuth.getInstance().signOut()
            auth.signOut()
            SignOutResult.Success
        } catch (e: Exception) {
            Log.e(TAG, "Error unlinking device during sign out: ${e.message}", e)
            val isNetworkIssue = !isNetworkAvailable() ||
                    e is FirebaseNetworkException ||
                    e is TimeoutCancellationException ||
                    e is java.io.IOException ||
                    (e is FirebaseFirestoreException && (
                        e.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                        e.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ||
                        e.message?.contains("offline", ignoreCase = true) == true ||
                        e.message?.contains("network", ignoreCase = true) == true
                    ))

            if (isNetworkIssue) {
                SignOutResult.NetworkError("Internet connection required to unlink this device.")
            } else {
                SignOutResult.Error(e.localizedMessage ?: "Failed to unlink this device.")
            }
        }
    }

    /**
     * Clears only local Firebase Auth instance cache without touching boundDeviceId in Firestore.
     * Used when app restarts so user must re-enter password while staying bound to this device.
     */
    fun clearLocalSessionOnly() {
        auth.signOut()
    }

    fun signOut() {
        auth.signOut()
    }

    suspend fun signOutAndUnbindDevice(): SignOutResult = unlinkDeviceAndSignOut()

    /**
     * Activates a new 1-day free trial on first use, or verifies existing trial status for this hardware device.
     * Prevents clock manipulation by forcing a write of FieldValue.serverTimestamp() to read back authoritative server time.
     * Prevents uninstall abuse by persisting deviceId in Firestore device_trials collection permanently.
     */
    suspend fun activateOrVerifyTrial(inputEmail: String): TrialResult {
        val deviceId = currentDeviceId
        val docRef = firestore.collection("device_trials").document(deviceId)

        return try {
            val initialSnapshot = docRef.get().await()

            if (initialSnapshot.exists()) {
                // Device already has an existing trial record in Firestore
                // Write server timestamp to prevent phone clock tampering
                docRef.set(mapOf("last_server_time" to FieldValue.serverTimestamp()), SetOptions.merge()).await()
                val snapshot = docRef.get().await()

                val trialEnd = snapshot.getTimestamp("trial_end")
                val serverTime = snapshot.getTimestamp("last_server_time")
                val nowMillis = serverTime?.toDate()?.time ?: System.currentTimeMillis()
                val trialEndMillis = trialEnd?.toDate()?.time ?: 0L

                if (trialEndMillis == 0L || nowMillis > trialEndMillis) {
                    setTrialActive(false)
                    TrialResult.Expired("Your free trial on this device has expired. Please contact the developer to get an authorized account.")
                } else {
                    val storedEmail = snapshot.getString("email") ?: inputEmail
                    val remainingMillis = trialEndMillis - nowMillis
                    setTrialActive(true, storedEmail, trialEndMillis)
                    TrialResult.Success(storedEmail, trialEndMillis, remainingMillis)
                }
            } else {
                // First-time trial for this device: validate email format
                val cleanEmail = inputEmail.trim()
                if (!android.util.Patterns.EMAIL_ADDRESS.matcher(cleanEmail).matches()) {
                    return TrialResult.Error("Please enter a valid email address.")
                }

                // Initial creation with server timestamps
                val trialDurationMillis = 24L * 60 * 60 * 1000L // 1 Day (24 hours)
                val initialData = hashMapOf(
                    "email" to cleanEmail,
                    "device_id" to deviceId,
                    "trial_start" to FieldValue.serverTimestamp(),
                    "status" to "active",
                    "last_server_time" to FieldValue.serverTimestamp()
                )
                docRef.set(initialData).await()

                // Read server timestamp to establish tamper-proof trial_end
                val readBack = docRef.get().await()
                val serverStartMillis = readBack.getTimestamp("trial_start")?.toDate()?.time ?: System.currentTimeMillis()
                val trialEndMillis = serverStartMillis + trialDurationMillis
                val trialEndTimestamp = com.google.firebase.Timestamp(java.util.Date(trialEndMillis))

                docRef.update(
                    mapOf(
                        "trial_end" to trialEndTimestamp,
                        "last_server_time" to FieldValue.serverTimestamp()
                    )
                ).await()

                setTrialActive(true, cleanEmail, trialEndMillis)
                TrialResult.Success(cleanEmail, trialEndMillis, trialDurationMillis)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error activating or verifying trial: ${e.message}", e)
            TrialResult.Error(e.localizedMessage ?: "Failed to verify trial status. Please check your internet connection.")
        }
    }

    /**
     * Re-verifies trial status on app start / resume to enforce clock tamper protection and expiration.
     */
    suspend fun verifyCurrentTrial(): TrialResult {
        val deviceId = currentDeviceId
        val docRef = firestore.collection("device_trials").document(deviceId)

        return try {
            docRef.set(mapOf("last_server_time" to FieldValue.serverTimestamp()), SetOptions.merge()).await()
            val snapshot = docRef.get().await()

            if (!snapshot.exists()) {
                setTrialActive(false)
                return TrialResult.Expired("Your free trial on this device has expired. Please contact the developer to get an authorized account.")
            }

            val trialEnd = snapshot.getTimestamp("trial_end")
            val serverTime = snapshot.getTimestamp("last_server_time")
            val nowMillis = serverTime?.toDate()?.time ?: System.currentTimeMillis()
            val trialEndMillis = trialEnd?.toDate()?.time ?: 0L

            if (trialEndMillis == 0L || nowMillis > trialEndMillis) {
                setTrialActive(false)
                TrialResult.Expired("Your free trial on this device has expired. Please contact the developer to get an authorized account.")
            } else {
                val email = snapshot.getString("email") ?: trialEmail
                val remainingMillis = trialEndMillis - nowMillis
                setTrialActive(true, email, trialEndMillis)
                TrialResult.Success(email, trialEndMillis, remainingMillis)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error verifying trial: ${e.message}", e)
            val cachedEnd = prefs.getLong("trial_end_ms", 0L)
            if (cachedEnd > 0L && System.currentTimeMillis() < cachedEnd) {
                val remaining = cachedEnd - System.currentTimeMillis()
                TrialResult.Success(trialEmail, cachedEnd, remaining)
            } else {
                setTrialActive(false)
                TrialResult.Error("Unable to verify trial: ${e.localizedMessage}")
            }
        }
    }

    fun signOutTrial() {
        setTrialActive(false)
    }
}
