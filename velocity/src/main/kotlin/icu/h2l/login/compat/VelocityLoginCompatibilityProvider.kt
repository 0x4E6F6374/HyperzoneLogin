/*
 * This file is part of HyperZoneLogin, licensed under the GNU Affero General Public License v3.0 or later.
 *
 * Copyright (C) ksqeib (庆灵) <ksqeib@qq.com>
 * Copyright (C) contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 */

package icu.h2l.login.compat

import com.velocitypowered.api.proxy.server.RegisteredServer
import com.velocitypowered.api.util.GameProfile
import com.velocitypowered.proxy.VelocityServer
import com.velocitypowered.proxy.connection.ConnectionType
import com.velocitypowered.proxy.connection.client.ConnectedPlayer
import com.velocitypowered.proxy.connection.util.ConnectionRequestResults
import com.velocitypowered.proxy.server.VelocityRegisteredServer
import org.slf4j.LoggerFactory
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.CompletableFuture

/**
 * 运行时自适应的 Velocity 登录/注册兼容 Provider。
 *
 * 通过单次签名探测同时兼容官方 Velocity 与 Velocity-CTD，避免因部署错变体 jar 在登录阶段抛 `NoSuchMethodError`：
 * - 官方 Velocity（`h:\Velocity`）：`public boolean registerConnection(ConnectedPlayer)`，无 `PlayerRegistry.finalizeLogin`；
 * - Velocity-CTD（`h:\Velocity-CTD`）：`public CompletableFuture<Boolean> registerConnection(ConnectedPlayer)`，
 *   且必须存在 `public PlayerRegistry getPlayerRegistry()` 与 `public void finalizeLogin(ConnectedPlayer)`。
 *
 * 任何未知签名、缺失的 CTD 身份锁收尾方法、意外的 null / 错误返回类型均会显式抛错，禁止静默降级。
 *
 * @HZL-COMPAT[26.4]
 * 已核对基线：官方 Velocity `4.4.1` 与 Velocity-CTD `4.4.1-SNAPSHOT`。
 * 升级任意一方时重新核对：
 * - `VelocityServer.registerConnection(ConnectedPlayer)` 的可见性与返回类型；
 * - CTD `VelocityServer.getPlayerRegistry()` 与 `PlayerRegistry.finalizeLogin(ConnectedPlayer)` 的签名与身份锁释放语义。
 */
internal object VelocityLoginCompatibilityProvider {
    private val logger = LoggerFactory.getLogger(VelocityLoginCompatibilityProvider::class.java)

    @Volatile
    private var cachedBinding: CachedBinding? = null

    @Volatile
    private var cachedSuccessfulResultMethod: Method? = null

    @Volatile
    private var cachedForwardingModeMethod: Method? = null

    @Volatile
    private var cachedAddTokensMethod: Method? = null

    val current: VelocityLoginCompatibility = DispatchingVelocityLoginCompatibility

    /**
     * 在插件启动期主动探测并校验当前代理实现，确保不兼容的 Velocity / Velocity-CTD 在开服时立即暴露。
     */
    fun verify(server: VelocityServer): VelocityLoginRuntimeMode {
        resolveConnectionRequestSuccessfulMethod()
        val forwardingModeMethod = resolvePlayerInfoForwardingModeMethod(server.configuration.javaClass)
        cachedForwardingModeMethod = forwardingModeMethod
        cachedAddTokensMethod = resolveAddGameProfileTokensMethod(
            connectionTypeClass = ConnectionType::class.java,
            forwardingModeClass = forwardingModeMethod.returnType,
        )
        return bindingFor(server).mode
    }

    /**
     * 兼容调用 `ConnectionType.addGameProfileTokensIfRequired(GameProfile, PlayerInfoForwarding)`：
     * - Official Velocity：`com.velocitypowered.proxy.config.PlayerInfoForwarding`；
     * - Velocity-CTD：`com.velocitypowered.api.proxy.server.PlayerInfoForwarding`。
     */
    fun addGameProfileTokensIfRequired(
        server: VelocityServer,
        connectionType: ConnectionType,
        profile: GameProfile,
    ): GameProfile {
        val configuration = server.configuration
        val forwardingModeMethod = cachedForwardingModeMethod ?: synchronized(this) {
            cachedForwardingModeMethod ?: resolvePlayerInfoForwardingModeMethod(configuration.javaClass).also {
                cachedForwardingModeMethod = it
            }
        }
        val addTokensMethod = cachedAddTokensMethod ?: synchronized(this) {
            cachedAddTokensMethod ?: resolveAddGameProfileTokensMethod(
                connectionTypeClass = ConnectionType::class.java,
                forwardingModeClass = forwardingModeMethod.returnType,
            ).also {
                cachedAddTokensMethod = it
            }
        }
        return invokeAddGameProfileTokensIfRequired(
            forwardingModeMethod = forwardingModeMethod,
            addTokensMethod = addTokensMethod,
            configuration = configuration,
            connectionType = connectionType,
            profile = profile,
        ) as GameProfile
    }

    internal fun resolvePlayerInfoForwardingModeMethod(configurationClass: Class<*>): Method {
        val method = findRequiredInstanceMethod(
            owner = configurationClass,
            name = "getPlayerInfoForwardingMode",
            parameterTypes = emptyArray(),
            context = "Velocity login compatibility requires ${configurationClass.name}#getPlayerInfoForwardingMode()",
        )
        if (method.returnType == Void.TYPE || method.returnType.isPrimitive) {
            throw UnsupportedOperationException(
                "${configurationClass.name}#getPlayerInfoForwardingMode() returned unsupported type ${method.returnType.name}",
            )
        }
        return method
    }

    internal fun resolveAddGameProfileTokensMethod(
        connectionTypeClass: Class<*>,
        forwardingModeClass: Class<*>,
        profileClass: Class<*> = GameProfile::class.java,
    ): Method {
        val method = findRequiredInstanceMethod(
            owner = connectionTypeClass,
            name = "addGameProfileTokensIfRequired",
            parameterTypes = arrayOf(profileClass, forwardingModeClass),
            context = "Velocity login compatibility requires ${connectionTypeClass.name}#addGameProfileTokensIfRequired(${profileClass.simpleName}, ${forwardingModeClass.name})",
        )
        if (method.returnType != profileClass && !profileClass.isAssignableFrom(method.returnType)) {
            throw UnsupportedOperationException(
                "${connectionTypeClass.name}#addGameProfileTokensIfRequired returned unsupported type ${method.returnType.name}; expected ${profileClass.name}",
            )
        }
        return method
    }

    internal fun invokeAddGameProfileTokensIfRequired(
        forwardingModeMethod: Method,
        addTokensMethod: Method,
        configuration: Any,
        connectionType: Any,
        profile: Any,
    ): Any {
        val forwardingMode = try {
            forwardingModeMethod.invoke(configuration)
        } catch (ex: InvocationTargetException) {
            throw unwrapOrWrap(ex, "Failed to invoke getPlayerInfoForwardingMode()")
        } catch (ex: ReflectiveOperationException) {
            throw IllegalStateException("Failed to invoke getPlayerInfoForwardingMode()", ex)
        } ?: throw IllegalStateException(
            "${forwardingModeMethod.declaringClass.name}#getPlayerInfoForwardingMode() returned null",
        )

        val result = try {
            addTokensMethod.invoke(connectionType, profile, forwardingMode)
        } catch (ex: InvocationTargetException) {
            throw unwrapOrWrap(ex, "Failed to invoke addGameProfileTokensIfRequired")
        } catch (ex: ReflectiveOperationException) {
            throw IllegalStateException("Failed to invoke addGameProfileTokensIfRequired", ex)
        }
        return result ?: throw IllegalStateException(
            "${addTokensMethod.declaringClass.name}#addGameProfileTokensIfRequired returned null",
        )
    }

    private fun unwrapOrWrap(ex: InvocationTargetException, context: String): Throwable {
        val cause = ex.targetException ?: ex
        return if (cause is RuntimeException || cause is Error) {
            cause
        } else {
            IllegalStateException(context, cause)
        }
    }

    /**
     * 兼容调用 `ConnectionRequestResults.successful(...)`：
     * - Official Velocity 参数类型为 `RegisteredServer`；
     * - Velocity-CTD 参数类型为 `VelocityRegisteredServer`。
     */
    fun connectionRequestSuccessful(server: VelocityRegisteredServer): ConnectionRequestResults.Impl {
        val method = cachedSuccessfulResultMethod ?: synchronized(this) {
            cachedSuccessfulResultMethod ?: resolveConnectionRequestSuccessfulMethod().also {
                cachedSuccessfulResultMethod = it
            }
        }
        return invokeConnectionRequestSuccessful(method, server) as ConnectionRequestResults.Impl
    }

    internal fun resolveConnectionRequestSuccessfulMethod(
        resultsClass: Class<*> = ConnectionRequestResults::class.java,
        registeredServerClass: Class<*> = RegisteredServer::class.java,
        velocityRegisteredServerClass: Class<*> = VelocityRegisteredServer::class.java,
    ): Method {
        val candidates = listOf(registeredServerClass, velocityRegisteredServerClass).distinct()
        for (paramType in candidates) {
            val method = runCatching {
                resultsClass.getMethod("successful", paramType)
            }.getOrNull() ?: continue
            if (Modifier.isStatic(method.modifiers) && Modifier.isPublic(method.modifiers)) {
                return method
            }
        }
        val available = resultsClass.declaredMethods
            .filter { it.name == "successful" }
            .joinToString(", ") { formatMethodSignature(it) }
            .ifEmpty { "<none>" }
        throw UnsupportedOperationException(
            "No compatible public static ${resultsClass.name}#successful(...) found for " +
                "${registeredServerClass.simpleName} or ${velocityRegisteredServerClass.simpleName}. " +
                "Candidates: [$available]",
        )
    }

    internal fun invokeConnectionRequestSuccessful(method: Method, server: Any): Any {
        val rawResult = try {
            method.invoke(null, server)
        } catch (ex: InvocationTargetException) {
            val cause = ex.targetException ?: ex
            throw if (cause is RuntimeException || cause is Error) {
                cause
            } else {
                IllegalStateException("Failed to invoke ConnectionRequestResults.successful", cause)
            }
        } catch (ex: ReflectiveOperationException) {
            throw IllegalStateException("Failed to invoke ConnectionRequestResults.successful", ex)
        }
        return rawResult ?: throw IllegalStateException(
            "${method.declaringClass.name}#successful(${method.parameterTypes.firstOrNull()?.simpleName ?: ""}) returned null",
        )
    }

    /**
     * 按服务端与玩家类解析并校验对应的兼容实现（不写入全局缓存，供启动校验与单元测试复用）。
     */
    internal fun resolve(
        serverClass: Class<*>,
        playerClass: Class<*> = ConnectedPlayer::class.java,
    ): ResolvedVelocityLoginCompatibility {
        val registerMethod = findRequiredInstanceMethod(
            owner = serverClass,
            name = "registerConnection",
            parameterTypes = arrayOf(playerClass),
            context = "Velocity login compatibility requires ${serverClass.name}#registerConnection(${playerClass.simpleName})",
        )

        val returnType = registerMethod.returnType
        return when {
            returnType == Boolean::class.javaPrimitiveType || returnType == Boolean::class.javaObjectType -> {
                warnIfOfficialHasUnexpectedFinalizeHook(serverClass, playerClass)
                OfficialVelocityLoginCompatibility(registerMethod)
            }

            CompletableFuture::class.java.isAssignableFrom(returnType) -> {
                val playerRegistryMethod = findRequiredInstanceMethod(
                    owner = serverClass,
                    name = "getPlayerRegistry",
                    parameterTypes = emptyArray(),
                    context = "Velocity-CTD detected via ${serverClass.name}#registerConnection returning ${returnType.name}, " +
                        "but getPlayerRegistry() is missing or incompatible",
                )
                val registryType = playerRegistryMethod.returnType
                if (registryType == Void.TYPE || registryType.isPrimitive) {
                    throw UnsupportedOperationException(
                        "Velocity-CTD ${serverClass.name}#getPlayerRegistry() returned unsupported type ${registryType.name}",
                    )
                }
                val finalizeLoginMethod = findRequiredInstanceMethod(
                    owner = registryType,
                    name = "finalizeLogin",
                    parameterTypes = arrayOf(playerClass),
                    context = "Velocity-CTD detected via ${serverClass.name}#registerConnection returning ${returnType.name}, " +
                        "but ${registryType.name}#finalizeLogin(${playerClass.simpleName}) is missing or incompatible",
                )
                if (finalizeLoginMethod.returnType != Void.TYPE) {
                    throw UnsupportedOperationException(
                        "Velocity-CTD ${registryType.name}#finalizeLogin(${playerClass.simpleName}) returned unsupported type " +
                            "${finalizeLoginMethod.returnType.name}; expected void",
                    )
                }
                VelocityCtdLoginCompatibility(
                    registerMethod = registerMethod,
                    playerRegistryMethod = playerRegistryMethod,
                    finalizeLoginMethod = finalizeLoginMethod,
                )
            }

            else -> {
                throw UnsupportedOperationException(
                    "Unsupported ${serverClass.name}#registerConnection(${playerClass.simpleName}) return type: " +
                        "${returnType.name}. Expected boolean (Official Velocity) or CompletableFuture<Boolean> (Velocity-CTD).",
                )
            }
        }
    }

    private fun bindingFor(server: Any): ResolvedVelocityLoginCompatibility {
        val serverClass = server.javaClass
        val currentCached = cachedBinding
        if (currentCached != null && currentCached.serverClass === serverClass) {
            return currentCached.compatibility
        }
        synchronized(this) {
            val rechecked = cachedBinding
            if (rechecked != null && rechecked.serverClass === serverClass) {
                return rechecked.compatibility
            }
            val resolved = resolve(serverClass)
            cachedBinding = CachedBinding(serverClass, resolved)
            logger.info("Velocity login compatibility initialized: {}", resolved.describe())
            return resolved
        }
    }

    private fun warnIfOfficialHasUnexpectedFinalizeHook(serverClass: Class<*>, playerClass: Class<*>) {
        val registryGetter = serverClass.methods.firstOrNull {
            !Modifier.isStatic(it.modifiers) &&
                it.name == "getPlayerRegistry" &&
                it.parameterCount == 0 &&
                it.returnType != Void.TYPE &&
                !it.returnType.isPrimitive
        } ?: return
        val hasFinalize = registryGetter.returnType.methods.any {
            !Modifier.isStatic(it.modifiers) &&
                it.name == "finalizeLogin" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == playerClass
        }
        if (hasFinalize) {
            logger.warn(
                "Detected boolean {}#registerConnection alongside {}#finalizeLogin({}); " +
                    "using OFFICIAL mode because registerConnection is synchronous. Please verify Velocity variant.",
                serverClass.name,
                registryGetter.returnType.name,
                playerClass.simpleName,
            )
        }
    }

    private fun findRequiredInstanceMethod(
        owner: Class<*>,
        name: String,
        parameterTypes: Array<Class<*>>,
        context: String,
    ): Method {
        val method = try {
            owner.getMethod(name, *parameterTypes)
        } catch (ex: NoSuchMethodException) {
            val candidates = owner.declaredMethods
                .filter { it.name == name }
                .joinToString(", ") { formatMethodSignature(it) }
                .ifEmpty { "<none>" }
            throw UnsupportedOperationException(
                "$context (method not found or not public). Candidates on ${owner.name}: [$candidates]",
                ex,
            )
        }
        if (Modifier.isStatic(method.modifiers)) {
            throw UnsupportedOperationException(
                "$context (expected instance method, found static: ${formatMethodSignature(method)})",
            )
        }
        if (!Modifier.isPublic(method.modifiers)) {
            throw UnsupportedOperationException(
                "$context (expected public method, found non-public: ${formatMethodSignature(method)})",
            )
        }
        return method
    }

    private fun formatMethodSignature(method: Method): String {
        val params = method.parameterTypes.joinToString(", ") { it.simpleName }
        return "${Modifier.toString(method.modifiers)} ${method.returnType.simpleName} ${method.name}($params)".trim()
    }

    private data class CachedBinding(
        val serverClass: Class<*>,
        val compatibility: ResolvedVelocityLoginCompatibility,
    )

    private object DispatchingVelocityLoginCompatibility : VelocityLoginCompatibility {
        override fun registerConnection(server: VelocityServer, player: ConnectedPlayer): CompletableFuture<Boolean> {
            return bindingFor(server).registerConnection(server, player)
        }

        override fun completeRegisteredLogin(server: VelocityServer, player: ConnectedPlayer) {
            bindingFor(server).completeRegisteredLogin(server, player)
        }
    }
}

internal enum class VelocityLoginRuntimeMode {
    OFFICIAL,
    VELOCITY_CTD,
}

internal interface ResolvedVelocityLoginCompatibility : VelocityLoginCompatibility {
    val mode: VelocityLoginRuntimeMode

    fun describe(): String

    fun registerConnectionAny(server: Any, player: Any): CompletableFuture<Boolean>

    fun completeRegisteredLoginAny(server: Any, player: Any)

    override fun registerConnection(server: VelocityServer, player: ConnectedPlayer): CompletableFuture<Boolean> {
        return registerConnectionAny(server, player)
    }

    override fun completeRegisteredLogin(server: VelocityServer, player: ConnectedPlayer) {
        completeRegisteredLoginAny(server, player)
    }
}

private class OfficialVelocityLoginCompatibility(
    private val registerMethod: Method,
) : ResolvedVelocityLoginCompatibility {
    override val mode: VelocityLoginRuntimeMode = VelocityLoginRuntimeMode.OFFICIAL

    override fun describe(): String {
        return "mode=OFFICIAL (${registerMethod.declaringClass.name}#registerConnection -> ${registerMethod.returnType.simpleName})"
    }

    override fun registerConnectionAny(server: Any, player: Any): CompletableFuture<Boolean> {
        val rawResult = try {
            registerMethod.invoke(server, player)
        } catch (ex: InvocationTargetException) {
            return CompletableFuture.failedFuture(ex.targetException ?: ex)
        } catch (ex: ReflectiveOperationException) {
            return CompletableFuture.failedFuture(
                IllegalStateException("Failed to invoke Official Velocity registerConnection", ex),
            )
        }
        val registered = rawResult as? Boolean
            ?: return CompletableFuture.failedFuture(
                IllegalStateException(
                    "Official Velocity registerConnection returned ${rawResult?.javaClass?.name ?: "null"}, expected Boolean",
                ),
            )
        return CompletableFuture.completedFuture(registered)
    }

    override fun completeRegisteredLoginAny(server: Any, player: Any) {
        // Official Velocity has no PlayerRegistry identity-lock finalization hook.
    }
}

private class VelocityCtdLoginCompatibility(
    private val registerMethod: Method,
    private val playerRegistryMethod: Method,
    private val finalizeLoginMethod: Method,
) : ResolvedVelocityLoginCompatibility {
    override val mode: VelocityLoginRuntimeMode = VelocityLoginRuntimeMode.VELOCITY_CTD

    override fun describe(): String {
        return "mode=VELOCITY_CTD (" +
            "${registerMethod.declaringClass.name}#registerConnection -> ${registerMethod.returnType.simpleName}, " +
            "${finalizeLoginMethod.declaringClass.name}#finalizeLogin -> ${finalizeLoginMethod.returnType.simpleName})"
    }

    override fun registerConnectionAny(server: Any, player: Any): CompletableFuture<Boolean> {
        val rawResult = try {
            registerMethod.invoke(server, player)
        } catch (ex: InvocationTargetException) {
            return CompletableFuture.failedFuture(ex.targetException ?: ex)
        } catch (ex: ReflectiveOperationException) {
            return CompletableFuture.failedFuture(
                IllegalStateException("Failed to invoke Velocity-CTD registerConnection", ex),
            )
        }
        val future = rawResult as? CompletableFuture<*>
            ?: return CompletableFuture.failedFuture(
                IllegalStateException(
                    "Velocity-CTD registerConnection returned ${rawResult?.javaClass?.name ?: "null"}, expected CompletableFuture<Boolean>",
                ),
            )
        return future.thenApply { value ->
            value as? Boolean
                ?: throw IllegalStateException(
                    "Velocity-CTD registerConnection future completed with ${value?.javaClass?.name ?: "null"}, expected Boolean",
                )
        }
    }

    override fun completeRegisteredLoginAny(server: Any, player: Any) {
        val registry = try {
            playerRegistryMethod.invoke(server)
        } catch (ex: InvocationTargetException) {
            throw unwrapInvocationTargetException(ex)
        } catch (ex: ReflectiveOperationException) {
            throw IllegalStateException("Failed to invoke Velocity-CTD getPlayerRegistry()", ex)
        } ?: throw IllegalStateException(
            "Velocity-CTD ${playerRegistryMethod.declaringClass.name}#getPlayerRegistry() returned null",
        )

        try {
            finalizeLoginMethod.invoke(registry, player)
        } catch (ex: InvocationTargetException) {
            throw unwrapInvocationTargetException(ex)
        } catch (ex: ReflectiveOperationException) {
            throw IllegalStateException("Failed to invoke Velocity-CTD PlayerRegistry#finalizeLogin", ex)
        }
    }

    private fun unwrapInvocationTargetException(ex: InvocationTargetException): Throwable {
        val cause = ex.targetException ?: ex
        return if (cause is RuntimeException || cause is Error) {
            cause
        } else {
            IllegalStateException("Velocity-CTD compatibility invocation failed", cause)
        }
    }
}
