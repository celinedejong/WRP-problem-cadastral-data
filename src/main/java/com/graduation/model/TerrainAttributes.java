/** Commented by AI to represent the attributes of a terrain type, detail, and function. */
package com.graduation.model;

import com.fasterxml.jackson.databind.JsonNode;

/** Source classifications retained independently of the experimental routing weight. */
public record TerrainAttributes(String type, String detail, String function) {
    public static final TerrainAttributes UNKNOWN = new TerrainAttributes("", "", "");

    /** Extract terrain type, detail and function from processed fields or source-layer aliases. */
    public static TerrainAttributes fromProperties(String layer, JsonNode properties) {
        if (properties == null || !properties.isObject()) return UNKNOWN;
        if (properties.has("terrain_type")) return new TerrainAttributes(
                value(properties, "terrain_type"), value(properties, "terrain_detail"), value(properties, "function"));
        boolean water = "WATER".equals(layer);
        boolean rail = "SPOREN".equals(layer);
        return new TerrainAttributes(
                water || rail ? value(properties, "bgt-type", "type", "class")
                    : value(properties, "bgt-fysiekVoorkomen", "fysiek_voorkomen", "fysiekVoorkomen", "class"),
                water || rail ? value(properties, "plus-type", "plus_type")
                    : value(properties, "plus-fysiekVoorkomen", "plus_fysiek_voorkomen"),
                value(properties, "functie", "bgt-functie", "function"));
    }

    /** Return the first usable text classification, skipping empty and missing-value markers. */
    private static String value(JsonNode properties, String... keys) {
        for (String key : keys) {
            JsonNode node = properties.get(key);
            if (node == null || !node.isTextual()) continue;
            String text = node.asText().trim();
            if (!text.isEmpty() && !text.equalsIgnoreCase("waardeOnbekend")
                    && !text.equalsIgnoreCase("geenWaarde") && !text.equalsIgnoreCase("nietVanToepassing")) return text;
        }
        return "";
    }
}
