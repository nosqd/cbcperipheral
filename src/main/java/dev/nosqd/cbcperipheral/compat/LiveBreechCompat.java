package dev.nosqd.cbcperipheral.compat;

import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;
import rbasamoyai.createbigcannons.cannons.autocannon.breech.AbstractAutocannonBreechBlockEntity;

import javax.annotation.Nullable;
import java.lang.reflect.Method;

/**
 * Optional integration with <a href="https://github.com/bethetka/LiveBreech">LiveBreech</a>.
 * <p>
 * LiveBreech keeps CBC's cannon mount blocks and block entities, but replaces the assembled
 * {@code PitchOrientedContraptionEntity} with a Sable sub-level. Because of that the regular
 * {@code AbstractMountedCannonContraption#fireShot} path is not available and firing has to go
 * through LiveBreech's own runtime instead.
 * <p>
 * LiveBreech is an optional dependency, so it is accessed via reflection and all failures are
 * swallowed with a warning: the mod keeps working with regular CBC contraptions.
 */
public final class LiveBreechCompat {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String MOD_ID = "livebreech";

    private static final @Nullable Hooks HOOKS =
            ModList.get().isLoaded(MOD_ID) ? loadHooks() : null;

    private LiveBreechCompat() {
    }

    /**
     * @return {@code true} if LiveBreech is loaded and the given block entity is one of its
     *         Sable-backed cannon mounts (i.e. the mixin was applied).
     */
    public static boolean isLiveBreechMount(Object mount) {
        Hooks hooks = HOOKS;
        return hooks != null && hooks.mountType.isInstance(mount);
    }

    /**
     * @return {@code true} if the mount currently holds an assembled Sable cannon.
     */
    public static boolean isSableCannon(Object mount) {
        Hooks hooks = HOOKS;
        if (hooks == null || !hooks.mountType.isInstance(mount)) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(hooks.hasSableCannon.invoke(mount));
        } catch (Throwable t) {
            LOGGER.warn("[cbcperipheral] Failed to query LiveBreech cannon state", t);
            return false;
        }
    }

    /**
     * Fires the currently assembled Sable cannon once. Mirrors the regular peripheral behaviour:
     * big and medium cannons fire a single shot, autocannons fire a single round as well instead
     * of enabling their continuous fire rate (which is what a redstone pulse would do).
     */
    public static void fire(Object mount, ServerLevel level) throws Exception {
        Hooks hooks = HOOKS;
        if (hooks == null) {
            throw new IllegalStateException("LiveBreech is not available");
        }

        Object attachment = hooks.getSableCannon.invoke(mount);
        if (attachment == null) {
            throw new IllegalStateException("Cannon is not assembled");
        }

        Object subLevel = hooks.resolveServerSubLevel.invoke(attachment, level);
        if (subLevel == null) {
            throw new IllegalStateException("Cannon sub-level is not loaded");
        }

        String kind = String.valueOf(hooks.getKind.invoke(attachment));
        switch (kind) {
            case "BIG_CANNON" -> hooks.bigCannonFire.invoke(null, level, mount, attachment, subLevel);
            case "AUTOCANNON" -> fireAutocannon(hooks, mount, level, attachment, subLevel);
            default -> hooks.redstoneUpdate.invoke(null, level, mount, true, 15);
        }
    }

    private static void fireAutocannon(Hooks hooks, Object mount, ServerLevel level,
                                       Object attachment, Object subLevel) throws Exception {
        BlockPos breechPos = (BlockPos) hooks.getPlotBreechPos.invoke(attachment);
        if (!(level.getBlockEntity(breechPos) instanceof AbstractAutocannonBreechBlockEntity breech)) {
            throw new IllegalStateException("Autocannon breech is not loaded");
        }

        // LiveBreech only calls fireShot() while the breech has a non-zero fire rate. Enable it
        // for this single shot and restore the previous rate afterwards so the peripheral does
        // not leave an autocannon continuously firing.
        int previousFireRate = breech.getFireRate();
        boolean enableForShot = previousFireRate <= 0;
        if (enableForShot) {
            breech.setFireRate(15);
        }
        try {
            hooks.autocannonFire.invoke(null, level, mount, attachment, subLevel, breech);
        } finally {
            if (enableForShot) {
                breech.setFireRate(previousFireRate);
            }
        }
    }

    private static @Nullable Hooks loadHooks() {
        try {
            Class<?> mountType = Class.forName("net.bethetka.livebreech.cannon.SableCannonMount");
            Class<?> attachmentType = Class.forName("net.bethetka.livebreech.cannon.SableCannonAttachment");
            Class<?> runtimeType = Class.forName("net.bethetka.livebreech.cannon.SableCannonRuntime");
            Class<?> bigFiringType = Class.forName("net.bethetka.livebreech.cannon.firing.SableBigCannonFiring");
            Class<?> autocannonFiringType = Class.forName("net.bethetka.livebreech.cannon.firing.SableAutocannonFiring");
            Class<?> serverSubLevelType = Class.forName("dev.ryanhcode.sable.sublevel.ServerSubLevel");

            Hooks hooks = new Hooks(mountType);
            hooks.hasSableCannon = mountType.getMethod("lb$hasSableCannon");
            hooks.getSableCannon = mountType.getMethod("lb$getSableCannon");
            hooks.getKind = attachmentType.getMethod("getKind");
            hooks.getPlotBreechPos = attachmentType.getMethod("getPlotBreechPos");
            hooks.resolveServerSubLevel = attachmentType.getMethod("resolveServerSubLevel", ServerLevel.class);
            hooks.bigCannonFire = bigFiringType.getMethod(
                    "fireShot", ServerLevel.class, mountType, attachmentType, serverSubLevelType);
            hooks.autocannonFire = autocannonFiringType.getMethod(
                    "fireShot", ServerLevel.class, mountType, attachmentType, serverSubLevelType,
                    AbstractAutocannonBreechBlockEntity.class);
            hooks.redstoneUpdate = runtimeType.getMethod(
                    "onRedstoneUpdate", ServerLevel.class, mountType, boolean.class, int.class);
            return hooks;
        } catch (Throwable t) {
            LOGGER.warn("[cbcperipheral] LiveBreech is loaded but its API could not be hooked; " +
                    "Sable cannons will not be controllable through peripherals", t);
            return null;
        }
    }

    private static final class Hooks {
        private final Class<?> mountType;
        private Method hasSableCannon;
        private Method getSableCannon;
        private Method getKind;
        private Method getPlotBreechPos;
        private Method resolveServerSubLevel;
        private Method bigCannonFire;
        private Method autocannonFire;
        private Method redstoneUpdate;

        private Hooks(Class<?> mountType) {
            this.mountType = mountType;
        }
    }
}
