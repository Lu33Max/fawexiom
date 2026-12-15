package de.btegermany.fawexiom.client;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

final class AxiomCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("fawexiom");
    private static final String TOOL_MANAGER = "com.moulberry.axiom.buildertools.BuilderToolManager";
    private static final AxiomCompat INSTANCE =
            new AxiomCompat(FabricLoader.getInstance().isModLoaded("axiom"), TOOL_MANAGER);

    private final boolean installed;
    private Method toolSlotActive;

    AxiomCompat(boolean installed, String managerClass) {
        this.installed = installed;
        if (!installed) return;
        try {
            Method method = Class.forName(managerClass).getMethod("isToolSlotActive");
            if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != boolean.class) {
                throw new NoSuchMethodException("isToolSlotActive must be static and return boolean");
            }
            toolSlotActive = method;
        } catch (ReflectiveOperationException | LinkageError | SecurityException exception) {
            LOGGER.warn("Cannot check Axiom's tool slot; yielding wand inputs to Axiom", exception);
        }
    }

    static boolean isToolSlotActive() {
        return INSTANCE.toolSlotActive();
    }

    boolean toolSlotActive() {
        if (!installed) return false;
        if (toolSlotActive == null) return true;
        try {
            return (boolean) toolSlotActive.invoke(null);
        } catch (ReflectiveOperationException | LinkageError exception) {
            LOGGER.warn("Cannot check Axiom's tool slot; yielding wand inputs to Axiom", exception);
            toolSlotActive = null;
            return true;
        }
    }
}
