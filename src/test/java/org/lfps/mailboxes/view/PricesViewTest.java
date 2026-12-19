package org.lfps.mailboxes.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import javafx.stage.Window;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.lfps.mailboxes.data.BoxInventoryRepository;
import org.lfps.mailboxes.data.Database;
import org.lfps.mailboxes.data.PriceRepository;
import org.lfps.mailboxes.data.TestSandbox;
import org.lfps.mailboxes.util.RentalLengths;

/**
 * UI tests for setting prices and for Add New Box filling them in.
 */
class PricesViewTest {

  private final PriceRepository prices = new PriceRepository();

  private Stage mainWindow;

  @BeforeAll
  static void startJavaFx() {
    FxTestSupport.start();
  }

  @BeforeEach
  void openMainWindow() throws SQLException {
    emptyDatabase();
    new BoxInventoryRepository().add(List.of("1", "2"), "Large");
    new BoxInventoryRepository().add(List.of("3"), "small");
    new BoxInventoryRepository().add(List.of("4"), null);
    mainWindow = FxTestSupport.call(() -> {
      var stage = new Stage();
      BoxInventoryView.show(stage);
      return stage;
    });
  }

  @AfterEach
  void closeAllWindows() throws SQLException {
    FxTestSupport.run(() -> {
      for (var window : List.copyOf(Window.getWindows())) {
        window.hide();
      }
    });
    // Other tests add boxes that aren't in an inventory, and don't expect prices.
    emptyDatabase();
  }

  @Test
  void showsAColumnForEachSizeAndTheDefaultWithSavedPrices() throws SQLException {
    prices.save(Map.of(PriceRepository.key("large", 6), 9000L));
    var window = openPrices();

    for (var id : List.of("price-large-1", "price-large-12", "price-small-3", "price-default-6")) {
      assertNotNull(FxTestSupport.call(() -> field(window, id)), id);
    }
    assertEquals("$90.00", FxTestSupport.call(() -> field(window, "price-large-6").getText()));
    assertEquals("", FxTestSupport.call(() -> field(window, "price-small-6").getText()));
  }

  @Test
  void laysOutSizesAcrossWithWhatTheyMeasureAboveARowForEachLength() {
    var window = openPrices();

    FxTestSupport.run(() -> {
      var measures = field(window, "measures-large");
      var shortest = field(window, "price-large-1");
      var longest = field(window, "price-large-12");
      assertEquals(GridPane.getColumnIndex(measures), GridPane.getColumnIndex(shortest));
      assertEquals(GridPane.getColumnIndex(measures), GridPane.getColumnIndex(longest));
      assertTrue(GridPane.getRowIndex(measures) < GridPane.getRowIndex(shortest));
      assertTrue(GridPane.getRowIndex(shortest) < GridPane.getRowIndex(longest));
      var small = field(window, "price-small-1");
      var byDefault = field(window, "price-default-1");
      assertEquals(GridPane.getRowIndex(shortest), GridPane.getRowIndex(small));
      assertTrue(GridPane.getColumnIndex(shortest) < GridPane.getColumnIndex(byDefault));
      assertTrue(GridPane.getColumnIndex(small) < GridPane.getColumnIndex(byDefault));
    });
  }

  @Test
  void thePrintedSheetShowsEachPriceUnderItsOwnSizeAndLength() throws SQLException {
    new BoxInventoryRepository().add(List.of("5"), "Medium");
    var window = openPrices();
    // The shop's prices, by size, for 1, 3, 6, and 12 months. No two are the
    // same, so a price in the wrong row or column would show up.
    var entered = new LinkedHashMap<String, List<String>>();
    entered.put("small", List.of("15", "39", "69", "120"));
    entered.put("medium", List.of("20", "54", "96", "168"));
    entered.put("large", List.of("30", "81", "144", "252"));
    var lengths = List.of(1, 3, 6, 12);

    FxTestSupport.run(() -> {
      entered.forEach((size, amounts) -> {
        for (var i = 0; i < lengths.size(); i++) {
          field(window, "price-" + size + "-" + lengths.get(i)).setText(amounts.get(i));
        }
      });
      ((Button) window.getScene().lookup("#pricesSaveButton")).fire();
    });
    assertEquals("Saved", text(window));

    var content = PriceSheet.load();
    assertEquals(lengths, content.lengths);
    var page = FxTestSupport.call(() -> Printing.layOut(PriceSheet.page(content, LocalDate.of(2026, 10, 29))));
    var col = 0;
    for (var size : entered.keySet()) {
      assertEquals(size, content.columns.get(col).heading.toLowerCase());
      for (var i = 0; i < lengths.size(); i++) {
        var id = "sheetPrice-" + lengths.get(i) + "-" + col;
        assertEquals("$" + entered.get(size).get(i) + ".00", FxTestSupport.call(() -> cellText(page, id)),
            size + " for " + lengths.get(i) + " months");
      }
      col++;
    }
  }

  @Test
  void savesWhatEachSizeMeasures() throws SQLException {
    prices.saveDescriptions(Map.of("Large", "11 x 6 x 14"));
    var window = openPrices();
    assertEquals("11 x 6 x 14", FxTestSupport.call(() -> field(window, "measures-large").getText()));
    // The default prices aren't a size, so they have nothing to measure.
    assertEquals(null, FxTestSupport.call(() -> window.getScene().lookup("#measures-")));

    FxTestSupport.run(() -> {
      field(window, "measures-small").setText(" 3 x 5 x 14 ");
      field(window, "measures-large").setText("");
      ((Button) window.getScene().lookup("#pricesSaveButton")).fire();
    });

    assertEquals(Map.of("small", "3 x 5 x 14"), prices.findDescriptions());
  }

  @Test
  void savesWhichSizesForwardingIsAllowedAt() throws SQLException {
    var window = openPrices();
    FxTestSupport.run(() -> {
      var small = (CheckBox) window.getScene().lookup("#forwarding-small");
      var large = (CheckBox) window.getScene().lookup("#forwarding-large");
      assertFalse(small.isSelected());
      assertTrue(large.isSelected());
      small.setSelected(true);
      large.setSelected(false);
      ((Button) window.getScene().lookup("#pricesSaveButton")).fire();
    });

    assertEquals("Saved", text(window));
    assertEquals(Set.of("large"), prices.findSizesWithoutForwarding());
  }

  @Test
  void savesPricesAndTidiesThem() throws SQLException {
    var window = openPrices();

    FxTestSupport.run(() -> {
      field(window, "price-large-6").setText("90");
      field(window, "price-default-12").setText("$110.5");
      ((Button) window.getScene().lookup("#pricesSaveButton")).fire();
    });

    assertEquals("Saved", text(window));
    assertEquals(Map.of(PriceRepository.key("Large", 6), 9000L,
        PriceRepository.key(PriceRepository.DEFAULT_SIZE, 12), 11050L), prices.findAll());
    assertEquals("$110.50", FxTestSupport.call(() -> field(window, "price-default-12").getText()));
  }

  @Test
  void rejectsAPriceThatIsntMoneyAndSavesNothing() throws SQLException {
    var window = openPrices();

    FxTestSupport.run(() -> {
      field(window, "price-large-6").setText("90");
      field(window, "price-small-1").setText("ten");
      ((Button) window.getScene().lookup("#pricesSaveButton")).fire();
    });

    assertEquals("\"ten\" isn't a price. Enter prices in dollars and cents, like 60 or 60.00.", text(window));
    assertEquals(Map.of(), prices.findAll());
  }

  @Test
  void openingAgainReusesTheOpenWindow() {
    var first = openPrices();
    FxTestSupport.run(() -> ((Button) mainWindow.getScene().getRoot().lookup("#inventoryPricesButton")).fire());
    assertSame(first, pricesWindow());
  }

  @Test
  void addNewBoxFillsInThePriceOnceTheBoxAndLengthAreChosen() throws SQLException {
    prices.save(Map.of(PriceRepository.key("Large", 6), 9000L, PriceRepository.key("small", 6), 5000L));
    FxTestSupport.run(() -> AddBoxView.show(mainWindow));
    var amount = FxTestSupport.call(() -> (TextField) mainWindow.getScene().getRoot().lookup("#amountField"));

    // No box number yet, and no default price, so nothing to fill in.
    FxTestSupport.run(() -> buttonLabeled(RentalLengths.label(6)).fire());
    assertEquals("", FxTestSupport.call(amount::getText));

    FxTestSupport.run(() -> boxNumberField().setText("2"));
    assertEquals("$90.00", FxTestSupport.call(amount::getText));

    FxTestSupport.run(() -> boxNumberField().setText("3"));
    assertEquals("$50.00", FxTestSupport.call(amount::getText));
  }

  /** Opens the Prices window from the Box Inventory screen and returns it. */
  private Stage openPrices() {
    FxTestSupport.run(() -> ((Button) mainWindow.getScene().getRoot().lookup("#inventoryPricesButton")).fire());
    var window = pricesWindow();
    assertNotNull(window);
    return window;
  }

  /**
   * Returns the open Prices window, or {@code null} if there isn't one.
   */
  private static Stage pricesWindow() {
    return FxTestSupport.call(() -> Window.getWindows().stream()
        .filter(w -> w instanceof Stage && w.getScene() != null && w.getScene().lookup("#pricesSaveButton") != null)
        .map(w -> (Stage) w)
        .findFirst()
        .orElse(null));
  }

  /** Returns the text field with the given id on a window. */
  private static TextField field(Stage window, String id) {
    return (TextField) window.getScene().lookup("#" + id);
  }

  /** Returns the text in a cell of the printed sheet's table of prices. */
  private static String cellText(Region page, String id) {
    return ((Label) ((Parent) page.lookup("#" + id)).getChildrenUnmodifiable().get(0)).getText();
  }

  /** Returns the message under the Prices window's Save button. */
  private static String text(Stage window) {
    return FxTestSupport.call(() -> ((Label) window.getScene().lookup("#pricesResultLabel")).getText());
  }

  /** Returns the box number field on Add New Box. */
  private TextField boxNumberField() {
    return mainWindow.getScene().getRoot().lookupAll(".text-field").stream()
        .map(node -> (TextField) node)
        .filter(f -> "310 (required)".equals(f.getPromptText()))
        .findFirst()
        .orElseThrow();
  }

  /** Returns the button on the main window with the given text. */
  private Button buttonLabeled(String text) {
    return mainWindow.getScene().getRoot().lookupAll(".button").stream()
        .map(node -> (Button) node)
        .filter(b -> text.equals(b.getText()))
        .findFirst()
        .orElseThrow();
  }

  /** Deletes the prices, sizes, inventory, and settings from the test database. */
  private static void emptyDatabase() throws SQLException {
    TestSandbox.require();
    Database.prepareDataDir();
    Database.initSchema();
    try (var conn = Database.connect(); var stmt = conn.createStatement()) {
      stmt.execute("DELETE FROM settings");
      stmt.execute("DELETE FROM prices");
      stmt.execute("DELETE FROM scheduled_prices");
      stmt.execute("DELETE FROM box_sizes");
      // Back to how it starts out, with forwarding allowed at all but Small.
      stmt.execute("DELETE FROM sizes_without_forwarding");
      stmt.execute("INSERT INTO sizes_without_forwarding (size) VALUES ('small')");
      stmt.execute("DELETE FROM box_inventory");
    }
  }

}
