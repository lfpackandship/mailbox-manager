package org.lfps.mailboxes.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.lfps.mailboxes.model.Mailbox;
import org.lfps.mailboxes.model.RentalPeriod;

/**
 * Tests for where the database is kept, the daily backups, and upgrading
 * databases made by older versions.
 */
class DatabaseTest {

  private static final Path BACKUP_DIR = Database.dataDir().resolve("backups");

  @BeforeEach
  void freshDataDir() throws IOException {
    TestSandbox.require();
    deleteRecursively(Database.dataDir());
    Files.deleteIfExists(Paths.get("mailboxes.db"));
  }

  @AfterEach
  void removeDataDir() throws IOException {
    // Some tests leave a fake or broken database behind; don't let later
    // test classes open it.
    deleteRecursively(Database.dataDir());
    Files.deleteIfExists(Paths.get("mailboxes.db"));
  }

  @Test
  void dataDirIsUnderUserHome() {
    assertTrue(Database.dataDir().startsWith(Paths.get(System.getProperty("user.home"))));
  }

  @Test
  void dataDirIsMadePrivateEvenIfAnOlderVersionMadeItReadableByAll() throws IOException {
    Files.createDirectories(Database.dataDir());
    org.junit.jupiter.api.Assumptions.assumeTrue(
        Files.getFileAttributeView(Database.dataDir(), java.nio.file.attribute.PosixFileAttributeView.class) != null,
        "Only Unix-style file systems have these permissions");
    Files.setPosixFilePermissions(Database.dataDir(),
        java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));

    Database.prepareDataDir();

    assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(
        Files.getPosixFilePermissions(Database.dataDir())));
  }

  @Test
  void movesLegacyDatabaseFromWorkingDirectory() throws IOException {
    var legacy = Paths.get("mailboxes.db");
    Files.writeString(legacy, "legacy");

    Database.prepareDataDir();

    assertFalse(Files.exists(legacy));
    assertEquals("legacy", Files.readString(Database.dataDir().resolve("mailboxes.db")));
  }

  @Test
  void doesNotOverwriteExistingDatabaseWithLegacyOne() throws IOException {
    Files.createDirectories(Database.dataDir());
    Files.writeString(Database.dataDir().resolve("mailboxes.db"), "current");
    Files.writeString(Paths.get("mailboxes.db"), "legacy");

    Database.prepareDataDir();

    assertEquals("current", Files.readString(Database.dataDir().resolve("mailboxes.db")));
    assertTrue(Files.exists(Paths.get("mailboxes.db")));
  }

  @Test
  void writesOneBackupPerDay() throws IOException {
    Database.prepareDataDir();
    Database.initSchema();

    Database.backupDaily();
    Database.backupDaily();

    assertEquals(1, listBackups().size());
    assertTrue(Files.size(BACKUP_DIR.resolve("mailboxes-" + LocalDate.now() + ".db")) > 0);
  }

  @Test
  void keepsNewestThirtyBackupsAndIgnoresOtherFiles() throws IOException {
    Database.prepareDataDir();
    Database.initSchema();
    Files.createDirectories(BACKUP_DIR);
    for (var day = 1; day <= 35; day++) {
      Files.createFile(BACKUP_DIR.resolve(String.format("mailboxes-2020-01-%02d.db", day)));
    }
    Files.createFile(BACKUP_DIR.resolve("notes.txt"));

    Database.backupDaily();

    var backups = listBackups();
    assertEquals(30, backups.size());
    assertTrue(backups.contains("mailboxes-" + LocalDate.now() + ".db"));
    assertFalse(backups.contains("mailboxes-2020-01-06.db"));
    assertTrue(backups.contains("mailboxes-2020-01-07.db"));
    assertTrue(Files.exists(BACKUP_DIR.resolve("notes.txt")));
  }

  @Test
  void keepsNumberOfBackupsFromSettings() throws IOException, SQLException {
    Database.prepareDataDir();
    Database.initSchema();
    new SettingsRepository().put(Setting.BACKUPS_TO_KEEP, "5");
    Files.createDirectories(BACKUP_DIR);
    for (var day = 1; day <= 10; day++) {
      Files.createFile(BACKUP_DIR.resolve(String.format("mailboxes-2020-01-%02d.db", day)));
    }

    Database.backupDaily();

    var backups = listBackups();
    assertEquals(5, backups.size());
    assertTrue(backups.contains("mailboxes-" + LocalDate.now() + ".db"));
    assertTrue(backups.contains("mailboxes-2020-01-07.db"));
    assertFalse(backups.contains("mailboxes-2020-01-06.db"));
  }

  @Test
  void replacesLeftoverFromEarlierFailedBackup() throws IOException {
    Database.prepareDataDir();
    Database.initSchema();
    Files.createDirectories(BACKUP_DIR);
    var partial = BACKUP_DIR.resolve("mailboxes-" + LocalDate.now() + ".db.partial");
    Files.writeString(partial, "half-written");

    Database.backupDaily();

    assertFalse(Files.exists(partial));
    assertTrue(Files.size(BACKUP_DIR.resolve("mailboxes-" + LocalDate.now() + ".db")) > 0);
  }

  @Test
  void failedBackupLeavesNothingThatLooksLikeTodaysBackup() throws IOException {
    Database.prepareDataDir();
    Files.writeString(Database.dataDir().resolve("mailboxes.db"), "this is not a SQLite database");

    assertThrows(RuntimeException.class, Database::backupDaily);

    try (Stream<Path> files = Files.list(BACKUP_DIR)) {
      assertEquals(java.util.List.of(), files.collect(Collectors.toList()));
    }
  }

  @Test
  void keepsTodaysBackupEvenIfSettingIsZero() throws IOException, SQLException {
    Database.prepareDataDir();
    Database.initSchema();
    new SettingsRepository().put(Setting.BACKUPS_TO_KEEP, "0");
    Files.createDirectories(BACKUP_DIR);
    Files.createFile(BACKUP_DIR.resolve("mailboxes-2020-01-01.db"));

    Database.backupDaily();

    assertEquals(java.util.List.of("mailboxes-" + LocalDate.now() + ".db"), listBackups());
  }

  @Test
  void upgradesDatabaseCreatedBeforeSettingsExisted() throws SQLException {
    Database.prepareDataDir();
    try (var conn = Database.connect(); var stmt = conn.createStatement()) {
      stmt.execute("CREATE TABLE mailboxes (id INTEGER PRIMARY KEY AUTOINCREMENT, "
          + "first_name TEXT NOT NULL, last_name TEXT NOT NULL, business_title TEXT, "
          + "box_number TEXT NOT NULL, box_name TEXT, phone TEXT NOT NULL, email TEXT, "
          + "end_date TEXT)");
    }

    Database.initSchema();
    var settings = new SettingsRepository();
    settings.put(Setting.RENEWAL_WINDOW_DAYS, "45");

    assertEquals(45, settings.getInt(Setting.RENEWAL_WINDOW_DAYS));
  }

  @Test
  void upgradesDatabaseCreatedBeforeNotesClosingAndRentalHistory() throws SQLException {
    Database.prepareDataDir();
    try (var conn = Database.connect(); var stmt = conn.createStatement()) {
      stmt.execute("CREATE TABLE mailboxes (id INTEGER PRIMARY KEY AUTOINCREMENT, "
          + "first_name TEXT NOT NULL, last_name TEXT NOT NULL, business_title TEXT, "
          + "box_number TEXT NOT NULL, box_name TEXT, phone TEXT NOT NULL, email TEXT, "
          + "end_date TEXT)");
      stmt.execute("INSERT INTO mailboxes (first_name, last_name, box_number, phone, end_date) "
          + "VALUES ('Ada', 'Lovelace', '7', '(555) 123-4567', '2026-12-01')");
    }

    Database.initSchema();

    var mailboxes = new MailboxRepository();
    var old = mailboxes.findAll().get(0);
    assertNull(old.getNotes());
    assertFalse(old.isClosed());
    mailboxes.setClosedDate(old.getId(), LocalDate.of(2026, 9, 1));
    new RentalHistoryRepository().renew(old.getId(), new RentalPeriod(0, 0,
        LocalDate.of(2026, 9, 1), LocalDate.of(2026, 12, 1), LocalDate.of(2027, 12, 1), 12000L, "Cash", null));
    new BoxInventoryRepository().add(java.util.List.of("7"), null);

    assertTrue(mailboxes.findAll().get(0).isClosed());
    assertEquals(LocalDate.of(2027, 12, 1), mailboxes.findAll().get(0).getEndDate());
  }

  @Test
  void upgradesDatabaseCreatedBeforeKeysAndSizeMeasurements() throws SQLException {
    Database.prepareDataDir();
    try (var conn = Database.connect(); var stmt = conn.createStatement()) {
      stmt.execute("CREATE TABLE mailboxes (id INTEGER PRIMARY KEY AUTOINCREMENT, "
          + "first_name TEXT NOT NULL, last_name TEXT NOT NULL, business_title TEXT, "
          + "box_number TEXT NOT NULL, box_name TEXT, phone TEXT NOT NULL, email TEXT, "
          + "end_date TEXT, notes TEXT, closed_date TEXT)");
      stmt.execute("INSERT INTO mailboxes (first_name, last_name, box_number, phone) "
          + "VALUES ('Ada', 'Lovelace', '7', '')");
    }

    Database.initSchema();

    var mailboxes = new MailboxRepository();
    var old = mailboxes.findAll().get(0);
    assertNull(old.getKeyCount());
    assertNull(old.getKeyDepositCents());
    mailboxes.update(new Mailbox(old.getId(), "Ada", "Lovelace", null, "7", null, "", null, null, null, null,
        null, null, 2, 2000L));
    assertEquals(2, mailboxes.findAll().get(0).getKeyCount());
    new PriceRepository().saveDescriptions(java.util.Map.of("Small", "3 x 5 x 14"));
    assertEquals("3 x 5 x 14", new PriceRepository().findDescriptions().get("small"));
  }

  @Test
  void forwardingStartsOutNotAllowedForSmallAndStaysAsChanged() throws SQLException {
    Database.prepareDataDir();
    Database.initSchema();
    var prices = new PriceRepository();
    assertEquals(java.util.Set.of("small"), prices.findSizesWithoutForwarding());

    prices.saveForwardingAllowed(java.util.Map.of("Small", true, "Large", false));
    Database.initSchema();

    assertEquals(java.util.Set.of("large"), prices.findSizesWithoutForwarding());
  }

  @Test
  void upgradesABoxInventoryFromBeforeOutOfService() throws SQLException {
    Database.prepareDataDir();
    try (var conn = Database.connect(); var stmt = conn.createStatement()) {
      stmt.execute("CREATE TABLE box_inventory (box_number TEXT PRIMARY KEY COLLATE NOCASE, size TEXT)");
      stmt.execute("INSERT INTO box_inventory (box_number, size) VALUES ('7', 'Small')");
    }

    Database.initSchema();

    var inventory = new BoxInventoryRepository();
    assertFalse(inventory.find("7").isOutOfService());
    inventory.setOutOfService(java.util.List.of("7"), "broken lock");
    assertEquals("broken lock", inventory.find("7").getOutOfServiceReason());
  }

  @Test
  void upgradedDatabaseLooksUpBoxDetailsAndPaymentsByIndex() throws SQLException {
    Database.prepareDataDir();
    // The tables as 1.10 made them, without indexes.
    try (var conn = Database.connect(); var stmt = conn.createStatement()) {
      stmt.execute("CREATE TABLE business_names (id INTEGER PRIMARY KEY AUTOINCREMENT, "
          + "mailbox_id INTEGER NOT NULL, name TEXT NOT NULL)");
      stmt.execute("CREATE TABLE forwarding_addresses (id INTEGER PRIMARY KEY AUTOINCREMENT, "
          + "mailbox_id INTEGER NOT NULL, street TEXT NOT NULL, unit TEXT, city TEXT NOT NULL, "
          + "state TEXT NOT NULL, zip TEXT NOT NULL, note TEXT, added_on TEXT)");
      stmt.execute("CREATE TABLE rental_periods (id INTEGER PRIMARY KEY AUTOINCREMENT, "
          + "mailbox_id INTEGER NOT NULL, recorded_on TEXT NOT NULL, start_date TEXT NOT NULL, "
          + "end_date TEXT NOT NULL, amount_cents INTEGER, payment_method TEXT, note TEXT)");
    }

    Database.initSchema();

    assertTrue(queryPlan("SELECT name FROM business_names WHERE mailbox_id = 1")
        .contains("business_names_mailbox"));
    assertTrue(queryPlan("SELECT street FROM forwarding_addresses WHERE mailbox_id = 1")
        .contains("forwarding_addresses_mailbox"));
    assertTrue(queryPlan("SELECT note FROM rental_periods WHERE mailbox_id = 1")
        .contains("rental_periods_mailbox"));
    assertTrue(queryPlan("SELECT note FROM rental_periods WHERE recorded_on BETWEEN '2026-01-01' AND '2026-12-31'")
        .contains("rental_periods_recorded_on"));
  }

  /**
   * Returns how SQLite would run a query, such as
   * "SEARCH business_names USING INDEX business_names_mailbox (mailbox_id=?)".
   *
   * @param sql the query
   * @return each step of SQLite's plan, one per line
   * @throws SQLException if the query can't be planned
   */
  private static String queryPlan(String sql) throws SQLException {
    var plan = new StringBuilder();
    try (var conn = Database.connect(); var stmt = conn.createStatement();
        var rs = stmt.executeQuery("EXPLAIN QUERY PLAN " + sql)) {
      while (rs.next()) {
        plan.append(rs.getString("detail")).append('\n');
      }
    }
    return plan.toString();
  }

  private static java.util.List<String> listBackups() throws IOException {
    try (Stream<Path> files = Files.list(BACKUP_DIR)) {
      return files.map(p -> p.getFileName().toString())
          .filter(name -> name.endsWith(".db"))
          .collect(Collectors.toList());
    }
  }

  /** Deletes a folder and everything in it, if it exists. */
  private static void deleteRecursively(Path dir) throws IOException {
    if (!Files.exists(dir)) {
      return;
    }
    try (Stream<Path> paths = Files.walk(dir)) {
      for (var path : paths.sorted((a, b) -> b.compareTo(a)).collect(Collectors.toList())) {
        Files.delete(path);
      }
    }
  }

}
