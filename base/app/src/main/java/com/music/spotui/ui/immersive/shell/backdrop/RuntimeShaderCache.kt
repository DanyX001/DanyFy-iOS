/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop)
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 * DanyFy copy taken from BitChord's vendored tree (github.com/kushagrasinghx/BitChord,
 * app/src/main/java/com/music/bitchord/ui/components/backdrop at edc1e6f), which adds
 * backdropScale and exportedBackdrop to drawBackdrop. Package renamed again for DanyFy.
 */
package com.music.spotui.ui.immersive.shell.backdrop

import android.os.Build
import androidx.annotation.RequiresApi
import org.intellij.lang.annotations.Language

sealed interface RuntimeShaderCache {

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun obtainRuntimeShader(key: String, @Language("AGSL") string: String): RuntimeShader
}

internal class RuntimeShaderCacheImpl : RuntimeShaderCache {

    private data class PoolKey(val key: String, val source: String)
    private data class PooledShader(val source: String, val shader: RuntimeShader)

    private val runtimeShaders = mutableMapOf<String, PooledShader>()

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun obtainRuntimeShader(key: String, string: String): RuntimeShader {
        val existing = runtimeShaders[key]
        if (existing != null) {
            if (existing.source == string) return existing.shader
            releasePooled(key, existing.source, existing.shader)
        }
        val acquired = acquirePooled(key, string)
        runtimeShaders[key] = PooledShader(string, acquired)
        return acquired
    }

    fun clear() {
        if (runtimeShaders.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            for ((key, entry) in runtimeShaders) {
                releasePooled(key, entry.source, entry.shader)
            }
        }
        runtimeShaders.clear()
    }

    internal companion object {
        private const val MAX_POOLED_PER_KEY = 12
        private val poolLock = Any()
        private val pool = HashMap<PoolKey, ArrayDeque<RuntimeShader>>()
        internal var compiledCount: Int = 0
            private set

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun acquirePooled(key: String, source: String): RuntimeShader {
            val poolKey = PoolKey(key, source)
            synchronized(poolLock) {
                pool[poolKey]?.removeLastOrNull()?.let { return it }
                compiledCount++
            }
            return RuntimeShader(source)
        }

        private fun releasePooled(key: String, source: String, shader: RuntimeShader) {
            val poolKey = PoolKey(key, source)
            synchronized(poolLock) {
                val deque = pool.getOrPut(poolKey) { ArrayDeque(MAX_POOLED_PER_KEY) }
                if (deque.size < MAX_POOLED_PER_KEY) deque.addLast(shader)
            }
        }

        internal fun clearPoolForTest() {
            synchronized(poolLock) {
                pool.clear()
                compiledCount = 0
            }
        }
    }
}
