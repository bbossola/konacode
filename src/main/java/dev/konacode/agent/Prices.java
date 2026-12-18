package dev.konacode.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The price of each model, in dollars for one million tokens. konacode holds no price in its code,
 * because a price changes and a number in the code is wrong on the day it changes.
 */
public record Prices(Map<String, Price> byModel) {

    public record Price(double input, double cached, double output) {}

    public static final Prices NONE = new Prices(Map.of());

    public Prices {
        byModel = Map.copyOf(byModel);
    }

    public Optional<Price> of(String model) {
        return Optional.ofNullable(byModel.get(model));
    }

    /**
     * A missing file gives {@link #NONE}. A file that konacode cannot use is an
     * {@link IllegalArgumentException} with one line, because every wrong value ends konacode that way.
     */
    public static Prices read(Path file) {
        if (!Files.exists(file)) {
            return NONE;
        }
        JsonNode root;
        try {
            root = new ObjectMapper().readTree(file.toFile());
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(file + " is not JSON: " + String.valueOf(e.getOriginalMessage()).replace('\n', ' '));
        } catch (IOException e) {
            throw new IllegalArgumentException(file + " cannot be read: " + e.getMessage());
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException(file + " must hold one JSON object.");
        }
        Map<String, Price> prices = new HashMap<>();
        for (Map.Entry<String, JsonNode> entry : root.properties()) {
            JsonNode price = entry.getValue();
            prices.put(entry.getKey(), new Price(dollars(file, entry.getKey(), price, "input"), dollars(file, entry.getKey(), price, "cached"),
                    dollars(file, entry.getKey(), price, "output")));
        }
        return new Prices(prices);
    }

    private static double dollars(Path file, String model, JsonNode price, String field) {
        JsonNode value = price.path(field);
        if (!value.isNumber() || !Double.isFinite(value.asDouble()) || value.asDouble() < 0) {
            throw new IllegalArgumentException(file + ": the price of " + model + " needs a finite number of 0 or more in \"" + field + "\".");
        }
        return value.asDouble();
    }
}
