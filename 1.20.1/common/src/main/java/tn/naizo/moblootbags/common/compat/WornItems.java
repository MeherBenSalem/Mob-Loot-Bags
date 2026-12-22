package tn.naizo.moblootbags.common.compat;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import org.jetbrains.annotations.Nullable;
import tn.naizo.moblootbags.common.MobLootBagsCommon;

/**
 * Items worn in accessory slots: Curios (Forge, NeoForge), Trinkets and Trinkets Updated. All three are optional, so
 * their APIs are looked up by name instead of being linked. The slots themselves come from data files:
 * {@code data/curios/tags}, {@code data/mob_loot_bags/curios/entities}, {@code data/trinkets/tags} and
 * {@code data/trinkets/entities}.
 */
public final class WornItems {
    private static @Nullable List<Api> apis;

    private WornItems() {
    }

    /** One accessory mod: {@code inventory} finds a wearer's slots, {@code isEquipped} asks them about an item. */
    private record Api(String name, Method inventory, Method isEquipped) {
        boolean wears(LivingEntity wearer, Item item) throws ReflectiveOperationException {
            Object slots = inventory.invoke(null, wearer);
            if (slots != null && !(slots instanceof Optional) && !isEquipped.getDeclaringClass().isInstance(slots)) {
                // Curios on Forge 1.20.1 answers with Forge's LazyOptional.
                slots = slots.getClass().getMethod("resolve").invoke(slots);
            }
            if (slots instanceof Optional<?> optional) {
                slots = optional.orElse(null);
            }
            return slots != null && (Boolean) isEquipped.invoke(slots, item);
        }
    }

    /** True if {@code player} wears {@code item} in any accessory slot. Always false without an accessory mod. */
    public static boolean isWorn(Player player, Item item) {
        if (apis == null) {
            apis = findApis();
        }
        for (Api api : apis) {
            try {
                if (api.wears(player, item)) {
                    return true;
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                MobLootBagsCommon.LOG.warn("Could not read the {} slots; items worn there are ignored", api.name(), e);
                List<Api> left = new ArrayList<>(apis);
                left.remove(api);
                apis = List.copyOf(left);
                return isWorn(player, item);
            }
        }
        return false;
    }

    private static List<Api> findApis() {
        List<Api> found = new ArrayList<>();
        find(found, "Curios", "top.theillusivec4.curios.api.CuriosApi", "getCuriosInventory",
                "top.theillusivec4.curios.api.type.capability.ICuriosItemHandler");
        find(found, "Trinkets", "dev.emi.trinkets.api.TrinketsApi", "getTrinketComponent",
                "dev.emi.trinkets.api.TrinketComponent");
        find(found, "Trinkets Updated", "eu.pb4.trinkets.api.TrinketsApi", "getAttachment",
                "eu.pb4.trinkets.api.TrinketAttachment");
        return List.copyOf(found);
    }

    private static void find(List<Api> found, String name, String api, String inventory, String slots) {
        ClassLoader loader = WornItems.class.getClassLoader();
        try {
            Class<?> apiClass = Class.forName(api, false, loader);
            found.add(new Api(name, apiClass.getMethod(inventory, LivingEntity.class),
                    Class.forName(slots, false, loader).getMethod("isEquipped", Item.class)));
            MobLootBagsCommon.LOG.info("{} found: the Fortune Talisman also works from its slots", name);
        } catch (ClassNotFoundException e) {
            // Not installed.
        } catch (ReflectiveOperationException | LinkageError e) {
            MobLootBagsCommon.LOG.warn("This version of {} is not supported; items worn in its slots are ignored", name, e);
        }
    }
}
