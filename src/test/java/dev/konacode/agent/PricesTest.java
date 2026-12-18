package dev.konacode.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PricesTest {

    @TempDir
    Path folder;

    @Test
    void aMissingFileGivesNoPrice() {
        assertEquals(Prices.NONE, Prices.read(folder.resolve("prices.json")));
        assertEquals(Optional.empty(), Prices.NONE.of("gpt-5-mini"));
    }

    @Test
    void readsThePriceOfEachModel() throws IOException {
        String json = "{\"gpt-5-mini\":{\"input\":0.25,\"cached\":0.025,\"output\":2.0},\"m\":{\"input\":1,\"cached\":0,\"output\":3}}";
        Path file = Files.writeString(folder.resolve("prices.json"), json);

        Prices prices = Prices.read(file);

        assertEquals(Optional.of(new Prices.Price(0.25, 0.025, 2.0)), prices.of("gpt-5-mini"));
        assertEquals(Optional.of(new Prices.Price(1, 0, 3)), prices.of("m"));
        assertEquals(Optional.empty(), prices.of("gpt-5.5"));
    }

    @Test
    void aFileThatIsNotAJsonObjectIsRefusedWithOneLineThatNamesTheFile() throws IOException {
        for (String text : List.of("{not json", "[]", "")) {
            Path file = Files.writeString(folder.resolve("prices.json"), text);

            IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> Prices.read(file), text);

            assertTrue(thrown.getMessage().contains(file.toString()), thrown.getMessage());
            assertFalse(thrown.getMessage().contains("\n"), thrown.getMessage());
        }
    }

    @Test
    void aPriceWithAMissingNegativeInfiniteOrTextValueIsRefused() throws IOException {
        for (String price : List.of("{\"input\":1,\"cached\":0}", "{\"input\":-1,\"cached\":0,\"output\":3}", "{\"input\":\"1\",\"cached\":0,\"output\":3}", "7",
                "{\"input\":1e400,\"cached\":0,\"output\":3}")) {
            Path file = Files.writeString(folder.resolve("prices.json"), "{\"model-x\":" + price + "}");

            IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> Prices.read(file), price);

            assertTrue(thrown.getMessage().contains("model-x"), thrown.getMessage());
            assertFalse(thrown.getMessage().contains("\n"), thrown.getMessage());
        }
    }
}
