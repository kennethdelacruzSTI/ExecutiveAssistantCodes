package com.example.eaexecutiveassistant.features.subscription

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.eaexecutiveassistant.core.data.local.dao.AuditLogDao
import com.example.eaexecutiveassistant.core.data.local.entity.AuditLogEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.UUID
import javax.inject.Inject

enum class BillingCycle { MONTHLY, YEARLY }

enum class PaymentMethodType { GCASH, MAYA, CARD }

@HiltViewModel
class SubscriptionViewModel @Inject constructor(
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore,
    private val firebaseAuth: FirebaseAuth,
    private val auditLogDao: AuditLogDao
) : ViewModel() {

    val subscriptionPlan = prefs.subscriptionPlan.stateIn(viewModelScope, SharingStarted.Eagerly, "FREE")
    val billingCycle = prefs.billingCycle.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val subscriptionStatus = prefs.subscriptionStatus.stateIn(viewModelScope, SharingStarted.Eagerly, "ACTIVE")
    val isProUser = prefs.isProUser.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val userEmail = prefs.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    var selectedCycle by mutableStateOf(BillingCycle.MONTHLY)

    // Checkout form state
    var selectedPaymentMethod by mutableStateOf(PaymentMethodType.GCASH)
    var mobileNumber by mutableStateOf("")
    var cardName by mutableStateOf("")
    var cardNumber by mutableStateOf("")
    var cardExpiry by mutableStateOf("")
    var cardCvv by mutableStateOf("")

    var isProcessing by mutableStateOf(false)
    var formError by mutableStateOf<String?>(null)

    fun validateCheckoutForm(): Boolean {
        formError = null
        when (selectedPaymentMethod) {
            PaymentMethodType.GCASH, PaymentMethodType.MAYA -> {
                val cleanPhone = mobileNumber.replace("\\s|-".toRegex(), "")
                if (cleanPhone.length != 11 || !cleanPhone.startsWith("09") || !cleanPhone.all { it.isDigit() }) {
                    formError = "Please enter a valid 11-digit Philippine mobile number starting with 09."
                    return false
                }
            }
            PaymentMethodType.CARD -> {
                if (cardName.isBlank()) {
                    formError = "Please enter the cardholder name."
                    return false
                }
                val cleanCard = cardNumber.replace("\\s|-".toRegex(), "")
                if (cleanCard.length < 15 || cleanCard.length > 16 || !cleanCard.all { it.isDigit() }) {
                    formError = "Please enter a valid 16-digit card number."
                    return false
                }
                if (cardExpiry.length < 4 || !cardExpiry.contains("/")) {
                    formError = "Please enter expiry date in MM/YY format."
                    return false
                }
                if (cardCvv.length < 3 || !cardCvv.all { it.isDigit() }) {
                    formError = "Please enter a valid 3 or 4-digit CVV/CVC code."
                    return false
                }
            }
        }
        return true
    }

    fun processPayment(
        plan: String = "PRO",
        cycle: BillingCycle = selectedCycle,
        amount: String,
        onSuccess: (refId: String, methodDisplay: String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!validateCheckoutForm()) return

        viewModelScope.launch {
            isProcessing = true
            try {
                // Simulate secure payment gateway processing latency
                delay(1600)

                val uid = firebaseAuth.currentUser?.uid ?: prefs.userId.stateIn(viewModelScope).value ?: ""
                val refId = "TXN-2026-${(100000..999999).random()}"
                val cycleStr = cycle.name
                val now = System.currentTimeMillis()

                val methodDisplay = when (selectedPaymentMethod) {
                    PaymentMethodType.GCASH -> "GCash (${mobileNumber.take(4)}****${mobileNumber.takeLast(3)})"
                    PaymentMethodType.MAYA -> "Maya (${mobileNumber.take(4)}****${mobileNumber.takeLast(3)})"
                    PaymentMethodType.CARD -> "Card (**** ${cardNumber.takeLast(4)})"
                }

                if (uid.isNotBlank()) {
                    val updateData = hashMapOf<String, Any>(
                        "subscriptionPlan" to plan,
                        "billingCycle" to cycleStr,
                        "subscriptionStatus" to "ACTIVE",
                        "lastTransactionId" to refId,
                        "subscriptionUpdatedAt" to now,
                        "updatedAt" to now
                    )
                    try {
                        firestore.collection("users").document(uid)
                            .set(updateData, SetOptions.merge())
                            .await()
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }

                    try {
                        auditLogDao.insertLog(
                            AuditLogEntity(
                                id = UUID.randomUUID().toString(),
                                userId = uid,
                                action = "SUBSCRIBE_PRO",
                                entityType = "BILLING",
                                entityId = refId,
                                details = "Subscribed to Pro Plan ($cycleStr) via $methodDisplay - Amount: $amount"
                            )
                        )
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }

                // Update local preferences
                prefs.updateSubscription(
                    plan = plan,
                    cycle = cycleStr,
                    transactionId = refId,
                    status = "ACTIVE",
                    updatedAt = now
                )

                onSuccess(refId, methodDisplay)
            } catch (e: Exception) {
                onError(e.message ?: "Payment processing failed. Please try again.")
            } finally {
                isProcessing = false
            }
        }
    }
}
