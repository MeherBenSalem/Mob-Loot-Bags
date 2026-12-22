package tn.naizo.moblootbags.common.client;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import org.jetbrains.annotations.Nullable;
import tn.naizo.moblootbags.common.MobLootBagsCommon;
import tn.naizo.moblootbags.common.config.ClientConfig;
import tn.naizo.moblootbags.common.config.LootBagsConfig;
import tn.naizo.moblootbags.common.content.BagType;
import tn.naizo.moblootbags.common.item.LootBagItem;

/**
 * Hands dropped bags over to a Loot Beams mod when one is installed, so they match the beams on other loot. Every
 * version of that mod uses the id {@code lootbeams}, in two families:
 * <ul>
 * <li>Loot Beams, Loot Beams Up and Loot Beams Reforged light up anything above Common rarity in the colour of its
 * name, which bags already have. Only this mod's own particles have to step aside.</li>
 * <li>Loot Beams: Refork and Yet Another Loot Beams Mod only light up equipment, in vanilla rarity colours. Bags are
 * added to their extra whitelist and rarity sources, which are looked up by name because the mod is optional.</li>
 * </ul>
 */
public final class LootBeamsCompat {
    private static final String REFORK = "me.clefal.lootbeams.";

    private enum State { ABSENT, NAME_COLOURED, REGISTERED }

    private static @Nullable State state;

    private LootBeamsCompat() {
    }

    /** Called when joining a world: every mod is set up by then and no dropped item has been drawn yet. */
    public static void init() {
        if (state != null) {
            return;
        }
        state = State.ABSENT;
        if (!MobLootBagsCommon.platform().isModLoaded("lootbeams")) {
            return;
        }
        try {
            Class.forName(REFORK + "LootBeamsConstants", false, LootBeamsCompat.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            state = State.NAME_COLOURED;
            MobLootBagsCommon.LOG.info("Loot Beams found: it draws the beams of dropped bags");
            return;
        }
        try {
            registerBags();
            state = State.REGISTERED;
            MobLootBagsCommon.LOG.info("Loot Beams (Refork) found: it draws the beams of dropped bags");
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            MobLootBagsCommon.LOG.warn("This version of Loot Beams is not supported; dropped bags keep their own beams", e);
        }
    }

    /** True if the Loot Beams mod draws this bag's beam, so this mod must not. */
    public static boolean draws(ItemStack bag) {
        if (!LootBagsConfig.client().useLootBeamsMod || state == null) {
            return false;
        }
        return switch (state) {
            case ABSENT -> false;
            case NAME_COLOURED -> bag.getRarity() != Rarity.COMMON;
            case REGISTERED -> true;
        };
    }

    /** The bag's type if the Loot Beams mod should light it up, else null. */
    private static @Nullable BagType litBag(Object entity) {
        ClientConfig config = LootBagsConfig.client();
        if (!config.useLootBeamsMod || !(entity instanceof ItemEntity item)) {
            return null;
        }
        BagType type = LootBagItem.typeOf(item.getItem());
        return type != null && LootBeams.rank(type) >= config.beamMinRank ? type : null;
    }

    @SuppressWarnings("unchecked")
    private static void registerBags() throws ReflectiveOperationException {
        Class<?> itemClass = refork("data.lbitementity.LBItemEntity");
        Class<?> rarityClass = refork("data.lbitementity.rarity.LBRarity");
        Class<?> colorClass = refork("data.lbitementity.rarity.LBColor");
        Class<?> applierClass = refork("data.lbitementity.rarity.ILBRarityApplier");
        Method entityOf = itemClass.getMethod("item");
        Method newItem = itemClass.getMethod("of", ItemEntity.class, rarityClass);
        Method newRarity = rarityClass.getMethod("of", Component.class, colorClass, int.class);
        Method newColor = colorClass.getMethod("fromRGB", int.class);

        // Refork's appliers answer with its bundled Vavr Option, Yet Another Loot Beams Mod's with java.util.Optional.
        Class<?> function = applierClass.getInterfaces()[0];
        Function<Object, Object> some;
        Object none;
        if (function == Function.class) {
            some = Optional::of;
            none = Optional.empty();
        } else {
            Class<?> option = Class.forName(function.getPackageName() + ".control.Option", true, applierClass.getClassLoader());
            Method newOption = option.getMethod("some", Object.class);
            some = value -> call(newOption, null, value);
            none = option.getMethod("none").invoke(null);
        }

        InvocationHandler applier = (proxy, method, args) -> {
            if (method.getName().equals("apply") && method.getParameterCount() == 1) {
                BagType type = litBag(args[0]);
                if (type == null) {
                    return none;
                }
                Object rarity = newRarity.invoke(null, Component.translatable(type.translationKey()),
                        newColor.invoke(null, type.color()), LootBeams.rank(type));
                return some.apply(newItem.invoke(null, args[0], rarity));
            }
            return switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> "Mob Loot Bags";
                default -> throw new UnsupportedOperationException(method.toString());
            };
        };
        Predicate<Object> whitelist = item -> litBag(call(entityOf, item)) != null;

        List<Object> conditions = (List<Object>) read(refork("config.persistent.PersistentConfigData"), "conditions",
                read(refork("config.persistent.WhitelistCondition"), "INSTANCE", null));
        List<Object> sources = (List<Object>) read(refork("data.lbitementity.InternalLBItemEntityProvider"), "sources", null);
        sources.add(0, Proxy.newProxyInstance(applierClass.getClassLoader(), new Class<?>[]{applierClass}, applier));
        conditions.add(whitelist);
    }

    private static Class<?> refork(String name) throws ClassNotFoundException {
        return Class.forName(REFORK + name, true, LootBeamsCompat.class.getClassLoader());
    }

    private static Object read(Class<?> owner, String name, @Nullable Object instance) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }

    private static Object call(Method method, @Nullable Object instance, Object... args) {
        try {
            return method.invoke(instance, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
