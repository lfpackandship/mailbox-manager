package org.lfps.mailboxes.view;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.BiFunction;

import javafx.geometry.BoundingBox;
import javafx.geometry.Bounds;
import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import org.lfps.mailboxes.data.BoxInventoryRepository;
import org.lfps.mailboxes.data.PriceRepository;
import org.lfps.mailboxes.data.Setting;
import org.lfps.mailboxes.data.SettingsRepository;
import org.lfps.mailboxes.model.Mailbox;
import org.lfps.mailboxes.util.Money;
import org.lfps.mailboxes.util.RentalLengths;

/**
 * The printed price sheet handed to customers: the shop's name and details,
 * what the service includes, and a table of prices with a column for each box
 * size and a row for each rental length. As a renewal reminder, it also says
 * which box it's for and when its rental ends, with the end date and the
 * box's size circled. A forwarding-only box's reminder is about renewing its
 * mail forwarding instead, with its own message, and the size circled is the
 * one it pays for, which may be bigger than its box number's. While a
 * price change is coming up, the price sheet and reminders show the new
 * prices beside today's, as the notice does. As a price change notice, it says when new prices start and shows one table
 * with today's price and the new one in each cell, with the box's size
 * circled.
 */
final class PriceSheet {

  /** How wide a page is laid out, in points (1/72 inch): letter paper less margins. */
  static final double PAGE_WIDTH = 540;

  /** How much room is left on each side of a cell on a price change notice, in points. */
  private static final double COMPACT_SIDES = 7;

  /**
   * The size of the prices on a price change notice, in points, unless they
   * have to be smaller to fit.
   */
  private static final double CHANGE_SIZE = 13;

  /** The color of the circles, like a red pen. It prints dark grey in black and white. */
  private static final Color INK = Color.web("#c62828");

  /** One column of prices: a box size, or the default prices. */
  static final class Column {

    /** The size, or {@link PriceRepository#DEFAULT_SIZE} for the default prices. */
    final String size;

    /** What the column is headed with. */
    final String heading;

    /** What the size measures, or an empty string. */
    final String description;

    /** The price in cents for each rental length that has one. */
    final Map<Integer, Long> prices;

    /**
     * Makes a column.
     *
     * @param size the size, or {@link PriceRepository#DEFAULT_SIZE} for the
     *     default prices
     * @param heading what the column is headed with
     * @param description what the size measures, or an empty string
     * @param prices the price in cents for each rental length that has one
     */
    Column(String size, String heading, String description, Map<Integer, Long> prices) {
      this.size = size;
      this.heading = heading;
      this.description = description;
      this.prices = prices;
    }

  }

  /** Everything printed on the sheet apart from the box it's for. */
  static final class Content {

    /** The shop's name, at the top of the page. */
    final String shopName;

    /** The shop's address and phone number, one item per line. */
    final String shopDetails;

    /** The text above the prices; lines starting with "-" are bullet points. */
    final String intro;

    /** The text below the prices. */
    final String note;

    /** The message on a renewal reminder, under the end date. */
    final String reminderMessage;

    /** The message on a forwarding-only box's renewal reminder. */
    final String forwardingReminderMessage;

    /** The message on a price change notice, under the day new prices start. */
    final String priceChangeMessage;

    /** The rental lengths with a price, one row each, shortest first. */
    final List<Integer> lengths;

    /**
     * The sizes with a price, one column each, cheapest first, then the
     * default prices if there are any.
     */
    final List<Column> columns;

    /**
     * Makes the content.
     *
     * @param shopName the shop's name
     * @param shopDetails the shop's address and phone number
     * @param intro the text above the prices
     * @param note the text below the prices
     * @param reminderMessage the message on a renewal reminder
     * @param forwardingReminderMessage the message on a forwarding-only box's
     *     renewal reminder
     * @param priceChangeMessage the message on a price change notice
     * @param lengths the rental lengths with a price, shortest first
     * @param columns the columns of prices, cheapest size first
     */
    Content(String shopName, String shopDetails, String intro, String note, String reminderMessage,
        String forwardingReminderMessage, String priceChangeMessage, List<Integer> lengths,
        List<Column> columns) {
      this.shopName = shopName;
      this.shopDetails = shopDetails;
      this.intro = intro;
      this.note = note;
      this.reminderMessage = reminderMessage;
      this.forwardingReminderMessage = forwardingReminderMessage;
      this.priceChangeMessage = priceChangeMessage;
      this.lengths = lengths;
      this.columns = columns;
    }

    /**
     * Returns the column holding the prices a box of a size is charged: its
     * size's column, or the default prices if its size has none.
     *
     * @param size the box's size, or {@code null} if it has none
     * @return the column, or {@code null} if no prices apply to the box
     */
    Column columnFor(String size) {
      var key = size == null ? PriceRepository.DEFAULT_SIZE : size.trim().toLowerCase(Locale.ROOT);
      Column fallback = null;
      for (var column : columns) {
        var columnKey = column.size.toLowerCase(Locale.ROOT);
        if (!key.isEmpty() && columnKey.equals(key)) {
          return column;
        }
        if (columnKey.isEmpty()) {
          fallback = column;
        }
      }
      return fallback;
    }

  }

  /**
   * Loads the sheet's wording from the settings, and the prices, sizes, and
   * rental lengths.
   *
   * @return the content
   * @throws SQLException if it can't be read
   */
  static Content load() throws SQLException {
    return load(new PriceRepository().findAll());
  }

  /**
   * Loads the sheet as it will be once a price change starts: today's prices
   * with the change's prices in place of them.
   *
   * @param change the price change
   * @return the content
   * @throws SQLException if it can't be read
   */
  static Content loadAfter(PriceRepository.PriceChange change) throws SQLException {
    return load(change.applyTo(new PriceRepository().findAll()));
  }

  /**
   * Loads the sheet's wording from the settings, and the sizes and rental
   * lengths, with the given prices.
   *
   * @param saved the prices, keyed by {@link PriceRepository#key(String, int)}
   * @return the content
   * @throws SQLException if it can't be read
   */
  private static Content load(Map<String, Long> saved) throws SQLException {
    var settings = new SettingsRepository();
    List<Integer> lengths;
    try {
      lengths = RentalLengths.parse(settings.get(Setting.RENTAL_LENGTHS));
    } catch (IllegalArgumentException badSetting) {
      lengths = RentalLengths.parse(Setting.RENTAL_LENGTHS.defaultValue());
    }
    var descriptions = new PriceRepository().findDescriptions();

    var columns = new ArrayList<Column>();
    for (var size : PriceRepository.cheapestFirst(new BoxInventoryRepository().sizes(), saved)) {
      var sizePrices = pricesFor(size, lengths, saved);
      if (!sizePrices.isEmpty()) {
        columns.add(new Column(size, size, descriptions.getOrDefault(size.toLowerCase(Locale.ROOT), ""),
            sizePrices));
      }
    }
    var defaultPrices = pricesFor(PriceRepository.DEFAULT_SIZE, lengths, saved);
    if (!defaultPrices.isEmpty()) {
      columns.add(new Column(PriceRepository.DEFAULT_SIZE, columns.isEmpty() ? "Price" : "Other sizes", "",
          defaultPrices));
    }

    var pricedLengths = new ArrayList<Integer>();
    for (var months : lengths) {
      if (columns.stream().anyMatch(column -> column.prices.containsKey(months))) {
        pricedLengths.add(months);
      }
    }

    return new Content(settings.get(Setting.SHOP_NAME), settings.get(Setting.SHOP_DETAILS),
        settings.get(Setting.PRICE_SHEET_INTRO), settings.get(Setting.PRICE_SHEET_NOTE),
        settings.get(Setting.REMINDER_MESSAGE), settings.get(Setting.FORWARDING_REMINDER_MESSAGE),
        settings.get(Setting.PRICE_CHANGE_MESSAGE), pricedLengths, columns);
  }

  /**
   * Builds the plain price sheet, for handing to new customers.
   *
   * @param content what to print
   * @param today the date the prices are given as of
   * @return the page, laid out {@link #PAGE_WIDTH} wide
   */
  static Region page(Content content, LocalDate today) {
    return page(content, null, null, null, null, today);
  }

  /**
   * Builds the price sheet, as a renewal reminder for a box if one is given.
   *
   * @param content what to print
   * @param mailbox the box the reminder is for, or {@code null} for the plain
   *     price sheet
   * @param size the size whose price the box pays, to circle, or {@code null}
   *     if it has none
   * @param today the date the reminder is printed
   * @return the page, laid out {@link #PAGE_WIDTH} wide
   */
  static Region page(Content content, Mailbox mailbox, String size, LocalDate today) {
    return page(content, null, null, mailbox, size, today);
  }

  /**
   * Builds the price sheet, as a renewal reminder for a box if one is given.
   * If a price change is coming up, the table shows today's prices and the
   * new ones together, under a heading saying when they start.
   *
   * @param content what to print
   * @param after what will be printed once the new prices start, or
   *     {@code null} if no price change is coming up
   * @param startsOn the day the new prices start, or {@code null} if no price
   *     change is coming up
   * @param mailbox the box the reminder is for, or {@code null} for the plain
   *     price sheet
   * @param size the size whose price the box pays, to circle, or {@code null}
   *     if it has none
   * @param today the date the reminder is printed
   * @return the page, laid out {@link #PAGE_WIDTH} wide
   */
  static Region page(Content content, Content after, LocalDate startsOn, Mailbox mailbox, String size,
      LocalDate today) {
    var marked = new Marked();
    var body = new VBox(16, shop(content));

    if (mailbox != null) {
      body.getChildren().add(reminder(marked, content, mailbox, today));
    }
    if (!content.intro.isBlank()) {
      body.getChildren().add(intro(content.intro));
    }

    if (after != null) {
      body.getChildren().add(heading("New prices from " + longDate(startsOn)));
      body.getChildren().add(changeTable(marked, content, after, mailbox != null, size, "sheet"));
    } else if (content.columns.isEmpty()) {
      var none = new Label("No prices have been set. Set them with Prices… in Settings.");
      none.setId("sheetNoPrices");
      body.getChildren().add(none);
    } else {
      body.getChildren().add(table(marked, content, mailbox == null ? null : content.columnFor(size), "sheet",
          "sizeCircle", false,
          (column, months) -> price(column.prices.get(months), 15)));
    }

    addNoteAndDate(body, content, (mailbox == null ? "Prices as of " : "Printed ") + longDate(today));
    return finish(marked, body);
  }

  /**
   * Builds a notice for a box that prices are changing, with one table
   * showing today's price and the new one in each cell, and the box's size
   * circled.
   *
   * @param current what's printed now, with today's prices
   * @param after what will be printed once the new prices start
   * @param mailbox the box the notice is for
   * @param size the size whose price the box pays, to circle, or {@code null}
   *     if it has none
   * @param startsOn the day the new prices start
   * @param today the date the notice is printed
   * @return the page, laid out {@link #PAGE_WIDTH} wide
   */
  static Region notice(Content current, Content after, Mailbox mailbox, String size, LocalDate startsOn,
      LocalDate today) {
    var marked = new Marked();
    var body = new VBox(14, shop(current));

    var title = new Label("Mailbox Price Change");
    title.setId("noticeTitle");
    title.setStyle("-fx-font-size: 18px; -fx-font-weight: bold;");

    var holder = mailbox.getHolderName();
    var box = new Label("Box " + mailbox.getBoxNumber().trim() + (holder.isEmpty() ? "" : " – " + holder));
    box.setId("noticeBox");
    box.setStyle("-fx-font-size: 15px;");

    var date = new Label(startsOn.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)));
    date.setId("noticeStartDate");
    date.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
    date.setMinWidth(Region.USE_PREF_SIZE);
    var before = new Label("New prices start on");
    before.setStyle("-fx-font-size: 15px;");
    before.setMinWidth(Region.USE_PREF_SIZE);
    // Room between the words and the circle around the date.
    var line = new HBox(14, before, date);
    line.setAlignment(Pos.BASELINE_LEFT);
    // Room for the circle around the date.
    line.setPadding(new Insets(4, 0, 4, 0));
    marked.circle("startDateCircle", 7, 3, date);

    var card = new VBox(6, title, box, line);
    if (mailbox.getEndDate() != null) {
      var ends = new Label((mailbox.getEndDate().isBefore(today) ? "Your rental ended on " : "Your rental ends on ")
          + longDate(mailbox.getEndDate()) + ".");
      ends.setId("noticeEndDate");
      card.getChildren().add(ends);
    }
    if (!current.priceChangeMessage.isBlank()) {
      var message = new Label(current.priceChangeMessage.strip());
      message.setId("noticeMessage");
      message.setWrapText(true);
      card.getChildren().add(message);
    }
    card.setPadding(new Insets(12));
    card.setStyle("-fx-border-color: black; -fx-border-width: 1.5; -fx-border-radius: 6;");
    body.getChildren().add(card);

    body.getChildren().add(heading("New prices from " + longDate(startsOn)));
    body.getChildren().add(changeTable(marked, current, after, true, size, "notice"));

    addNoteAndDate(body, after, "Printed " + longDate(today));
    return finish(marked, body);
  }

  /**
   * Builds the table of prices for a price change: today's price and the new
   * one in each cell, sized so changing prices fit on one line.
   *
   * @param marked the page, which draws the circle
   * @param current what's printed now, with today's prices
   * @param after what will be printed once the new prices start
   * @param circle whether to circle a box's size
   * @param size the size whose price the box pays, to circle, or {@code null}
   *     if it has none
   * @param idPrefix starts the ids of the table's parts, such as "notice"
   * @return the table, or a line saying there are no prices
   */
  private static Node changeTable(Marked marked, Content current, Content after, boolean circle, String size,
      String idPrefix) {
    var both = combined(current, after);
    if (both.columns.isEmpty()) {
      return new Label("No prices are set.");
    }
    var textSize = changeSize(both, current, after);
    return table(marked, both, circle ? both.columnFor(size) : null, idPrefix, "sizeCircle", true,
        (column, months) -> change(priceOf(current, column, months), priceOf(after, column, months), textSize));
  }

  /**
   * Combines today's prices and the new ones into one table's columns and
   * rows, for a price change notice: every size and rental length that has a
   * price either now or after the change. Sizes are in the new prices' order,
   * then any that only have a price today, with the default prices last.
   *
   * @param current what's printed now, with today's prices
   * @param after what will be printed once the new prices start
   * @return the new prices' wording, with the combined columns and rows; a
   *     column's prices are the new ones, or today's if it has no new ones
   */
  private static Content combined(Content current, Content after) {
    var columns = new ArrayList<Column>();
    Column defaults = null;
    var both = new ArrayList<>(after.columns);
    for (var column : current.columns) {
      if (find(after, column.size) == null) {
        both.add(column);
      }
    }
    for (var column : both) {
      if (column.size.isEmpty()) {
        defaults = column;
      } else {
        columns.add(column);
      }
    }
    if (defaults != null) {
      // Headed as on the price sheet: "Price" alone, "Other sizes" beside sizes.
      columns.add(new Column(PriceRepository.DEFAULT_SIZE, columns.isEmpty() ? "Price" : "Other sizes", "",
          defaults.prices));
    }

    var lengths = new TreeSet<Integer>(current.lengths);
    lengths.addAll(after.lengths);
    return new Content(after.shopName, after.shopDetails, after.intro, after.note, after.reminderMessage,
        after.forwardingReminderMessage, after.priceChangeMessage, new ArrayList<>(lengths), columns);
  }

  /**
   * Returns the column of prices for a size, matching it exactly rather than
   * falling back to the default prices.
   *
   * @param content the prices to look in
   * @param size the size, or {@link PriceRepository#DEFAULT_SIZE}
   * @return the column, or {@code null} if the size has no prices
   */
  private static Column find(Content content, String size) {
    for (var column : content.columns) {
      if (column.size.equalsIgnoreCase(size)) {
        return column;
      }
    }
    return null;
  }

  /**
   * Returns the price of a size for a rental length.
   *
   * @param content the prices to look in
   * @param column the column for the size, from any of the tables
   * @param months the rental length
   * @return the price in cents, or {@code null} if there's none
   */
  private static Long priceOf(Content content, Column column, int months) {
    var found = find(content, column.size);
    return found == null ? null : found.prices.get(months);
  }

  /**
   * The shop's name, address, and phone, at the top of each page.
   *
   * @param content what to print
   * @return the shop's details
   */
  private static Node shop(Content content) {
    var name = new Label(content.shopName);
    name.setId("sheetShopName");
    name.setStyle("-fx-font-size: 26px; -fx-font-weight: bold;");
    name.setWrapText(true);

    var details = new Label(content.shopDetails.strip());
    details.setId("sheetShopDetails");
    details.setStyle("-fx-font-weight: bold;");
    details.setWrapText(true);
    return new VBox(4, name, details);
  }

  /**
   * Makes a heading above a table of prices.
   *
   * @param text the heading
   * @return the heading's label
   */
  private static Label heading(String text) {
    var label = new Label(text);
    label.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
    return label;
  }

  /**
   * Formats a date in full, such as October 5, 2026.
   *
   * @param date the date
   * @return the formatted date
   */
  private static String longDate(LocalDate date) {
    return date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG));
  }

  /**
   * Adds the text below the prices and the date printed in small type at the
   * bottom.
   *
   * @param body the page's contents, to add to
   * @param content what to print
   * @param dateText the line in small type, such as "Printed October 5, 2026"
   */
  private static void addNoteAndDate(VBox body, Content content, String dateText) {
    if (!content.note.isBlank()) {
      var note = new Label(content.note.strip());
      note.setId("sheetNote");
      note.setStyle("-fx-font-size: 15px;");
      note.setWrapText(true);
      body.getChildren().add(note);
    }

    var asOf = new Label(dateText);
    asOf.setId("sheetDate");
    asOf.setStyle("-fx-font-size: 10px; -fx-text-fill: #555555;");
    body.getChildren().add(asOf);
  }

  /**
   * Puts the page's contents on the page, at a fixed width and text size.
   *
   * @param marked the page, which draws the circles
   * @param body the page's contents
   * @return the page
   */
  private static Region finish(Marked marked, VBox body) {
    // Fixed sizes, so the page looks the same whatever the app's text size.
    body.setStyle("-fx-font-size: 13px; -fx-text-fill: black;");
    body.setPadding(new Insets(4));
    body.setPrefWidth(PAGE_WIDTH);
    body.setMinWidth(PAGE_WIDTH);
    body.setMaxWidth(PAGE_WIDTH);
    marked.getChildren().add(0, body);
    marked.setStyle("-fx-background-color: white;");
    return marked;
  }

  /**
   * Builds the box at the top of a renewal reminder: which box it's for, when
   * its rental ends (circled), and the reminder's message.
   *
   * @param marked the page, which draws the circles
   * @param content what to print
   * @param mailbox the box the reminder is for
   * @param today the date the reminder is printed, to say whether the rental
   *     has ended
   * @return the reminder's box
   */
  private static Node reminder(Marked marked, Content content, Mailbox mailbox, LocalDate today) {
    var forwarding = mailbox.isForwardingOnly();
    var title = new Label(forwarding ? "Mail Forwarding Renewal Reminder" : "Mailbox Renewal Reminder");
    title.setId("reminderTitle");
    title.setStyle("-fx-font-size: 18px; -fx-font-weight: bold;");

    var holder = mailbox.getHolderName();
    var box = new Label("Box " + mailbox.getBoxNumber().trim() + (holder.isEmpty() ? "" : " – " + holder));
    box.setId("reminderBox");
    box.setStyle("-fx-font-size: 15px;");

    var card = new VBox(6, title, box);
    var endDate = mailbox.getEndDate();
    if (endDate != null) {
      var date = new Label(endDate.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)));
      date.setId("reminderEndDate");
      date.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
      date.setMinWidth(Region.USE_PREF_SIZE);
      var before = new Label(endDate.isBefore(today) ? "Your rental ended on" : "Your rental ends on");
      before.setStyle("-fx-font-size: 15px;");
      before.setMinWidth(Region.USE_PREF_SIZE);
      // Room between the words and the circle around the date.
      var line = new HBox(14, before, date);
      line.setAlignment(Pos.BASELINE_LEFT);
      // Room for the circle around the date.
      line.setPadding(new Insets(4, 0, 4, 0));
      card.getChildren().add(line);
      marked.circle("endDateCircle", 7, 3, date);
    }

    var text = forwarding ? content.forwardingReminderMessage : content.reminderMessage;
    if (!text.isBlank()) {
      var message = new Label(text.strip());
      message.setId("reminderMessage");
      message.setWrapText(true);
      card.getChildren().add(message);
    }

    card.setPadding(new Insets(12));
    card.setStyle("-fx-border-color: black; -fx-border-width: 1.5; -fx-border-radius: 6;");
    return card;
  }

  /**
   * Lays out the text above the prices, showing lines that start with "-" as
   * bullet points.
   *
   * @param text the text, with lines starting with "-" for bullet points
   * @return the laid-out text
   */
  private static Node intro(String text) {
    var lines = new VBox(3);
    lines.setId("sheetIntro");
    for (var line : text.strip().split("\\R")) {
      var trimmed = line.strip();
      if (trimmed.isEmpty()) {
        var gap = new Region();
        gap.setMinHeight(6);
        lines.getChildren().add(gap);
      } else if (trimmed.startsWith("-") || trimmed.startsWith("•")) {
        var bullet = new Label("•");
        bullet.setMinWidth(14);
        var item = new Label(trimmed.substring(1).strip());
        item.setWrapText(true);
        var row = new HBox(bullet, item);
        row.setPadding(new Insets(0, 0, 0, 20));
        lines.getChildren().add(row);
      } else {
        var label = new Label(trimmed);
        label.setWrapText(true);
        lines.getChildren().add(label);
      }
    }
    lines.setStyle("-fx-font-size: 15px;");
    return lines;
  }

  /**
   * Builds a table of prices.
   *
   * @param marked the page, which draws the circle
   * @param content the columns and rental lengths to show
   * @param circled the column to circle, or {@code null} for none
   * @param idPrefix starts the ids of the table's parts, such as "sheet"
   * @param circleId the circle's id
   * @param compact whether to make room for two prices on one line in each
   *     cell, as on a price change notice: the rental lengths' column is only
   *     as wide as its labels, and the cells have less room on their sides
   * @param price makes what's shown in the cell for a column and rental
   *     length in months
   * @return the table
   */
  private static Node table(Marked marked, Content content, Column circled, String idPrefix, String circleId,
      boolean compact, BiFunction<Column, Integer, Node> price) {
    var grid = new GridPane();
    grid.setId(idPrefix + "Prices");
    grid.setStyle("-fx-border-color: black; -fx-border-width: 0 1 1 0;");
    var lengthsColumn = new ColumnConstraints(compact ? Region.USE_COMPUTED_SIZE : 110);
    lengthsColumn.setHgrow(Priority.NEVER);
    grid.getColumnConstraints().add(lengthsColumn);
    for (var i = 0; i < content.columns.size(); i++) {
      var constraints = new ColumnConstraints();
      // Every column starts from nothing and gets an equal share of the
      // width, so all the price boxes are the same size.
      constraints.setMinWidth(0);
      constraints.setPrefWidth(0);
      constraints.setHgrow(Priority.ALWAYS);
      constraints.setHalignment(HPos.CENTER);
      grid.getColumnConstraints().add(constraints);
    }
    // Room on either side for a circle around the first or last column.
    grid.setPrefWidth(PAGE_WIDTH - 24);
    grid.setMaxWidth(PAGE_WIDTH - 24);

    var sides = compact ? COMPACT_SIDES : 10;
    grid.add(cell(new Label(""), Pos.CENTER_LEFT, sides), 0, 0);
    for (var col = 0; col < content.columns.size(); col++) {
      var column = content.columns.get(col);
      var heading = new Label(column.heading);
      heading.setStyle("-fx-font-weight: bold; -fx-font-size: 15px;");
      var header = new VBox(2, heading);
      header.setAlignment(Pos.CENTER);
      if (!column.description.isBlank()) {
        // Smaller than the body text so it fits on one line in a narrow
        // column. A long one still wraps, and is never shortened to "…".
        var measures = new Label(column.description);
        measures.setStyle("-fx-font-size: 11px;");
        measures.setWrapText(true);
        measures.setMinHeight(Region.USE_PREF_SIZE);
        header.getChildren().add(measures);
      }
      var headerCell = cell(header, Pos.CENTER, sides);
      headerCell.setId(idPrefix + "Header-" + col);
      grid.add(headerCell, col + 1, 0);
    }

    for (var row = 0; row < content.lengths.size(); row++) {
      var months = content.lengths.get(row);
      var length = new Label(RentalLengths.label(months));
      length.setStyle("-fx-font-weight: bold; -fx-font-size: 15px;");
      grid.add(cell(length, Pos.CENTER_LEFT, sides), 0, row + 1);
      for (var col = 0; col < content.columns.size(); col++) {
        var priceCell = cell(price.apply(content.columns.get(col), months), Pos.CENTER, sides);
        priceCell.setId(idPrefix + "Price-" + months + "-" + col);
        grid.add(priceCell, col + 1, row + 1);
      }
    }

    if (circled != null) {
      var col = content.columns.indexOf(circled);
      var cells = new ArrayList<Node>();
      for (var node : grid.getChildren()) {
        var index = GridPane.getColumnIndex(node);
        if (index != null && index == col + 1) {
          cells.add(node);
        }
      }
      marked.circle(circleId, 6, 6, cells.toArray(new Node[0]));
    }

    var holder = new HBox(grid);
    holder.setAlignment(Pos.CENTER);
    // Room above and below for the circle.
    holder.setPadding(new Insets(6, 0, 6, 0));
    return holder;
  }

  /**
   * Shows a price in a cell of the table.
   *
   * @param cents the price in cents, or {@code null} for a dash
   * @param size the text size, in points
   * @return the price's label
   */
  private static Label price(Long cents, double size) {
    var label = new Label(cents == null ? "—" : Money.format(cents));
    label.setStyle("-fx-font-size: " + size + "px;");
    return label;
  }

  /**
   * Shows how a price changes in a cell of a price change notice: both
   * prices with an arrow between them, or just one if it isn't changing.
   * A price that's only new says NEW under it, and one with no new price says
   * NO LONGER OFFERED.
   *
   * @param before today's price in cents, or {@code null} if there's none
   * @param after the new price in cents, or {@code null} if there's none
   * @param size the prices' text size, in points, from {@link #changeSize}
   * @return what's shown in the cell
   */
  private static Node change(Long before, Long after, double size) {
    if (before == null && after == null || before != null && before.equals(after)) {
      return price(after, size);
    }
    if (before == null || after == null) {
      var shown = price(before == null ? after : before, size);
      var tag = new Label(before == null ? "NEW" : "NO LONGER OFFERED");
      tag.setStyle("-fx-font-size: 11px; -fx-font-weight: bold;");
      tag.setWrapText(true);
      tag.setMinHeight(Region.USE_PREF_SIZE);
      var both = new VBox(2, shown, tag);
      both.setAlignment(Pos.CENTER);
      return both;
    }
    var label = price(before, size);
    label.setText(arrow(before, after));
    // Only wraps after the arrow if changeSize got it wrong.
    label.setWrapText(true);
    label.setTextAlignment(TextAlignment.CENTER);
    label.setMinHeight(Region.USE_PREF_SIZE);
    return label;
  }

  /**
   * Writes a price that's changing, such as "$105.00 → $120.00".
   *
   * @param before today's price in cents
   * @param after the new price in cents
   * @return the text
   */
  private static String arrow(long before, long after) {
    return Money.format(before) + " → " + Money.format(after);
  }

  /**
   * Works out how big the prices on a price change notice can be, so that
   * every changing price fits on one line. Fonts differ from one computer to
   * the next, so this measures the text in the font this one has, rather
   * than counting on a size that fit somewhere else.
   *
   * @param both the notice's table, from {@link #combined}
   * @param current what's printed now, with today's prices
   * @param after what will be printed once the new prices start
   * @return {@link #CHANGE_SIZE}, or smaller if the widest change wouldn't fit
   */
  private static double changeSize(Content both, Content current, Content after) {
    if (both.columns.isEmpty()) {
      return CHANGE_SIZE;
    }
    var widest = 0.0;
    var lengths = 0.0;
    for (var months : both.lengths) {
      lengths = Math.max(lengths, textWidth(RentalLengths.label(months), 15, FontWeight.BOLD));
      for (var column : both.columns) {
        var before = priceOf(current, column, months);
        var now = priceOf(after, column, months);
        if (before != null && now != null && !before.equals(now)) {
          widest = Math.max(widest, textWidth(arrow(before, now), CHANGE_SIZE, FontWeight.NORMAL));
        }
      }
    }
    // The table's width less the rental lengths' column, shared equally, less
    // each cell's sides and border, and 2 points to spare for rounding.
    var room = (PAGE_WIDTH - 24 - lengths - 2 * COMPACT_SIDES - 1) / both.columns.size()
        - 2 * COMPACT_SIDES - 1 - 2;
    if (widest <= room) {
      return CHANGE_SIZE;
    }
    // Text gets narrower in step with its size; rounded down to a quarter point.
    return Math.floor(CHANGE_SIZE * room / widest * 4) / 4;
  }

  /**
   * Measures how wide some text is in the page's font on this computer.
   *
   * @param text the text
   * @param size the text size, in points
   * @param weight bold or normal
   * @return the width, in points
   */
  private static double textWidth(String text, double size, FontWeight weight) {
    var measured = new Text(text);
    measured.setFont(Font.font(Font.getDefault().getFamily(), weight, size));
    return measured.getLayoutBounds().getWidth();
  }

  /**
   * Makes a cell of the table of prices, with borders on its top and left.
   *
   * @param content what's in the cell
   * @param alignment where in the cell it goes
   * @param sides how much room is left on its left and right, in points
   * @return the cell
   */
  private static StackPane cell(Node content, Pos alignment, double sides) {
    var cell = new StackPane(content);
    StackPane.setAlignment(content, alignment);
    cell.setPadding(new Insets(8, sides, 8, sides));
    cell.setStyle("-fx-border-color: black; -fx-border-width: 1 0 0 1;");
    cell.setMaxWidth(Double.MAX_VALUE);
    cell.setMaxHeight(Double.MAX_VALUE);
    return cell;
  }

  /**
   * Returns a size's prices for the given rental lengths.
   *
   * @param size the size, or {@link PriceRepository#DEFAULT_SIZE}
   * @param lengths the rental lengths
   * @param saved all the prices, keyed by {@link PriceRepository#key(String,
   *     int)}
   * @return the price in cents for each length that has one, shortest first
   */
  private static Map<Integer, Long> pricesFor(String size, List<Integer> lengths, Map<String, Long> saved) {
    var prices = new LinkedHashMap<Integer, Long>();
    for (var months : lengths) {
      var price = saved.get(PriceRepository.key(size, months));
      if (price != null) {
        prices.put(months, price);
      }
    }
    return prices;
  }

  /**
   * A page with hand-drawn-looking circles around some of its parts, drawn
   * on top once the page is laid out.
   */
  static final class Marked extends StackPane {

    /** The parts each circle goes around. */
    private final List<Node[]> targets = new ArrayList<>();

    /** The circles, in the order they were added. */
    private final List<Rectangle> circles = new ArrayList<>();

    /** How far each circle stands off its parts, across and down. */
    private final List<double[]> paddings = new ArrayList<>();

    /** Makes an empty page. */
    Marked() {
      setAlignment(Pos.TOP_LEFT);
    }

    /**
     * Circles the area covering the given parts of the page.
     *
     * @param id the circle's id
     * @param padX how far the circle stands off the parts on the left and right
     * @param padY how far it stands off them above and below
     * @param parts the parts to circle
     */
    void circle(String id, double padX, double padY, Node... parts) {
      var circle = new Rectangle();
      circle.setId(id);
      circle.setManaged(false);
      circle.setFill(null);
      circle.setStroke(INK);
      circle.setStrokeWidth(2.5);
      circle.setMouseTransparent(true);
      targets.add(parts);
      circles.add(circle);
      paddings.add(new double[] { padX, padY });
      getChildren().add(circle);
    }

    @Override
    protected void layoutChildren() {
      super.layoutChildren();
      // Position everything on the page now, rather than after this, so the
      // circles go where the parts they surround end up.
      for (var child : getChildren()) {
        if (child instanceof Parent) {
          ((Parent) child).layout();
        }
      }
      for (var i = 0; i < circles.size(); i++) {
        var area = areaOf(targets.get(i));
        var circle = circles.get(i);
        var pad = paddings.get(i);
        if (area == null) {
          circle.setVisible(false);
          continue;
        }
        var width = area.getWidth() + 2 * pad[0];
        var height = area.getHeight() + 2 * pad[1];
        var round = Math.min(width, height);
        circle.setVisible(true);
        circle.setX(area.getMinX() - pad[0]);
        circle.setY(area.getMinY() - pad[1]);
        circle.setWidth(width);
        circle.setHeight(height);
        // Corners no rounder than half the width, so a circle around a
        // column doesn't cut into the text in its bottom cell.
        circle.setArcWidth(Math.min(round, width * 0.5));
        circle.setArcHeight(Math.min(round, height * 0.6));
      }
    }

    /**
     * Returns the area covering the parts, in this page's coordinates.
     *
     * @param parts the parts
     * @return the area, or {@code null} if none of them are on this page
     */
    private BoundingBox areaOf(Node[] parts) {
      double minX = Double.MAX_VALUE;
      double minY = Double.MAX_VALUE;
      double maxX = -Double.MAX_VALUE;
      double maxY = -Double.MAX_VALUE;
      for (var part : parts) {
        var bounds = boundsHere(part);
        if (bounds == null) {
          continue;
        }
        minX = Math.min(minX, bounds.getMinX());
        minY = Math.min(minY, bounds.getMinY());
        maxX = Math.max(maxX, bounds.getMaxX());
        maxY = Math.max(maxY, bounds.getMaxY());
      }
      return minX > maxX ? null : new BoundingBox(minX, minY, maxX - minX, maxY - minY);
    }

    /**
     * Returns where a part is, in this page's coordinates.
     *
     * @param node the part
     * @return its bounds, or {@code null} if it isn't on this page
     */
    private Bounds boundsHere(Node node) {
      Bounds bounds = node.getBoundsInLocal();
      var current = node;
      while (current != this) {
        if (current == null) {
          return null;
        }
        bounds = current.localToParent(bounds);
        current = current.getParent();
      }
      return bounds;
    }

  }

  /** Not used: the price sheet is built with static methods. */
  private PriceSheet() {
  }

}
