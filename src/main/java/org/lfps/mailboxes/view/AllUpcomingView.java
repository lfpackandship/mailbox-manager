package org.lfps.mailboxes.view;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import javafx.collections.FXCollections;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

import org.lfps.mailboxes.data.LabelRepository;
import org.lfps.mailboxes.data.MailboxRepository;
import org.lfps.mailboxes.model.Mailbox;
import org.lfps.mailboxes.util.Errors;

/**
 * A separate window, All Upcoming Renewals, opened with Show All Upcoming on
 * Renewals, listing every open box that isn't past due however far off its
 * end date is, soonest first. It has the same search as Manage Boxes, buttons
 * to view, edit, or renew a box, and ones to print or save the list. Only one
 * is open at a time; opening it again replaces it.
 */
final class AllUpcomingView {

  /** The open window, or {@code null} if none is open. */
  private static Stage window;

  /**
   * Opens the window on top of the main window, replacing it if it's already
   * open, and loads the boxes fresh.
   *
   * @param owner the main window
   * @param onChanged called after a box is edited or renewed from here, to
   *     refresh Renewals
   */
  static void show(Stage owner, Runnable onChanged) {
    close();

    var today = LocalDate.now();
    var statusLabel = new Label();
    statusLabel.setId("allUpcomingStatus");
    statusLabel.setWrapText(true);

    var allMailboxes = FXCollections.<Mailbox>observableArrayList();
    // Each box's forwarding label numbers, so a search for one finds its box,
    // as on Manage Boxes.
    Map<Integer, List<String>> labelNumbers = new HashMap<>();
    try {
      allMailboxes.setAll(RenewalsView.notPastDue(new MailboxRepository().findOpen(), today));
      for (var label : new LabelRepository().findAll()) {
        labelNumbers.computeIfAbsent(label.getMailboxId(), id -> new ArrayList<>()).add(label.getNumber());
      }
    } catch (SQLException e) {
      statusLabel.setStyle("-fx-text-fill: red;");
      statusLabel.setText("Couldn't load mailboxes." + Errors.detail(e));
    }

    var table = RenewalsView.buildTable(today);
    table.setId("allUpcomingTable");
    // Roomier than the tables on Renewals, which share the screen.
    table.setStyle("-fx-pref-height: 24em; -fx-pref-width: 50em;");
    var mailboxes = new FilteredList<>(allMailboxes);
    // A filtered list can't be reordered, so sort a view of it instead;
    // otherwise clicking a column header wouldn't sort.
    var sorted = new SortedList<>(mailboxes);
    sorted.comparatorProperty().bind(table.comparatorProperty());
    table.setItems(sorted);

    var searchField = new TextField();
    searchField.setId("allUpcomingSearchField");
    searchField.setPromptText("Search by name, business, box, phone, email, forwarding address, notes, "
        + "or label number");
    searchField.textProperty().addListener((obs, oldQuery, query) -> mailboxes.setPredicate(
        m -> ManageBoxesView.matches(m, query, labelNumbers.getOrDefault(m.getId(), List.of()))));

    var stage = new Stage();

    // Details, editing, and renewals open on the main window, so this one
    // closes first and Renewals behind it is refreshed afterwards.
    Consumer<Mailbox> edit = mailbox -> {
      stage.close();
      EditBoxView.show(owner, mailbox, onChanged);
    };
    Consumer<Mailbox> renew = mailbox -> {
      stage.close();
      RenewBoxView.show(owner, mailbox, onChanged);
    };
    Consumer<Mailbox> view = mailbox -> {
      stage.close();
      BoxDetailsView.show(owner, mailbox, () -> EditBoxView.show(owner, mailbox, onChanged), onChanged);
    };
    BoxDetailsView.openOnDoubleClickOrEnter(table, view);
    var selection = table.getSelectionModel().selectedItemProperty();

    var viewBtn = new Button("View");
    viewBtn.setId("allUpcomingViewButton");
    viewBtn.disableProperty().bind(selection.isNull());
    viewBtn.setOnAction(e -> view.accept(selection.get()));

    var editBtn = new Button("Edit");
    editBtn.setId("allUpcomingEditButton");
    editBtn.disableProperty().bind(selection.isNull());
    editBtn.setOnAction(e -> edit.accept(selection.get()));

    var renewBtn = new Button("Renew…");
    renewBtn.setId("allUpcomingRenewButton");
    renewBtn.disableProperty().bind(selection.isNull());
    renewBtn.setOnAction(e -> renew.accept(selection.get()));

    var printBtn = new Button("Print List…");
    printBtn.setId("allUpcomingPrintButton");
    printBtn.setOnAction(e -> TableOutput.print(listTitle(searchField.getText()),
        List.of(new TableOutput.Section(null, table)), statusLabel));

    var spreadsheetBtn = new Button("Save as Spreadsheet…");
    spreadsheetBtn.setId("allUpcomingSpreadsheetButton");
    spreadsheetBtn.setOnAction(e -> TableOutput.run(statusLabel, () -> TableOutput.saveSpreadsheet(stage,
        "upcoming-renewals-" + today + ".csv", List.of(table))));

    var closeBtn = new Button("Close");
    closeBtn.setId("allUpcomingCloseButton");
    closeBtn.setCancelButton(true);
    closeBtn.setOnAction(e -> stage.close());

    var spacer = new Region();
    HBox.setHgrow(spacer, Priority.ALWAYS);

    var content = new VBox(10,
        searchField,
        table,
        new HBox(10, viewBtn, editBtn, renewBtn, spacer, printBtn, spreadsheetBtn, closeBtn),
        statusLabel);
    content.setPadding(new Insets(20));
    AppWindow.applyTextSize(content);

    stage.initOwner(owner);
    stage.setTitle("All Upcoming Renewals");
    stage.setScene(new Scene(content));
    stage.setOnHidden(e -> {
      if (window == stage) {
        window = null;
      }
    });
    window = stage;
    AppWindow.showWithinScreen(stage);
    // Start in the search box, ready to type.
    searchField.requestFocus();
  }

  /**
   * Returns the title of the printed list, such as "All upcoming renewals
   * matching “smith”".
   *
   * @param query the search, or {@code null}
   * @return the title
   */
  static String listTitle(String query) {
    return "All upcoming renewals" + (query == null || query.isBlank() ? "" : " matching “" + query.trim() + "”");
  }

  /**
   * Closes the window if it's open.
   */
  static void close() {
    if (window != null) {
      window.close();
    }
  }

  /** Not used: the window is built with static methods. */
  private AllUpcomingView() {
  }

}
