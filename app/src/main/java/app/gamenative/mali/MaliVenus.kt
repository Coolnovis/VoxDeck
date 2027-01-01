package app.gamenative.mali

import android.content.Context
import com.winlator.container.Container
import com.winlator.core.GPUInformation
import com.winlator.core.envvars.EnvVars
import timber.log.Timber

/**
 * The Mali/Venus route decision for VoxDeck's modern (bionic) containers. It ports DroidDeck's
 * VenusComponent selection (`wanted`/`available`/`guestEnv`) and the per-session env wiring of
 * SessionService into one place. It is only ever active on a Mali GPU; every other GPU keeps
 * VoxDeck's normal path unchanged.
 */
object MaliVenus {
    const val EXTRA = "maliVenus"

    data class Decision(
        val mali: Boolean,
        val venusActive: Boolean,
        val available: Boolean,
        val toggleOn: Boolean,
        /** Why the host Vulkan probe refused the route, or null when it passed/was not needed. */
        val probeFailure: String? = null,
    )

    /** Pixel 9a reports "Mali-G715"; some ARM parts report the Immortalis brand. Adreno never matches. */
    @JvmStatic
    fun isMaliRenderer(renderer: String?): Boolean {
        val r = renderer.orEmpty().lowercase()
        if (r.contains("adreno") || r.contains("qualcomm")) return false
        return r.contains("mali") || r.contains("immortalis")
    }

    @JvmStatic
    fun isMali(context: Context): Boolean = isMaliRenderer(GPUInformation.getRenderer(context))

    /**
     * Reads the stored switch value: "1" = explicit on, "0" = explicit off, anything else
     * (unset) = auto. Auto requests Venus on but leaves the decision to
     * [MaliAutoRoute.venusStandsIn], so it stays off on a G2-Ultra; only "1"/"0" are explicit.
     */
    @JvmStatic
    fun decode(raw: String?): Boolean? = when (raw) {
        "1" -> true
        "0" -> false
        else -> null
    }

    /** The stored form of a switch state: "1" on, "0" off, "" auto (the extra stays unset). */
    @JvmStatic
    fun encode(state: Boolean?): String = when {
        state == true -> "1"
        state == false -> "0"
        else -> ""
    }

    /** Per-container switch state: null = auto (extra unset), true = explicit on, false = explicit off. */
    @JvmStatic
    fun state(container: Container?): Boolean? = decode(container?.getExtra(EXTRA, "") ?: "")

    /**
     * Per-container toggle: unset = auto (on, unless the GPU stalls Venus), "1" = on, "0" = off.
     * Returns (on, explicit).
     */
    @JvmStatic
    fun toggle(container: Container?): Pair<Boolean, Boolean> = toggleFor(state(container))

    /** (requested on, explicit) for a switch state; auto requests on but is not explicit. */
    @JvmStatic
    fun toggleFor(state: Boolean?): Pair<Boolean, Boolean> = when {
        state == true -> true to true
        state == false -> false to true
        else -> true to false
    }

    @JvmStatic
    fun decide(context: Context, container: Container?, usrGlibc: Boolean): Decision {
        val gpuName = GPUInformation.getRenderer(context)
        val mali = isMaliRenderer(gpuName)
        val available = VenusComponent.available(context)
        val (venusOn, explicit) = toggle(container)
        val bionic = container != null && !usrGlibc &&
            container.getContainerVariant().equals(Container.BIONIC, ignoreCase = true)
        // Probe the real host GPU only when the route is otherwise a candidate. An explicit off
        // switch stays off without touching Vulkan; a probe failure is recorded so the status line
        // can name the check that failed.
        val probe = if (mali && bionic && available && venusOn) HostVulkanProbe.probe() else null
        val active = mali && bionic && MaliAutoRoute.venusStandsIn(
            available = available,
            hostVulkanOk = probe?.ok ?: true,
            venusOn = venusOn,
            venusExplicit = explicit,
            gpuName = gpuName,
        )
        return Decision(
            mali = mali,
            venusActive = active,
            available = available,
            toggleOn = venusOn,
            probeFailure = if (probe != null && !probe.ok) probe.failureText else null,
        )
    }

    /**
     * Whether this session stages the Mali gamescope payload. Every Mali gamescope session stages
     * it, with Venus on or off: it carries the Mali/AHB fixes for the normal stack, and on the
     * Venus route gamescope and Xwayland also run on that stack while only the guest uses Venus.
     */
    @JvmStatic
    fun maliGamescopePayload(mali: Boolean, gamescopeSession: Boolean): Boolean =
        mali && gamescopeSession

    /** DXVK build the Mali Venus route uses: DXVK-Sarek v1.11.1 "Mali GPU Fix". */
    const val VENUS_DXVK_VERSION = "1.11.1-sarek"
    const val VENUS_DXVK = "dxvk-$VENUS_DXVK_VERSION"

    /** The system linker that runs an app-data binary on the modern Android variant. */
    const val LINKER64 = "/system/bin/linker64"

    /**
     * The dxwrapper id a Mali Venus session must extract instead of the configured one, or null
     * to keep the configured wrapper unchanged. Applies to every Mali Venus route: X11 and
     * Gamescope (Venus on).
     *
     * DXVK 1.x uses the Sarek Mali build. The Venus ICD sends DXVK's SPIR-V to the phone's Mali
     * driver directly; the bionic Vulkan wrapper's SPIR-V passes never run there. DXVK 1.10.x
     * wraps every texture fetch in an OpSelect whose condition is an OpConstantComposite bool
     * vector built from a specialization constant. The Mali shader compiler miscompiles that
     * vector: the fetch reads as unbound and returns zero, so the frame DXVK presents is black.
     * The wrapper works around it with SPIRV-Tools' FixMaliSpecConstantCompositePass;
     * DXVK-Sarek's Mali build avoids the pattern (it disables the unbound-texture optimization
     * for vendor ID 0x13B5, which Venus reports from the host GPU).
     *
     * DXVK 2.x and newer keep the configured build: they require Vulkan 1.3, and the ICD built
     * by tools/venus/build-icd.sh for Android API 35 reports Vulkan 1.3.354 (the old API 29
     * build reported 1.1.354, so DXVK 2.0+ dropped Venus). They do not use the 1.10.x pattern,
     * and the Mali compat layer reports and emulates the features they require, including
     * dual-source blending. [dxvkVersion] is the configured version (dxwrapperConfig
     * "version"); when it is empty the version suffix of [dxwrapper] is used. Only a Mali Venus
     * session changes: non-Mali GPUs and non-Venus sessions keep the configured wrapper, and
     * wrappers that are not DXVK (WineD3D, VKD3D, CNC DDraw) are left alone.
     */
    @JvmStatic
    fun venusDxvk(venusActive: Boolean, dxwrapper: String, dxvkVersion: String? = null): String? {
        if (!venusActive) return null
        val id = dxwrapper.trim().lowercase()
        if (!id.startsWith("dxvk")) return null
        if (isDxvk2OrNewer(id, dxvkVersion)) return null
        return if (id == VENUS_DXVK) null else VENUS_DXVK
    }

    /** True when the configured or id version is DXVK 2.x or newer (e.g. "2.7.1-1-gplasync-0"). */
    private fun isDxvk2OrNewer(dxwrapperId: String, dxvkVersion: String?): Boolean {
        val versions = listOf(
            dxvkVersion?.trim()?.removePrefix("dxvk-"),
            dxwrapperId.removePrefix("dxvk-"),
        )
        return versions.any { version ->
            val major = version?.substringBefore('.')?.toIntOrNull()
            major != null && major >= 2
        }
    }

    /**
     * The Gamescope guest command with the extra Venus [guestEnv] entries in front of [command]
     * (the app-data box64/wine command).
     *
     * On the modern Android variant /system/bin/env must run box64 through /system/bin/linker64:
     * W^X refuses execve() of an app-data binary, so env itself would exit 126 and gamescope's
     * reaper would end the session before the game starts. The legacy variant keeps the direct
     * form. An empty [guestEnv] returns [command] unchanged.
     */
    @JvmStatic
    fun gamescopeGuestCommand(command: String, guestEnv: List<String>, modernAndroid: Boolean): String {
        if (guestEnv.isEmpty()) return command
        val sb = StringBuilder("/system/bin/env")
        for (entry in guestEnv) sb.append(' ').append(entry)
        if (modernAndroid) sb.append(' ').append(LINKER64)
        return sb.append(' ').append(command).toString()
    }

    /**
     * The spoken/logged status of the route. Null on every GPU that is not Mali: the normal path
     * is unchanged there. [probeFailure] names the failed host Vulkan check; [maliGamescope] is
     * true when a Mali gamescope session stages the Mali gamescope payload.
     */
    @JvmStatic
    fun statusText(
        mali: Boolean,
        venusActive: Boolean,
        available: Boolean,
        toggleOn: Boolean,
        probeFailure: String? = null,
        maliGamescope: Boolean = false,
    ): String? {
        if (!mali) return null
        val status = when {
            venusActive -> "Mali Venus graphics active."
            !toggleOn -> "Mali normal graphics active. Venus is off."
            !available -> "Mali normal graphics active. Venus is not bundled."
            probeFailure != null -> "Mali normal graphics active. Venus probe failed: $probeFailure."
            else -> "Mali normal graphics active."
        }
        return if (maliGamescope) "$status Mali gamescope payload active." else status
    }

    /** Adds the Venus env to the session env (X11 route), replacing the wrapper ICD extractGraphicsDriverFiles selected. */
    @JvmStatic
    fun applySessionEnv(envVars: EnvVars, context: Context, gamescope: Boolean = false) {
        put(envVars, VenusComponent.guestEnv(context, gamescope))
        Timber.i(
            "MaliVenus: Venus path active; ICD %s, MESA_VK_WSI_DEBUG=%s",
            VenusComponent.icd(context),
            VenusComponent.wsiDebug(gamescope),
        )
        VenusTrace.log(
            "env: MESA_VK_WSI_DEBUG=${envVars.get("MESA_VK_WSI_DEBUG")} VK_ICD_FILENAMES=${envVars.get("VK_ICD_FILENAMES")} " +
                "DXVK_LOG_LEVEL=${envVars.get("DXVK_LOG_LEVEL")} DXVK_LOG_PATH=${envVars.get("DXVK_LOG_PATH")}",
        )
    }

    /**
     * Keeps the Venus-only compat layer idle in the session env of the split Gamescope + Venus
     * route, where gamescope and Xwayland use the normal Mali gamescope stack. The guest command
     * overrides this with [gamescopeGuestEnv].
     */
    @JvmStatic
    fun applyGamescopeSessionEnv(envVars: EnvVars, bcnEmulation: String = "auto") {
        envVars.put(MaliCompatLayer.ENABLE_ENV, "0")
        envVars.put("DD_VENUS", "0")
        // Keep the wrapper's libbcn_layer.so unloaded from both gamescope and the Wine guest:
        // its exit-time static mutex destructor crashes gamescope, and the guest uses the Venus
        // ICD plus DroidDeck's compat layer. The wrapper-gamenative wrapper (loaded by the
        // gamescope ICD shim on this stack) emulates BC textures itself; wrapper-gamenative-20261120
        // carries GameNative/mesa PR #31/#32 (BCn emulation without the layer). WRAPPER_EMULATE_BCN
        // follows the container's bcnEmulation setting (auto = 3 probes native formats and
        // emulates the rest, full = 2 emulates every BC format). The 20261120 wrapper picks its
        // GPU BCn path automatically after a self-test (WRAPPER_BCN_FORCE_CPU=1 forces CPU; it
        // does not read WRAPPER_BCN_GPU), reads WRAPPER_USE_BCN_CACHE and WRAPPER_ASTC_BLOCK
        // ("4x4" default, "8x8" low quality), and keeps the layer off when DISABLE_BCN_COMPUTE
        // is already set.
        envVars.remove("ENABLE_BCN_COMPUTE")
        envVars.remove("BCN_COMPUTE_AUTO")
        envVars.put("DISABLE_BCN_COMPUTE", "1")
        envVars.put(
            "WRAPPER_EMULATE_BCN",
            when (bcnEmulation.trim().lowercase()) {
                "auto" -> "3"
                "full" -> "2"
                "none" -> "0"
                else -> "1"
            },
        )
        envVars.put("WRAPPER_USE_BCN_CACHE", "1")
        envVars.put("WRAPPER_ASTC_BLOCK", "4x4")
        VenusTrace.log(
            "env split: DROIDDECK_MALI_COMPAT=0 DD_VENUS=0, DISABLE_BCN_COMPUTE=1, " +
                "WRAPPER_EMULATE_BCN=${envVars.get("WRAPPER_EMULATE_BCN")} in session; Venus env is guest-only",
        )
    }

    /**
     * Venus env for the guest command only on the Gamescope + Venus route. Gamescope and Xwayland
     * keep the session's gamescope ICD (gn-vkshim + gndrm); only Wine/the game gets the Venus ICD,
     * VN_DEBUG=vtest, VTEST_SOCKET_NAME, MESA_VK_WSI_DEBUG=sw and the DXVK log in C:.
     */
    @JvmStatic
    fun gamescopeGuestEnv(context: Context): List<String> {
        val entries = VenusComponent.guestEnv(context, gamescope = true)
        Timber.i(
            "MaliVenus: Venus path active; gamescope/Xwayland use the gamescope ICD, guest ICD %s, MESA_VK_WSI_DEBUG=%s",
            VenusComponent.icd(context),
            VenusComponent.wsiDebug(gamescope = true),
        )
        VenusTrace.log("guest env: " + entries.joinToString(" "))
        return entries
    }

    /**
     * Turns on the Vulkan shim log gates in a Mali gamescope session, so wine_debug.log names the
     * driver each process drives (the container's wrapper ICD or the system loader).
     */
    @JvmStatic
    fun applyGamescopeLogEnv(envVars: EnvVars) {
        envVars.put("GNDRM_LOG_VKSHIM", "1")
        envVars.put("GNDRM_LOG_SHIM", "1")
    }

    /** Keeps a previously staged compat layer idle in a Mali session that uses the normal path. */
    @JvmStatic
    fun applyNormalEnv(envVars: EnvVars) {
        put(envVars, MaliCompatLayer.env(venusActive = false))
        Timber.i("MaliVenus: %s", MaliCompatLayer.NORMAL_LINE)
    }

    private fun put(envVars: EnvVars, entries: List<String>) {
        for (entry in entries) {
            val i = entry.indexOf('=')
            if (i > 0) envVars.put(entry.substring(0, i), entry.substring(i + 1))
        }
    }
}
