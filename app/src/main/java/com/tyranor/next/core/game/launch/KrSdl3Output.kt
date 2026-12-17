package com.tyranor.next.core.game.launch

import com.tyranor.next.core.settings.EngineSettingsStore.RENDERER_SOFTWARE
import com.tyranor.next.core.settings.EngineSettingsStore.RENDERER_WGPU

/**
 * Select once before startup. The host-facing krkrsdl3 kernel accepts only `wgpu`
 * (default, including legacy/unknown values) and `software`; the GLES stage bridge
 * is not involved in renderer selection.
 */
internal data class KrSdl3Output(val renderer: String) {
    companion object {
        fun resolve(request: String): KrSdl3Output {
            val backend = request.trim().lowercase()
            return if (backend == RENDERER_SOFTWARE || backend == "sw") {
                KrSdl3Output(RENDERER_SOFTWARE)
            } else {
                KrSdl3Output(RENDERER_WGPU)
            }
        }
    }
}
