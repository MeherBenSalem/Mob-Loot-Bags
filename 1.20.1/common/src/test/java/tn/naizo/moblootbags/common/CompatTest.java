package tn.naizo.moblootbags.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import tn.naizo.moblootbags.common.config.ClientConfig;
import tn.naizo.moblootbags.common.config.CommentedJson;
import tn.naizo.moblootbags.common.config.Json;

/** The optional mod support: the slot data files Curios and Trinkets read, and the Loot Beams switch. */
class CompatTest {
    private static JsonObject data(String path) throws IOException {
        try (InputStream in = CompatTest.class.getResourceAsStream("/data/" + path)) {
            assertNotNull(in, path);
            return CommentedJson.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static String only(JsonObject json, String key) {
        assertEquals(1, json.getAsJsonArray(key).size());
        return json.getAsJsonArray(key).get(0).getAsString();
    }

    @Test
    void fortuneTalismanFitsTheCuriosCharmSlot() throws IOException {
        assertEquals("mob_loot_bags:fortune_talisman", only(data("curios/tags/items/charm.json"), "values"));
        JsonObject slots = data("mob_loot_bags/curios/entities/fortune_talisman.json");
        assertEquals("minecraft:player", only(slots, "entities"));
        assertEquals("charm", only(slots, "slots"));
    }

    @Test
    void fortuneTalismanFitsTheTrinketsNecklaceSlot() throws IOException {
        assertEquals("mob_loot_bags:fortune_talisman", only(data("trinkets/tags/items/chest/necklace.json"), "values"));
        JsonObject slots = data("trinkets/entities/mob_loot_bags.json");
        assertEquals("minecraft:player", only(slots, "entities"));
        assertEquals("chest/necklace", only(slots, "slots"));
    }

    @Test
    void lootBeamsModIsUsedUnlessTurnedOff() {
        assertTrue(ClientConfig.from(ClientConfig.spec().defaults()).useLootBeamsMod);
        assertTrue(ClientConfig.from(new JsonObject()).useLootBeamsMod);
        assertFalse(ClientConfig.from(Json.obj("use_loot_beams_mod", false)).useLootBeamsMod);
    }
}
