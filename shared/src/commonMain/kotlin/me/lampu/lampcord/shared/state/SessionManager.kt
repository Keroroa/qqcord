package me.lampu.lampcord.shared.state

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.lampu.lampcord.shared.api.AuthApi
import me.lampu.lampcord.shared.api.ForgotPasswordResult
import me.lampu.lampcord.shared.api.TokenVerifyResult
import me.lampu.lampcord.shared.auth.PasskeyProvider
import me.lampu.lampcord.shared.auth.PasskeyResult
import me.lampu.lampcord.shared.gateway.GatewayManager
import me.lampu.lampcord.shared.gateway.VoiceGatewayManager
import me.lampu.lampcord.shared.model.LoginRequest
import me.lampu.lampcord.shared.model.LoginResponse
import me.lampu.lampcord.shared.model.MFALoginRequest
import me.lampu.lampcord.shared.model.User
import me.lampu.lampcord.shared.notifications.MessageNotifier
import me.lampu.lampcord.shared.notifications.PushTokenRegistrar
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.ui.qq.QQAccountSnapshotStore
import me.lampu.lampcord.shared.ui.qq.QQDraftPersistence
import me.lampu.lampcord.shared.ui.qq.QQPreviewCache
import me.lampu.lampcord.shared.ui.qq.QQReplyLaterStore
import me.lampu.lampcord.shared.update.UpdateManager
import me.lampu.lampcord.shared.utils.Logging
import me.lampu.lampcord.shared.utils.PlatformLock
import me.lampu.lampcord.shared.utils.platformSynchronized

sealed class AddAccountResult {
    data class Activated(val user: User, val updatedExisting: Boolean) : AddAccountResult()
    data class SavedOnly(val user: User, val updatedExisting: Boolean) : AddAccountResult()
    data object InvalidToken : AddAccountResult()
    data object RateLimited : AddAccountResult()
    data class NetworkError(val message: String) : AddAccountResult()
}

class SessionManager(
    val gatewayManager: GatewayManager,
    val voiceGatewayManager: VoiceGatewayManager,
    val authApi: AuthApi,
    val navigationStore: NavigationStore,
    val tokenStore: TokenStore,
    val userStore: UserStore,
    val gatewayHandler: GatewayHandler,
    val entityStore: EntityStore,
    val readStateStore: ReadStateStore,
    val userGuildSettingsStore: UserGuildSettingsStore,
    val presenceStore: PresenceStore,
    val relationshipStore: RelationshipStore,
    val guildStore: GuildStore,
    val memberListStore: MemberListStore,
    val messageStore: MessageStore,
    val typingStore: TypingStore,
    val commandStore: CommandStore,
    val voiceStore: VoiceStore,
    val updateManager: UpdateManager,
    val themeStore: ThemeStore,
    val pushTokenRegistrar: PushTokenRegistrar? = null,
    private val notifier: MessageNotifier? = null,
    private val profileStore: ProfileStore? = null,
    private val searchStore: SearchStore? = null,
    private val autocompleteStore: AutocompleteStore? = null,
    private val mentionsStore: MentionsStore? = null,
    private val finderStore: FinderStore? = null,
    private val experimentStore: ExperimentStore? = null,
    private val settingsStore: SettingsStore? = null,
    private val notificationStore: NotificationStore? = null,
    private val appErrorStore: AppErrorStore? = null,
    private val aiTranslationStore: AiTranslationStore? = null,
    private val favoritesStore: FavoritesStore? = null,
    private val dmCategoriesStore: DmCategoriesStore? = null,
    private val channelNavigator: ChannelNavigator? = null,
) {
    private val scope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.Main +
            CoroutineExceptionHandler { _, throwable ->
                Logging.e(
                    tag = "SessionManager",
                    message = "Uncaught exception in session scope",
                    throwable = throwable
                )
            }
    )

    private val sessionLock = PlatformLock()
    private var activeEpoch: Long = 0L
    private var activeToken: String = ""
    private var expectedTargetUserId: String? = null
    private var rollbackToken: String? = null
    private var rollbackAccountName: String? = null
    private var isRollbackAttempt: Boolean = false
    private var switchTargetDisplayName: String? = null
    private var loginFingerprint: String? = null
    private var activeDispatchJob: kotlinx.coroutines.Job? = null
    private var pendingColdStartNotification: Triple<String, String?, String>? = null

    fun queuePendingNotification(channelId: String, guildId: String?, expectedAccountId: String) {
        if (channelId.isBlank() || expectedAccountId.isBlank()) return
        platformSynchronized(sessionLock) {
            pendingColdStartNotification = Triple(channelId, guildId, expectedAccountId)
        }
    }

    private fun consumePendingNotificationForUser(userId: String): Boolean {
        val pendingNotif = platformSynchronized(sessionLock) {
            val p = pendingColdStartNotification
            pendingColdStartNotification = null
            p
        } ?: return false
        if (pendingNotif.third != userId) return false
        val navigator = channelNavigator
        if (navigator != null) {
            navigator.navigateToChannel(pendingNotif.first, pendingNotif.second)
        } else {
            navigationStore.selectChannelById(pendingNotif.first, explicitlySelected = true)
        }
        return true
    }

    private val _sessionEpoch = MutableStateFlow(0L)
    val sessionEpoch: StateFlow<Long> = _sessionEpoch.asStateFlow()

    private val _isSwitchingAccount = MutableStateFlow(false)
    val isSwitchingAccount: StateFlow<Boolean> = _isSwitchingAccount.asStateFlow()

    private val _connectingAccount = MutableStateFlow<SavedAccount?>(null)
    val connectingAccount: StateFlow<SavedAccount?> = _connectingAccount.asStateFlow()

    private val _accountNotice = MutableStateFlow<String?>(null)
    val accountNotice: StateFlow<String?> = _accountNotice.asStateFlow()

    fun clearAccountNotice() {
        _accountNotice.value = null
    }

    private fun postNotice(message: String) {
        _accountNotice.value = message
    }

    init {
        gatewayHandler.onReadySessionCommit = { user, payloadToken, payloadEpoch ->
            handleReadyCommit(user, payloadToken, payloadEpoch)
        }
        gatewayHandler.onReadyNavigationHook = { userId ->
            consumePendingNotificationForUser(userId)
        }
        gatewayHandler.isEpochCurrent = { epoch ->
            platformSynchronized(sessionLock) { activeToken.isNotEmpty() && epoch == activeEpoch }
        }
        gatewayHandler.onResumedSession = { epoch ->
            val current = platformSynchronized(sessionLock) { activeToken.isNotEmpty() && epoch == activeEpoch }
            if (current) {
                _isSwitchingAccount.value = false
            }
        }

        scope.launch {
            gatewayManager.events.collect { payload ->
                try {
                    val isCurrent = platformSynchronized(sessionLock) {
                        val currentTok = activeToken
                        val payloadTok = payload.authToken?.trim().orEmpty()
                        currentTok.isNotEmpty() &&
                            payload.sessionEpoch == activeEpoch &&
                            payloadTok == currentTok
                    }
                    if (!isCurrent) {
                        Logging.d(
                            "SessionManager",
                            "Dropping stale gateway event ${payload.t} (epoch=${payload.sessionEpoch}, active=$activeEpoch)"
                        )
                        return@collect
                    }

                    if (payload.op == -1 && payload.t == "AUTH_FAILED") {
                        checkAuthRejection(
                            failedToken = payload.authToken?.trim().orEmpty(),
                            failedEpoch = payload.sessionEpoch,
                            gatewayRejected = true
                        )
                    } else {
                        // Run event handling on Main (same thread as teardownSessionInternal/clearAllStores)
                        // inside a tracked cancellable job so account switches cannot race with READY/DISPATCH writes.
                        val dispatchJob = kotlinx.coroutines.Job(scope.coroutineContext[kotlinx.coroutines.Job])
                        platformSynchronized(sessionLock) { activeDispatchJob = dispatchJob }
                        try {
                            withContext(Dispatchers.Main + dispatchJob) {
                                val stillCurrent = platformSynchronized(sessionLock) {
                                    activeToken.isNotEmpty() && payload.sessionEpoch == activeEpoch
                                }
                                if (stillCurrent) {
                                    gatewayHandler.handleGatewayEvent(payload)
                                }
                            }
                        } finally {
                            platformSynchronized(sessionLock) {
                                if (activeDispatchJob === dispatchJob) activeDispatchJob = null
                            }
                            dispatchJob.complete()
                        }
                    }
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logging.e(
                        tag = "SessionManager",
                        message = "Failed to handle gateway event ${payload.op}:${payload.t}",
                        throwable = e
                    )
                }
            }
        }

        scope.launch {
            // Coalesce bursts from parallel startup requests. Only one REST check runs at a time.
            var checkedEpoch = -1L
            var lastCheck = kotlin.time.TimeSource.Monotonic.markNow()
            authApi.rest.unauthorizedEvents.conflate().collect { event ->
                if (event.sessionEpoch == checkedEpoch && lastCheck.elapsedNow().inWholeSeconds < 10) return@collect
                if (!isCurrentSession(event.token, event.sessionEpoch)) return@collect
                checkedEpoch = event.sessionEpoch
                lastCheck = kotlin.time.TimeSource.Monotonic.markNow()
                checkAuthRejection(event.token, event.sessionEpoch, gatewayRejected = false)
            }
        }

        val savedToken = Settings.shared.discordToken.trim()
        if (savedToken.isNotBlank()) {
            connect(savedToken)
        }
    }

    private fun handleReadyCommit(user: User, payloadToken: String, payloadEpoch: Long): Boolean {
        var rollbackCandidateToken: String? = null
        var mismatchNotice: String? = null
        var switchSuccessNotice: String? = null

        val accepted = platformSynchronized(sessionLock) {
            if (payloadEpoch != activeEpoch || activeToken.isEmpty() || payloadToken != activeToken) {
                return@platformSynchronized false
            }
            val expected = expectedTargetUserId
            if (expected != null && user.id != expected) {
                rollbackCandidateToken = rollbackToken?.takeIf { it.isNotBlank() && !isRollbackAttempt }
                mismatchNotice = "目标账号身份校验不一致，已取消本次切换"
                // Immediately invalidate this epoch so no subsequent events from the wrong user slip through
                activeEpoch += 1
                activeToken = ""
                expectedTargetUserId = null
                return@platformSynchronized false
            }
            // Commit session
            Settings.shared.discordToken = activeToken
            Settings.shared.activeAccountScopeId = user.id
            QQPreviewCache.setActiveAccount(user.id)
            QQDraftPersistence.setActiveAccount(user.id)
            QQDraftPersistence.loadInto(messageStore.draftMessages)
            QQReplyLaterStore.setActiveAccount(user.id)
            settingsStore?.setActiveAccount(user.id)
            favoritesStore?.setActiveAccount(user.id)
            dmCategoriesStore?.setActiveAccount(user.id)
            searchStore?.setActiveAccount(user.id)
            expectedTargetUserId = null
            rollbackToken = null
            rollbackAccountName = null
            isRollbackAttempt = false
            val targetName = switchTargetDisplayName
            switchTargetDisplayName = null
            if (targetName != null) {
                switchSuccessNotice = "已切换至 ${user.global_name ?: user.username ?: targetName}"
            }
            true
        }

        if (accepted) {
            _isSwitchingAccount.value = false
            _connectingAccount.value = tokenStore.findByUserId(user.id)
            switchSuccessNotice?.let { postNotice(it) }
            return true
        }

        if (mismatchNotice != null) {
            scope.launch {
                val rb = rollbackCandidateToken
                if (rb != null) {
                    performRollback(rb, mismatchNotice!!)
                } else {
                    disconnect()
                    postNotice(mismatchNotice!!)
                }
            }
        }
        return false
    }

    private fun isCurrentSession(token: String, epoch: Long): Boolean =
        platformSynchronized(sessionLock) { token.isNotBlank() && epoch == activeEpoch && token == activeToken }

    private suspend fun checkAuthRejection(failedToken: String, failedEpoch: Long, gatewayRejected: Boolean) {
        val decision = checkSessionRejection(
            gatewayRejected = gatewayRejected,
            isCurrent = { isCurrentSession(failedToken, failedEpoch) && (!gatewayRejected || !gatewayManager.isLive) },
            verify = { authApi.verifyToken(failedToken) }
        )
        val source = if (gatewayRejected) "gateway 4004" else "REST 401"
        Logging.w("SessionManager", "$source, epoch=$failedEpoch, decision=$decision")
        when (decision) {
            SessionAuthDecision.KEEP -> Unit
            SessionAuthDecision.EXPIRE -> handleAuthExpired(failedToken, failedEpoch)
            SessionAuthDecision.STOP_GATEWAY -> {
                // Do not scrub a saved account unless Discord rejected its identity check.
                val fallback = platformSynchronized(sessionLock) {
                    rollbackToken?.takeIf { it.isNotBlank() && it != failedToken && !isRollbackAttempt }
                }
                val notice = "Discord 拒绝了实时连接（4004），已保留账号。请检查网络后点击账号重试。"
                if (fallback != null) {
                    performRollback(fallback, notice)
                } else {
                    disconnect()
                    postNotice(notice)
                }
            }
        }
    }

    private fun handleAuthExpired(failedToken: String, failedEpoch: Long) {
        if (failedToken.isBlank()) return
        var rbToken: String? = null
        var rbName: String? = null
        var targetUserId: String? = null
        var shouldAct = false

        platformSynchronized(sessionLock) {
            if (failedEpoch != activeEpoch || failedToken != activeToken) return@platformSynchronized
            shouldAct = true
            targetUserId = expectedTargetUserId
            if (!isRollbackAttempt && !rollbackToken.isNullOrBlank() && rollbackToken != failedToken) {
                rbToken = rollbackToken
                rbName = rollbackAccountName
            }
        }
        if (!shouldAct) return

        val expiredAccount = tokenStore.markAccountExpired(token = failedToken, userId = targetUserId)
        val expiredLabel = expiredAccount?.user?.let { it.global_name ?: it.username } ?: "该账号"

        val fallback = rbToken
        if (fallback != null) {
            val backLabel = rbName ?: tokenStore.findByToken(fallback)?.user?.let { it.global_name ?: it.username } ?: "原账号"
            performRollback(fallback, "账号「$expiredLabel」登录已失效，已自动切回「$backLabel」")
        } else {
            disconnect()
            postNotice("账号「$expiredLabel」登录已失效，请重新登录或切换其他账号")
        }
    }

    private fun performRollback(targetToken: String, notice: String) {
        val targetAcc = tokenStore.findByToken(targetToken)
        teardownSessionInternal(clearPersistedToken = false)
        val nextEpoch = platformSynchronized(sessionLock) {
            activeEpoch += 1
            activeToken = targetToken
            expectedTargetUserId = targetAcc?.user?.id
            rollbackToken = null
            rollbackAccountName = null
            isRollbackAttempt = true
            switchTargetDisplayName = null
            activeEpoch
        }
        _sessionEpoch.value = nextEpoch
        _connectingAccount.value = targetAcc
        _isSwitchingAccount.value = true
        beginConnectInternal(targetToken, nextEpoch, targetAcc?.user?.id, persistTokenNow = true)
        postNotice(notice)
    }

    /**
     * Connects a fresh session. If a different account is already active/connected,
     * delegates to [switchAccount] so stores and gateways are always cleanly isolated.
     */
    fun connect(token: String) {
        val clean = token.trim()
        if (clean.isEmpty()) return
        val hasExistingSession = platformSynchronized(sessionLock) {
            activeToken.isNotEmpty() && activeToken != clean
        }
        if (hasExistingSession || navigationStore.isConnected) {
            switchAccount(clean)
            return
        }
        val knownAccount = tokenStore.findByToken(clean)
        val nextEpoch = platformSynchronized(sessionLock) {
            activeEpoch += 1
            activeToken = clean
            expectedTargetUserId = knownAccount?.user?.id
            rollbackToken = null
            rollbackAccountName = null
            isRollbackAttempt = false
            switchTargetDisplayName = null
            activeEpoch
        }
        _sessionEpoch.value = nextEpoch
        _connectingAccount.value = knownAccount
        beginConnectInternal(clean, nextEpoch, knownAccount?.user?.id, persistTokenNow = true)
    }

    private fun beginConnectInternal(
        cleanToken: String,
        epoch: Long,
        knownUserId: String?,
        persistTokenNow: Boolean
    ) {
        if (persistTokenNow) {
            Settings.shared.discordToken = cleanToken
        }
        QQPreviewCache.setActiveAccount(knownUserId)
        readStateStore.setActiveAccount(knownUserId)
        authApi.setToken(cleanToken, epoch)
        messageStore.setSessionEpoch(epoch)
        loginFingerprint = null
        if (RustCoreMode.enabled) {
            Logging.i("SessionManager", "RustCoreMode enabled; skipping Kotlin gateway connect")
            navigationStore.isConnecting = false
            _isSwitchingAccount.value = false
            return
        }
        navigationStore.isConnecting = true
        gatewayManager.connect(cleanToken, epoch)
        pushTokenRegistrar?.register()
    }

    private fun teardownSessionInternal(clearPersistedToken: Boolean) {
        // Snapshot the outgoing account token BEFORE clearing so push unregister uses the exact old token
        val outgoingToken = platformSynchronized(sessionLock) {
            activeToken.ifBlank { Settings.shared.discordToken.trim() }
        }
        // Cancel any in-flight event dispatch before mutating/clearing stores
        platformSynchronized(sessionLock) {
            activeDispatchJob?.cancel()
            activeDispatchJob = null
        }
        if (outgoingToken.isNotBlank()) {
            pushTokenRegistrar?.unregister(outgoingToken)
        }
        notifier?.dismissAllNotifications()
        notificationStore?.dismissAll()
        voiceStore.disconnectFromVoice()
        gatewayManager.disconnect("session_teardown")
        navigationStore.isConnected = false
        navigationStore.isConnecting = false
        val invalidatedEpoch = platformSynchronized(sessionLock) {
            activeEpoch += 1
            activeToken = ""
            expectedTargetUserId = null
            activeEpoch
        }
        _sessionEpoch.value = invalidatedEpoch
        authApi.setToken(null, invalidatedEpoch)
        messageStore.setSessionEpoch(invalidatedEpoch)
        if (clearPersistedToken) {
            Settings.shared.discordToken = ""
        }
        clearAllStores()
    }

    fun disconnect() {
        platformSynchronized(sessionLock) {
            rollbackToken = null
            rollbackAccountName = null
            isRollbackAttempt = false
            switchTargetDisplayName = null
        }
        _isSwitchingAccount.value = false
        _connectingAccount.value = null
        teardownSessionInternal(clearPersistedToken = true)
    }

    fun shutdown() {
        disconnect()
        gatewayManager.close()
        voiceGatewayManager.close()
        updateManager.close()
        themeStore.close()
        authApi.rest.closeClient()
        scope.cancel()
    }

    /**
     * Signs out of the currently active account (calls Discord remote logout and removes local entry).
     * If [switchToNext] is true and another valid saved account exists, automatically switches to it.
     */
    fun signOut(switchToNext: Boolean = false) {
        val (oldToken, oldUserId) = platformSynchronized(sessionLock) {
            activeToken.ifBlank { Settings.shared.discordToken.trim() } to userStore.currentUser.value?.id
        }
        val nextAccount = if (switchToNext) {
            tokenStore.fallbackValidAccount(excludingUserId = oldUserId, excludingToken = oldToken)
        } else null

        disconnect()
        if (oldToken.isNotEmpty()) {
            tokenStore.removeAccount(oldToken)
            scope.launch { authApi.logoutRemote(oldToken) }
        }
        // Always remove by userId as well so a rotated token saved via "仅保存" for the same user is never left behind
        if (!oldUserId.isNullOrBlank()) {
            tokenStore.removeAccountByUserId(oldUserId)
            QQAccountSnapshotStore.clearForAccount(oldUserId)
            QQDraftPersistence.clearForAccount(oldUserId)
            QQReplyLaterStore.clearForAccount(oldUserId)
        }

        if (nextAccount != null) {
            switchAccount(nextAccount.token, expectedUserId = nextAccount.user.id)
        }
    }

    /**
     * Removes a saved account from this device's local list WITHOUT calling Discord remote logout.
     * If the removed account is currently active, disconnects cleanly (and optionally switches to next valid account).
     */
    fun removeSavedAccount(userId: String, switchToNextIfCurrent: Boolean = false) {
        val currentUserId = userStore.currentUser.value?.id
        val target = tokenStore.findByUserId(userId)
        val targetToken = target?.token?.trim().orEmpty()
        val isCurrent = platformSynchronized(sessionLock) {
            // Prevent a removed account from resurrecting if an in-flight switch rolls back
            if (targetToken.isNotEmpty() && rollbackToken == targetToken) {
                rollbackToken = null
                rollbackAccountName = null
            }
            if (targetToken.isNotEmpty() && Settings.shared.discordToken.trim() == targetToken && activeToken != targetToken) {
                Settings.shared.discordToken = ""
            }
            (!currentUserId.isNullOrBlank() && currentUserId == userId) ||
                (targetToken.isNotEmpty() && targetToken == activeToken)
        }

        tokenStore.removeAccountByUserId(userId)
        QQAccountSnapshotStore.clearForAccount(userId)
        QQDraftPersistence.clearForAccount(userId)
        QQReplyLaterStore.clearForAccount(userId)
        if (isCurrent) {
            val next = if (switchToNextIfCurrent) {
                tokenStore.fallbackValidAccount(excludingUserId = userId)
            } else null
            disconnect()
            if (next != null) {
                switchAccount(next.token, expectedUserId = next.user.id)
            }
        }
    }

    /**
     * Switches directly to a saved account by userId.
     * Returns false if account is missing or marked REAUTH_REQUIRED.
     */
    fun switchToAccount(userId: String): Boolean {
        val acc = tokenStore.findByUserId(userId) ?: return false
        if (acc.isExpired || acc.token.isBlank()) {
            postNotice("账号「${acc.user.global_name ?: acc.user.username ?: "未知"}」登录已失效，请重新登录")
            return false
        }
        switchAccount(acc.token, expectedUserId = acc.user.id)
        return true
    }

    fun switchAccount(token: String, expectedUserId: String? = null) {
        val clean = token.trim()
        if (clean.isEmpty()) return

        val prevSnapshot = platformSynchronized(sessionLock) {
            // Idempotent guard: already connected/connecting to this exact token
            if (activeToken == clean && (navigationStore.isConnected || navigationStore.isConnecting)) {
                return@platformSynchronized null
            }
            val prevTok = when {
                activeToken.isNotBlank() && navigationStore.isConnected -> activeToken
                !rollbackToken.isNullOrBlank() && rollbackToken != clean -> rollbackToken
                else -> null
            }
            val prevName = when {
                activeToken.isNotBlank() && navigationStore.isConnected ->
                    userStore.currentUser.value?.let { it.global_name ?: it.username }
                !rollbackToken.isNullOrBlank() && rollbackToken != clean -> rollbackAccountName
                else -> null
            }
            prevTok to prevName
        } ?: return

        val targetAcc = expectedUserId?.let { tokenStore.findByUserId(it) } ?: tokenStore.findByToken(clean)
        val resolvedTargetUserId = expectedUserId ?: targetAcc?.user?.id
        val targetLabel = targetAcc?.user?.let { it.global_name ?: it.username }

        teardownSessionInternal(clearPersistedToken = false)

        val nextEpoch = platformSynchronized(sessionLock) {
            activeEpoch += 1
            activeToken = clean
            expectedTargetUserId = resolvedTargetUserId
            rollbackToken = prevSnapshot.first
            rollbackAccountName = prevSnapshot.second
            isRollbackAttempt = false
            switchTargetDisplayName = targetLabel
            activeEpoch
        }
        _sessionEpoch.value = nextEpoch
        _connectingAccount.value = targetAcc
        _isSwitchingAccount.value = true

        // Only overwrite persisted discordToken immediately if we have no rollback target;
        // otherwise commit it on READY so process death mid-switch recovers the last valid account.
        beginConnectInternal(
            cleanToken = clean,
            epoch = nextEpoch,
            knownUserId = resolvedTargetUserId,
            persistTokenNow = prevSnapshot.first == null
        )
    }

    /**
     * Verifies a newly obtained token via `/users/@me` WITHOUT disturbing the current session.
     * - When [activateImmediately] is false: saves/updates account locally and keeps current session intact.
     * - When [activateImmediately] is true: saves/updates account and performs a clean [switchAccount].
     */
    suspend fun addAccountWithToken(
        token: String,
        activateImmediately: Boolean = true
    ): AddAccountResult {
        val clean = token.trim()
        if (clean.isEmpty()) return AddAccountResult.InvalidToken

        return when (val verify = authApi.verifyToken(clean)) {
            is TokenVerifyResult.Success -> {
                val updated = tokenStore.addOrUpdateAccount(
                    token = clean,
                    user = verify.user,
                    markActive = activateImmediately
                )
                if (activateImmediately) {
                    switchAccount(clean, expectedUserId = verify.user.id)
                    AddAccountResult.Activated(verify.user, updated)
                } else {
                    val label = verify.user.global_name ?: verify.user.username ?: "新账号"
                    postNotice(if (updated) "已更新账号「$label」的登录凭证" else "已保存账号「$label」，可随时一键切换")
                    AddAccountResult.SavedOnly(verify.user, updated)
                }
            }
            TokenVerifyResult.InvalidToken -> AddAccountResult.InvalidToken
            TokenVerifyResult.RateLimited -> AddAccountResult.RateLimited
            is TokenVerifyResult.NetworkError -> AddAccountResult.NetworkError(verify.message)
        }
    }

    /**
     * Reconnects the currently active Gateway session (e.g. after Clash node switch),
     * always reading the live token & epoch inside SessionManager so stale delayed tasks
     * can never hijack Gateway to a previous account.
     */
    fun reconnectCurrent(reason: String = "proxy_or_network_changed") {
        platformSynchronized(sessionLock) {
            val tok = activeToken.ifBlank { Settings.shared.discordToken.trim() }
            if (tok.isBlank() || RustCoreMode.enabled) return@platformSynchronized
            val epoch = activeEpoch
            gatewayManager.disconnect(reason)
            gatewayManager.connect(tok, epoch)
        }
    }

    fun logout(token: String) {
        val cleanToken = token.trim()
        val currentEpoch = platformSynchronized(sessionLock) { activeEpoch }
        handleAuthExpired(failedToken = cleanToken, failedEpoch = currentEpoch)
    }

    private fun clearAllStores() {
        gatewayManager.clearSubscriptions()
        navigationStore.clear()
        entityStore.clear()
        readStateStore.clear()
        userGuildSettingsStore.clear()
        presenceStore.clear()
        userStore.clear()
        relationshipStore.clear()
        guildStore.clear()
        memberListStore.clear()
        messageStore.clear()
        typingStore.clear()
        commandStore.clear()
        voiceStore.clear()
        profileStore?.clear()
        searchStore?.clear()
        autocompleteStore?.clear(isSearch = false)
        autocompleteStore?.clear(isSearch = true)
        mentionsStore?.clear()
        finderStore?.clear()
        experimentStore?.clear()
        settingsStore?.clearAccountState()
        appErrorStore?.clear()
        aiTranslationStore?.resetForAccountSwitch()
        favoritesStore?.clearInMemory()
        dmCategoriesStore?.clearInMemory()
        searchStore?.clearHistoryInMemory()
        QQPreviewCache.clearInMemory()
        QQDraftPersistence.clearInMemory()
        QQReplyLaterStore.clearInMemory()
    }

    private suspend fun loginFlowFingerprint(): String {
        loginFingerprint?.takeIf { it.isNotEmpty() }?.let { return it }
        val fingerprint = authApi.getFingerprint() ?: ""
        loginFingerprint = fingerprint
        return fingerprint
    }

    suspend fun login(email: String, pass: String, undelete: Boolean = false): LoginResponse? {
        val fingerprint = loginFlowFingerprint()
        return authApi.login(LoginRequest(login = email, password = pass, undelete = undelete), fingerprint)
    }

    suspend fun sendMfaSms(ticket: String): Result<String> =
        authApi.sendMfaSms(ticket, loginFlowFingerprint())

    suspend fun verifyLoginPhone(phone: String, code: String): Result<String> =
        authApi.verifyPhoneForLogin(phone, code, loginFlowFingerprint())

    suspend fun resendLoginPhoneCode(phone: String): Result<Unit> =
        authApi.resendPhoneCode(phone, loginFlowFingerprint())

    suspend fun authorizeLoginIp(token: String): Result<Unit> =
        authApi.authorizeIp(token, loginFlowFingerprint())

    suspend fun forgotPassword(login: String): ForgotPasswordResult =
        authApi.forgotPassword(login, loginFlowFingerprint())

    suspend fun verifyMFA(
        code: String,
        ticket: String,
        type: String,
        loginInstanceId: String? = null
    ): LoginResponse? {
        val fingerprint = loginFlowFingerprint()
        val request = MFALoginRequest(code = code, ticket = ticket, login_instance_id = loginInstanceId)
        return authApi.loginMFA(request, fingerprint, type)
    }

    fun isPasskeySupported(): Boolean = PasskeyProvider.isSupported()

    suspend fun loginWithPasskey(): LoginResponse? {
        val fingerprint = loginFlowFingerprint()
        val start = authApi.startPasswordlessLogin(fingerprint).getOrElse { e ->
            return LoginResponse(message = e.message ?: "Could not start passkey login.")
        }
        val challenge = start.challenge ?: return LoginResponse(message = "Discord did not return a passkey challenge.")
        val ticket = start.ticket ?: return LoginResponse(message = "Discord did not return a passkey ticket.")
        return when (val result = PasskeyProvider.authenticate(challenge)) {
            is PasskeyResult.Success -> authApi.finishPasswordlessLogin(ticket, result.responseJson, fingerprint)
            PasskeyResult.Cancelled -> LoginResponse(captchaCancelled = true)
            is PasskeyResult.Failure -> LoginResponse(message = result.message)
            PasskeyResult.Unsupported -> LoginResponse(message = "Passkeys are not supported on this device.")
        }
    }

    suspend fun verifyMfaPasskey(ticket: String, challenge: String, loginInstanceId: String? = null): LoginResponse? {
        val fingerprint = loginFlowFingerprint()
        return when (val result = PasskeyProvider.authenticate(challenge)) {
            is PasskeyResult.Success -> verifyMFA(result.responseJson, ticket, "webauthn", loginInstanceId)
            PasskeyResult.Cancelled -> LoginResponse(captchaCancelled = true)
            is PasskeyResult.Failure -> LoginResponse(message = result.message)
            PasskeyResult.Unsupported -> LoginResponse(message = "Passkeys are not supported on this device.")
        }
    }
}
