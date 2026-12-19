package org.lfps.mailboxes.view;

import java.sql.SQLException;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

import org.lfps.mailboxes.data.BoxInventoryRepository;
import org.lfps.mailboxes.data.PriceRepository;
import org.lfps.mailboxes.data.Setting;
import org.lfps.mailboxes.data.SettingsRepository;
import org.lfps.mailboxes.util.Errors;
import org.lfps.mailboxes.util.RentalLengths;

/**
 * A window for setting the price of each box size for each rental length, as
 * a grid with a column per size, cheapest first, and a row per rental length,
 * like the printed price sheet. Choosing a rental length on Add New Box or
 * when renewing fills in the price. What each size measures is also entered
 * here, in a row above the prices, for the printed price sheet, and so is
 * whether forwarding is allowed at each size.
 */
final class PricesView {

  /** The open prices window, or {@code null} if none is open. */
  private static Stage window;

  /**
   * Opens the prices window, or brings it to the front if it's already open.
   *
   * @param owner the window it belongs to
   */
  static void show(Stage owner) {
    if (window != null) {
      window.toFront();
      window.requestFocus();
      return;
    }

    var prices = new PriceRepository();
    var resultLabel = new Label();
    resultLabel.setId("pricesResultLabel");
    resultLabel.setWrapText(true);

    List<String> sizes = List.of();
    List<Integer> lengths = RentalLengths.parse(Setting.RENTAL_LENGTHS.defaultValue());
    Map<String, Long> saved = Map.of();
    Map<String, String> savedDescriptions = Map.of();
    Set<String> withoutForwarding = Set.of();
    try {
      try {
        lengths = RentalLengths.parse(new SettingsRepository().get(Setting.RENTAL_LENGTHS));
      } catch (IllegalArgumentException badSetting) {
        // Use the default lengths.
      }
      saved = prices.findAll();
      savedDescriptions = prices.findDescriptions();
      withoutForwarding = prices.findSizesWithoutForwarding();
      sizes = PriceRepository.cheapestFirst(new BoxInventoryRepository().sizes(), saved);
    } catch (SQLException e) {
      StatusText.showError(resultLabel, "Couldn't load prices." + Errors.detail(e));
    }

    // Leave rows under the size headings for what each size measures and
    // whether forwarding is allowed at it.
    var priceGrid = new PriceGrid(sizes, lengths, saved, "price", sizes.isEmpty() ? 0 : 2);
    var grid = priceGrid.grid;
    var measuresHeader = new Label("Measures");
    measuresHeader.setStyle("-fx-font-weight: bold;");
    if (!sizes.isEmpty()) {
      grid.add(measuresHeader, 0, 1);
      var forwardingHeader = new Label("Forwarding");
      forwardingHeader.setStyle("-fx-font-weight: bold;");
      grid.add(forwardingHeader, 0, 2);
    }

    // What each size measures, for the price sheet, keyed by size.
    var descriptionFields = new LinkedHashMap<String, TextField>();
    for (var col = 0; col < sizes.size(); col++) {
      var size = sizes.get(col);
      var description = new TextField(savedDescriptions.getOrDefault(size.toLowerCase(), ""));
      description.setId("measures-" + size.toLowerCase());
      description.setPromptText("e.g. 3¾\" x 5\" x 14\"");
      description.setStyle("-fx-pref-width: 11em;");
      descriptionFields.put(size, description);
      grid.add(description, col + 1, 1);
    }

    // Whether forwarding is allowed at each size, keyed by size.
    var forwardingBoxes = new LinkedHashMap<String, CheckBox>();
    for (var col = 0; col < sizes.size(); col++) {
      var size = sizes.get(col);
      var allowed = new CheckBox("Allowed");
      allowed.setId("forwarding-" + size.toLowerCase());
      allowed.setSelected(!withoutForwarding.contains(size.trim().toLowerCase(Locale.ROOT)));
      forwardingBoxes.put(size, allowed);
      grid.add(allowed, col + 1, 2);
    }

    var explanation = new Label((sizes.isEmpty()
        ? "No sizes are recorded in the box inventory, so there's only a default price for each rental length. "
            + "Record sizes on the Box Inventory screen to price them separately. "
        : "")
        + "The default price is used for boxes with no size, or whose size has no price for that length. "
        + "Leave a price blank if there isn't one. Choosing a rental length on Add New Box or when renewing "
        + "fills in the price, which can still be changed. What each size measures is shown on the "
        + "printed price sheet."
        + (sizes.isEmpty() ? "" : " Under Forwarding, tick the sizes you offer mail forwarding for. "
            + "A forwarding-only customer whose box number is a size that isn't ticked pays the price of the "
            + "next size up that is."));
    explanation.setWrapText(true);
    explanation.setStyle("-fx-max-width: 36em;");

    var stage = new Stage();

    var saveBtn = new Button("Save");
    saveBtn.setId("pricesSaveButton");
    saveBtn.setDefaultButton(true);
    saveBtn.setOnAction(e -> {
      Map<String, Long> toSave;
      try {
        toSave = priceGrid.read();
      } catch (IllegalArgumentException ex) {
        StatusText.showError(resultLabel, ex.getMessage());
        return;
      }
      var descriptions = new HashMap<String, String>();
      descriptionFields.forEach((size, field) -> descriptions.put(size, field.getText()));
      var forwardingAllowed = new HashMap<String, Boolean>();
      forwardingBoxes.forEach((size, box) -> forwardingAllowed.put(size, box.isSelected()));
      try {
        prices.save(toSave);
        prices.saveDescriptions(descriptions);
        prices.saveForwardingAllowed(forwardingAllowed);
      } catch (SQLException ex) {
        StatusText.showError(resultLabel, "Couldn't save. Please try again." + Errors.detail(ex));
        return;
      }
      priceGrid.show(toSave);
      resultLabel.setStyle("-fx-text-fill: green;");
      resultLabel.setText("Saved");
    });

    var printBtn = new Button("Print Price Sheet…");
    printBtn.setId("printPriceSheetButton");
    printBtn.setOnAction(e -> PriceSheetView.showPriceSheet(owner));

    var closeBtn = new Button("Close");
    closeBtn.setId("pricesCloseButton");
    closeBtn.setCancelButton(true);
    closeBtn.setOnAction(e -> stage.close());

    var title = new Label("Prices");
    title.setStyle("-fx-font-size: 1.25em; -fx-font-weight: bold;");

    // A price change scheduled for a later date, set on its own window.
    var changeLabel = new Label();
    changeLabel.setId("priceChangeLabel");
    changeLabel.setWrapText(true);
    Runnable showChange = () -> changeLabel.setText(describeChange());
    showChange.run();
    var changeBtn = new Button("Price Change…");
    changeBtn.setId("priceChangeButton");
    changeBtn.setOnAction(e -> PriceChangeView.show(stage, owner, showChange));
    var changeHeader = new Label("Price Change");
    changeHeader.setStyle("-fx-font-size: 1.1em; -fx-font-weight: bold;");
    var changeBox = new VBox(8, changeHeader, changeLabel, changeBtn);

    var content = new VBox(12, title, explanation, grid, new HBox(10, saveBtn, printBtn, closeBtn), resultLabel,
        new Separator(), changeBox);
    content.setPadding(new Insets(20));

    var scrollPane = new ScrollPane(content);
    scrollPane.setFitToWidth(true);
    AppWindow.applyTextSize(scrollPane);

    stage.initOwner(owner);
    stage.setTitle("Prices");
    stage.setScene(new Scene(scrollPane));
    stage.setOnHidden(e -> window = null);
    window = stage;
    AppWindow.showWithinScreen(stage);
  }

  /**
   * Returns the size whose price a box is charged: its size in the box
   * inventory or, for a forwarding-only box, the size
   * {@link PriceRepository#sizeForForwarding} gives, which may be bigger.
   *
   * @param boxNumber the box number; may be blank or {@code null}
   * @param forwardingOnly whether the box is forwarding only
   * @return the size, or {@code null} if it has none
   * @throws SQLException if the sizes or prices can't be read
   */
  static String sizeCharged(String boxNumber, boolean forwardingOnly) throws SQLException {
    var size = boxNumber == null || boxNumber.isBlank() ? null : new BoxInventoryRepository().sizeOf(boxNumber);
    return forwardingOnly ? new PriceRepository().sizeForForwarding(size) : size;
  }

  /**
   * Returns the price of renting a box, or of forwarding for a
   * forwarding-only one, for a number of months, based on the size from
   * {@link #sizeCharged}.
   *
   * @param boxNumber the box number; may be blank or {@code null}
   * @param forwardingOnly whether the box is forwarding only
   * @param months the rental length
   * @return the price in cents, or {@code null} if there's no price for it
   *     or the prices can't be read
   */
  static Long priceFor(String boxNumber, boolean forwardingOnly, int months) {
    try {
      return new PriceRepository().priceFor(sizeCharged(boxNumber, forwardingOnly), months);
    } catch (SQLException e) {
      return null;
    }
  }

  /**
   * Says whether a price change is scheduled, and when it starts.
   *
   * @return the description
   */
  private static String describeChange() {
    try {
      var change = new PriceRepository().findChange();
      return change == null
          ? "To raise prices from a later date, click Price Change…. You can also print notices for box holders."
          : "New prices start on " + change.startsOn.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))
              + ". Until then, adding or renewing a box uses the prices above. To see or change the new prices, "
              + "or print notices, click Price Change….";
    } catch (SQLException e) {
      return "Couldn't check for a price change." + Errors.detail(e);
    }
  }


  /** Not used: the window is built with static methods. */
  private PricesView() {
  }

}
