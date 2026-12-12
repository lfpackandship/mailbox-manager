package org.lfps.mailboxes.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

import javafx.scene.control.Button;
import javafx.scene.control.DatePicker;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import javafx.stage.Window;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.lfps.mailboxes.data.Database;
import org.lfps.mailboxes.data.MailboxRepository;
import org.lfps.mailboxes.data.TestSandbox;
import org.lfps.mailboxes.model.Mailbox;

/**
 * UI tests for the All Upcoming Renewals window, opened with Show All
 * Upcoming on Renewals: which boxes it lists, its search, and renewing from
 * it.
 */
class AllUpcomingViewTest {

  private Stage mainWindow;

  @BeforeAll
  static void startJavaFx() {
    FxTestSupport.start();
  }

  @BeforeEach
  void showRenewals() throws SQLException {
    TestSandbox.require();
    Database.prepareDataDir();
    Database.initSchema();
    try (var conn = Database.connect(); var stmt = conn.createStatement()) {
      stmt.execute("DELETE FROM settings");
      stmt.execute("DELETE FROM business_names");
      stmt.execute("DELETE FROM forwarding_addresses");
      stmt.execute("DELETE FROM rental_periods");
      stmt.execute("DELETE FROM box_inventory");
      stmt.execute("DELETE FROM mailboxes");
    }
    var mailboxes = new MailboxRepository();
    mailboxes.insert(box("101", "Overdue", LocalDate.now().minusDays(2)));
    mailboxes.insert(box("102", "Soon", LocalDate.now().plusDays(5)));
    mailboxes.insert(box("103", "Later", LocalDate.now().plusDays(200)));
    mailboxes.insert(box("104", "Undated", null));

    mainWindow = FxTestSupport.call(() -> {
      var stage = new Stage();
      RenewalsView.show(stage);
      return stage;
    });
  }

  @AfterEach
  void closeAllWindows() {
    FxTestSupport.run(() -> {
      for (var window : List.copyOf(Window.getWindows())) {
        window.hide();
      }
    });
  }

  @Test
  void listsEveryBoxThatIsntPastDueSoonestFirst() {
    var window = openWindow();

    assertEquals("All Upcoming Renewals", FxTestSupport.call(window::getTitle));
    assertEquals(List.of("102", "103"), FxTestSupport.call(() -> boxNumbers(window)));
  }

  @Test
  void searchNarrowsTheList() {
    var window = openWindow();

    FxTestSupport.run(() -> ((TextField) window.getScene().lookup("#allUpcomingSearchField")).setText("later"));

    assertEquals(List.of("103"), FxTestSupport.call(() -> boxNumbers(window)));
  }

  @Test
  void renewIsDisabledUntilABoxIsSelected() {
    var window = openWindow();
    var renew = FxTestSupport.call(() -> (Button) window.getScene().lookup("#allUpcomingRenewButton"));

    assertTrue(FxTestSupport.call(renew::isDisabled));
    FxTestSupport.run(() -> table(window).getSelectionModel().select(0));
    assertFalse(FxTestSupport.call(renew::isDisabled));
  }

  @Test
  void renewingABoxClosesTheWindowAndRefreshesRenewals() {
    var window = openWindow();
    FxTestSupport.run(() -> {
      table(window).getSelectionModel().select(0);
      ((Button) window.getScene().lookup("#allUpcomingRenewButton")).fire();
    });
    assertNull(allUpcomingWindow());

    var renew = FxTestSupport.call(() -> Window.getWindows().stream()
        .filter(w -> w instanceof Stage && w.getScene() != null && w.getScene().lookup("#renewSaveButton") != null)
        .map(w -> (Stage) w)
        .findFirst()
        .orElseThrow());
    FxTestSupport.run(() -> {
      ((DatePicker) renew.getScene().lookup("#renewEndField")).setValue(LocalDate.now().plusYears(1));
      ((Button) renew.getScene().lookup("#renewSaveButton")).fire();
    });

    @SuppressWarnings("unchecked")
    var upcoming = FxTestSupport.call(() -> List.copyOf(
        ((TableView<Mailbox>) mainWindow.getScene().getRoot().lookup("#upcomingTable")).getItems()));
    assertEquals(List.of(), upcoming);
  }

  @Test
  void printedListIsTitledWithTheSearch() {
    assertEquals("All upcoming renewals", AllUpcomingView.listTitle(""));
    assertEquals("All upcoming renewals matching “smith”", AllUpcomingView.listTitle(" smith "));
  }

  /** Makes a box with the given holder and end date. */
  private static Mailbox box(String boxNumber, String lastName, LocalDate endDate) {
    return new Mailbox(0, "Ada", lastName, null, boxNumber, null, "(555) 123-4567", null, null, endDate, null);
  }

  /** Clicks Show All Upcoming on Renewals and returns the window it opens. */
  private Stage openWindow() {
    FxTestSupport.run(() -> ((Button) mainWindow.getScene().getRoot().lookup("#showAllUpcomingButton")).fire());
    var window = allUpcomingWindow();
    assertNotNull(window);
    return window;
  }

  /** Returns the window's table. */
  @SuppressWarnings("unchecked")
  private static TableView<Mailbox> table(Stage window) {
    return (TableView<Mailbox>) window.getScene().lookup("#allUpcomingTable");
  }

  /** Returns the numbers of the boxes the window lists, in order. */
  private static List<String> boxNumbers(Stage window) {
    return table(window).getItems().stream().map(Mailbox::getBoxNumber).collect(Collectors.toList());
  }

  /**
   * Returns the open All Upcoming Renewals window, or {@code null} if there
   * isn't one.
   */
  private static Stage allUpcomingWindow() {
    return FxTestSupport.call(() -> Window.getWindows().stream()
        .filter(w -> w instanceof Stage && w.isShowing() && w.getScene() != null
            && w.getScene().lookup("#allUpcomingTable") != null)
        .map(w -> (Stage) w)
        .findFirst()
        .orElse(null));
  }

}
