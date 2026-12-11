package com.beamjason.xiaorichang.data

import com.beamjason.xiaorichang.net.CampusClient
import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.net.CampusServiceRejectedException
import com.beamjason.xiaorichang.net.CampusSessionExpiredException
import com.beamjason.xiaorichang.net.CasLoginClient
import com.beamjason.xiaorichang.net.PortalClient
import com.beamjason.xiaorichang.net.PortalDormAddress
import com.beamjason.xiaorichang.net.PortalToken
import com.beamjason.xiaorichang.net.SchoolAccount
import com.beamjason.xiaorichang.net.SchoolEndpoints
import com.beamjason.xiaorichang.net.SchoolLoginFailure
import com.beamjason.xiaorichang.security.SecureStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.security.SecureRandom

interface CredentialStore {
    fun get(name: String): ByteArray?
    fun put(name: String, clearText: ByteArray)
    fun remove(name: String)
}

class SecureCredentialStore(private val store: SecureStore) : CredentialStore {
    override fun get(name: String): ByteArray? = store.get(name)
    override fun put(name: String, clearText: ByteArray) = store.put(name, clearText)
    override fun remove(name: String) = store.remove(name)
}

data class DirectLoginResult(
    val campus: CampusConfig,
    val account: SchoolAccount
)

sealed interface RenewOutcome {
    data class Renewed(val campus: CampusConfig) : RenewOutcome
    data class Failed(val error: Exception) : RenewOutcome
    data object NeedsLogin : RenewOutcome
}

/**
 * Manages encrypted school credentials (`SchoolAccount`, `PortalToken`, `loginDeviceId`)
 * and single-flight automatic session renewal, mirroring iOS `SchoolSession+SavedPassword`
 * and `SchoolSession+PortalToken`.
 *
 * Designed to be reusable from both `CampusViewModel` and future background workers / widgets.
 */
class SchoolSessionRenewer(
    private val store: CredentialStore,
    private val casClient: CasLoginClient = CasLoginClient(),
    private val portalClient: PortalClient = PortalClient(),
    private val campusClient: CampusClient = CampusClient(),
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private val authMutex = Mutex()
    private val random = SecureRandom()

    fun savedAccount(): SchoolAccount? = readJson(KEY_ACCOUNT)?.let(SchoolAccount::read)

    fun savedPortalToken(): PortalToken? = readJson(KEY_PORTAL_TOKEN)?.let(PortalToken::read)

    /**
     * Direct CAS password login + immediate exchange for a live ecykt [CampusConfig].
     */
    suspend fun loginWithPassword(
        rawAccount: String,
        password: String,
        savePassword: Boolean,
        previousCampus: CampusConfig? = null
    ): DirectLoginResult = authMutex.withLock {
        val account = rawAccount.trim()
        require(account.isNotEmpty() && password.isNotEmpty()) { "请输入学号和密码" }
        val visitorId = getOrCreateLoginDeviceId() ?: throw SchoolLoginFailure.CannotSave()

        val token = casClient.login(account = account, password = password, visitorId = visitorId)
        val entry = portalClient.eCardEntry(token)
        val dormRaw = runCatching { portalClient.dormAddress(token) }.getOrNull()
        val ua = previousCampus?.userAgent?.takeIf { it.isNotBlank() } ?: SchoolEndpoints.DEFAULT_USER_AGENT
        val base = campusClient.exchangeTicket(
            ticket = entry.ticket,
            areaCode = entry.areaCode,
            userAgent = ua,
            previous = previousCampus
        )
        val portalDorm = dormRaw?.takeIf { it.isNotBlank() } ?: base.portalDormAddress
        val shortDorm = PortalDormAddress.parse(portalDorm)?.shortRoom.orEmpty()
        val finalCampus = base.copy(
            portalDormAddress = portalDorm,
            dorm = base.dorm.ifBlank { shortDorm }
        )

        val storedAccount = SchoolAccount(
            account = account,
            password = if (savePassword) password else null,
            paused = false,
            unansweredAtMs = null
        )
        runCatching {
            writeJson(KEY_PORTAL_TOKEN, token.json())
            writeJson(KEY_ACCOUNT, storedAccount.json())
        }.onFailure {
            throw SchoolLoginFailure.CannotSave()
        }
        DirectLoginResult(campus = finalCampus, account = storedAccount)
    }

    /**
     * Attempts to renew an expired ecykt session:
     * 1. Reuse stored usable `PortalToken` if present.
     * 2. Fall back to one saved-password CAS login (with pre-send unanswered hold and
     *    automatic pause on credential refusal so repeated retries cannot lock the account).
     */
    suspend fun renewSession(
        expiredCampus: CampusConfig,
        currentCampus: () -> CampusConfig,
        onRenewed: (CampusConfig) -> Unit
    ): RenewOutcome = authMutex.withLock {
        val latest = currentCampus()
        if (latest.configured && (latest.token != expiredCampus.token || latest.syscustid != expiredCampus.syscustid)) {
            return RenewOutcome.Renewed(latest)
        }

        val now = nowMs()
        val ua = latest.userAgent.ifBlank { SchoolEndpoints.DEFAULT_USER_AGENT }
        val portalToken = savedPortalToken()
        if (portalToken != null && portalToken.isUsableAt(now)) {
            try {
                val fresh = exchangePortalToken(portalToken, ua, latest)
                // Portal worked again: lift any previous no-answer hold.
                savedAccount()?.takeIf { it.unansweredAtMs != null }?.let { acc ->
                    runCatching { writeJson(KEY_ACCOUNT, acc.copy(unansweredAtMs = null).json()) }
                }
                onRenewed(fresh)
                return RenewOutcome.Renewed(fresh)
            } catch (e: CancellationException) {
                throw e
            } catch (_: CampusSessionExpiredException) {
                // Portal token is dead; fall through to saved password if available.
            } catch (_: CampusServiceRejectedException) {
                return RenewOutcome.NeedsLogin
            } catch (e: Exception) {
                // Transient network error while portal token is still valid: do not spend a password attempt.
                return RenewOutcome.Failed(e)
            }
        }

        val saved = savedAccount() ?: return RenewOutcome.NeedsLogin
        val savedPassword = saved.automaticPassword(now) ?: return RenewOutcome.NeedsLogin
        val visitorId = getOrCreateLoginDeviceId() ?: return RenewOutcome.Failed(SchoolLoginFailure.CannotSave())

        // Record hold BEFORE the password leaves the device so an unanswered attempt cools down for 6h.
        val sentAt = nowMs()
        val heldAccount = saved.copy(unansweredAtMs = sentAt)
        runCatching { writeJson(KEY_ACCOUNT, heldAccount.json()) }
            .onFailure { return RenewOutcome.Failed(SchoolLoginFailure.CannotSave()) }

        val freshToken = try {
            casClient.login(account = saved.account, password = savedPassword, visitorId = visitorId)
        } catch (e: CancellationException) {
            // Cancelled before completion -> keep hold if password may already have been sent.
            throw e
        } catch (e: SchoolLoginFailure.Offline) {
            liftHoldIfUnchanged(heldAccount, sentAt)
            return RenewOutcome.Failed(e)
        } catch (e: SchoolLoginFailure.NoAnswer) {
            // Keep the 6h hold written before sending.
            return RenewOutcome.Failed(e)
        } catch (_: SchoolLoginFailure) {
            // Definite refusal (wrong password, locked, captcha, MFA, password change): pause auto-login.
            pauseAccountIfUnchanged(heldAccount)
            return RenewOutcome.NeedsLogin
        } catch (e: Exception) {
            return RenewOutcome.Failed(e)
        }

        // Persist the newly minted portal token right away so subsequent retries do not re-send the password.
        runCatching { writeJson(KEY_PORTAL_TOKEN, freshToken.json()) }

        return try {
            val freshCampus = exchangePortalToken(freshToken, ua, latest)
            liftHoldIfUnchanged(heldAccount, sentAt)
            onRenewed(freshCampus)
            RenewOutcome.Renewed(freshCampus)
        } catch (e: CancellationException) {
            throw e
        } catch (_: CampusServiceRejectedException) {
            pauseAccountIfUnchanged(heldAccount)
            RenewOutcome.NeedsLogin
        } catch (e: Exception) {
            RenewOutcome.Failed(e)
        }
    }

    /** Clears only the saved password while keeping the masked account label if present. */
    fun clearSavedPassword(): SchoolAccount? {
        val current = savedAccount() ?: return null
        val updated = current.copy(password = null, paused = false, unansweredAtMs = null)
        writeJson(KEY_ACCOUNT, updated.json())
        return updated
    }

    /** Called after a WebView login so stale saved passwords from a different login are never reused. */
    fun onWebLoginSuccess() {
        runCatching { store.remove(KEY_PORTAL_TOKEN) }
        val current = savedAccount() ?: return
        if (!current.password.isNullOrEmpty() || current.paused || current.unansweredAtMs != null) {
            runCatching { store.remove(KEY_ACCOUNT) }
        }
    }

    fun clearAllCredentials() {
        runCatching { store.remove(KEY_ACCOUNT) }
        runCatching { store.remove(KEY_PORTAL_TOKEN) }
    }

    private suspend fun exchangePortalToken(
        token: PortalToken,
        userAgent: String,
        previous: CampusConfig
    ): CampusConfig {
        val entry = portalClient.eCardEntry(token)
        val fresh = campusClient.exchangeTicket(
            ticket = entry.ticket,
            areaCode = entry.areaCode,
            userAgent = userAgent,
            previous = previous
        )
        return fresh.copy(
            dorm = fresh.dorm.ifBlank { previous.dorm },
            buildingId = fresh.buildingId.ifBlank { previous.buildingId },
            meterId = fresh.meterId.ifBlank { previous.meterId },
            portalDormAddress = fresh.portalDormAddress.ifBlank { previous.portalDormAddress }
        )
    }

    private fun liftHoldIfUnchanged(expected: SchoolAccount, sentAt: Long) {
        runCatching {
            val current = savedAccount() ?: return
            if (current.account == expected.account && current.password == expected.password && current.unansweredAtMs == sentAt) {
                writeJson(KEY_ACCOUNT, current.copy(unansweredAtMs = null).json())
            }
        }
    }

    private fun pauseAccountIfUnchanged(expected: SchoolAccount) {
        runCatching {
            val current = savedAccount() ?: return
            if (current.account == expected.account && current.password == expected.password) {
                writeJson(KEY_ACCOUNT, current.copy(paused = true, unansweredAtMs = null).json())
            }
        }
    }

    private fun getOrCreateLoginDeviceId(): String? {
        val existing = runCatching { store.get(KEY_DEVICE_ID)?.toString(Charsets.UTF_8)?.trim() }.getOrNull()
        if (!existing.isNullOrEmpty() && existing.length == 32) return existing
        val bytes = ByteArray(16).also(random::nextBytes)
        val fresh = bytes.joinToString("") { "%02x".format(it) }
        return runCatching {
            store.put(KEY_DEVICE_ID, fresh.toByteArray(Charsets.UTF_8))
            fresh
        }.getOrNull()
    }

    private fun readJson(key: String): JSONObject? = runCatching {
        store.get(key)?.let { JSONObject(it.toString(Charsets.UTF_8)) }
    }.getOrNull()

    private fun writeJson(key: String, value: JSONObject) {
        store.put(key, value.toString().toByteArray(Charsets.UTF_8))
    }

    companion object {
        internal const val KEY_ACCOUNT = "school.account.v1"
        internal const val KEY_PORTAL_TOKEN = "school.portal-token.v1"
        internal const val KEY_DEVICE_ID = "school.login-device-id.v1"
    }
}
