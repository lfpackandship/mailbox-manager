package org.lfps.mailboxes.data;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.lfps.mailboxes.util.OwnerOnly;
import org.sqlite.SQLiteConfig;

/**
 * Manages the SQLite connection, schema, and backups for the mailbox
 * database, which lives in a fixed per-user data directory so it's found no
 * matter how the app is launched.
 */
public class Database {

  /** The database file's name. */
  private static final String FILE_NAME = "mailboxes.db";

  /** The folder the database and backups are kept in. */
  private static final Path DATA_DIR = resolveDataDir();

  /** The database file. */
  private static final Path DB_PATH = DATA_DIR.resolve(FILE_NAME);

  /** The folder daily backups are kept in. */
  private static final Path BACKUP_DIR = DATA_DIR.resolve("backups");

  /** The address the database driver opens the database by. */
  private static final String URL = "jdbc:sqlite:" + DB_PATH;

  /** What daily backups are named, such as mailboxes-2026-10-05.db. */
  private static final String DAILY_BACKUP_NAME = "mailboxes-\\d{4}-\\d{2}-\\d{2}\\.db";

  /**
   * Formats the date and time in the names of backups saved with Back Up Now,
   * and of the backup saved before a restore.
   */
  private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss");

  /**
   * The error code SQLite gives a database file that's damaged, such as one
   * cut off part way, as opposed to a file that isn't a database at all.
   */
  private static final int SQLITE_CORRUPT = 11;

  /**
   * Returns the directory holding the database and its backups.
   *
   * @return the per-user data directory
   */
  public static Path dataDir() {
    return DATA_DIR;
  }

  /**
   * Opens a new connection to the local SQLite database file.
   *
   * @return an open connection; callers are responsible for closing it
   * @throws SQLException if the connection cannot be established
   */
  public static Connection connect() throws SQLException {
    return DriverManager.getConnection(URL);
  }

  /**
   * Creates the data directory if needed, makes it private to the computer's
   * current user (see {@link OwnerOnly}), and, on first run, moves a
   * {@code mailboxes.db} left in the working directory by older versions
   * into it. The folder is made private each time, so a folder made by an
   * older version is made private too.
   *
   * @throws RuntimeException if the directory cannot be created or the old
   *     database cannot be moved
   */
  public static void prepareDataDir() {
    try {
      Files.createDirectories(DATA_DIR);
      OwnerOnly.restrict(DATA_DIR);
      var legacy = Paths.get(FILE_NAME).toAbsolutePath();
      if (!Files.exists(DB_PATH) && Files.exists(legacy)) {
        Files.move(legacy, DB_PATH);
      }
    } catch (IOException e) {
      throw new RuntimeException("Failed to prepare data directory " + DATA_DIR, e);
    }
  }

  /**
   * Returns the folder that holds the daily backups.
   *
   * @return the {@code backups} folder inside the data directory
   */
  public static Path backupDir() {
    return BACKUP_DIR;
  }

  /**
   * Writes today's backup to the {@code backups} folder if one doesn't exist
   * yet, then deletes all but the newest daily backups, keeping as many as
   * the {@link Setting#BACKUPS_TO_KEEP} setting allows. Other backups there,
   * such as those saved before a restore, are left alone.
   *
   * @throws RuntimeException if the backup cannot be written
   */
  public static void backupDaily() {
    var target = todaysBackup();
    try {
      Files.createDirectories(BACKUP_DIR);
      if (!Files.exists(target)) {
        writeCopy(target);
      }
      deleteOldDailyBackups(BACKUP_DIR);
    } catch (IOException | SQLException e) {
      throw new RuntimeException("Failed to back up database to " + target, e);
    }
  }

  /**
   * Brings today's daily backup up to date with the current data, as the app
   * does when it closes, so the day's work is in today's backup and not only
   * in tomorrow's. The copy in the second backup folder, if one is set, is
   * replaced too, and old daily backups are deleted in both as in
   * {@link #backupDaily()}. Google Drive keeps the copy uploaded earlier;
   * the day's work reaches it in the next day's backup.
   *
   * @throws RuntimeException if the backup can't be written or copied; the
   *     earlier copy of today's backup is then left as it was
   */
  public static void updateTodaysBackup() {
    var target = todaysBackup();
    try {
      Files.createDirectories(BACKUP_DIR);
      writeCopy(target);
      deleteOldDailyBackups(BACKUP_DIR);
    } catch (IOException | SQLException e) {
      throw new RuntimeException("Failed to back up database to " + target, e);
    }
    copyToSecondBackupFolder(true);
  }

  /**
   * Copies today's daily backup into the folder chosen in the
   * {@link Setting#SECOND_BACKUP_FOLDER} setting, if one is set and the copy
   * isn't there yet, then deletes old daily backups there the same way as
   * {@link #backupDaily()}. Does nothing if no folder is set or today's backup
   * hasn't been made.
   *
   * @throws RuntimeException if the folder is missing (for example, a USB
   *     drive that isn't plugged in) or the copy fails
   */
  public static void copyToSecondBackupFolder() {
    copyToSecondBackupFolder(false);
  }

  /**
   * Copies today's daily backup into the second backup folder, then deletes
   * old daily backups there; see {@link #copyToSecondBackupFolder()}.
   *
   * @param replace {@code true} to replace a copy of today's backup that's
   *     already there, as when it's been brought up to date; {@code false} to
   *     leave it
   * @throws RuntimeException if the folder is missing or the copy fails
   */
  private static void copyToSecondBackupFolder(boolean replace) {
    Path folder = null;
    try {
      var setting = new SettingsRepository().get(Setting.SECOND_BACKUP_FOLDER).trim();
      if (setting.isEmpty()) {
        return;
      }
      folder = Paths.get(setting);
      if (!Files.isDirectory(folder)) {
        throw new RuntimeException("The second backup folder " + folder
            + " can't be found. If it's on a removable or network drive, check that it's connected.");
      }
      var todays = todaysBackup();
      if (!Files.exists(todays)) {
        return;
      }
      var target = folder.resolve(todays.getFileName());
      if (replace || !Files.exists(target)) {
        var partial = folder.resolve(target.getFileName() + ".partial");
        try {
          Files.copy(todays, partial, StandardCopyOption.REPLACE_EXISTING);
          Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
          Files.deleteIfExists(partial);
        }
      }
      deleteOldDailyBackups(folder);
    } catch (IOException | SQLException e) {
      throw new RuntimeException("Failed to copy today's backup to " + folder, e);
    }
  }

  /**
   * Saves a backup of the current data into the given folder, named with the
   * date and time (for example {@code mailboxes-backup-2026-09-26-143005.db}).
   *
   * @param folder the folder to save into, such as the {@code backups}
   *     folder; it's created if it doesn't exist yet
   * @return the backup file written
   * @throws RuntimeException if the backup cannot be written
   */
  public static Path exportBackup(Path folder) {
    var target = folder.resolve("mailboxes-backup-" + LocalDateTime.now().format(TIMESTAMP) + ".db");
    try {
      Files.createDirectories(folder);
      writeCopy(target);
      return target;
    } catch (IOException | SQLException e) {
      throw new RuntimeException("Failed to save a backup to " + target, e);
    }
  }

  /**
   * Returns the backups in the {@code backups} folder, newest first: the
   * daily backups and those saved before a restore.
   *
   * @return the backup files, or an empty list if there are none
   * @throws RuntimeException if the folder cannot be read
   */
  public static List<Path> listBackups() {
    if (!Files.isDirectory(BACKUP_DIR)) {
      return List.of();
    }
    try (Stream<Path> files = Files.list(BACKUP_DIR)) {
      return files
          .filter(p -> p.getFileName().toString().matches("mailboxes-.+\\.db"))
          .sorted(Comparator.comparing(Database::lastModified).reversed())
          .collect(Collectors.toList());
    } catch (IOException e) {
      throw new RuntimeException("Failed to list backups in " + BACKUP_DIR, e);
    }
  }

  /**
   * Replaces the current data with a backup. The current data is first saved
   * to the {@code backups} folder, so the restore can be undone by restoring
   * that file. A backup from an older version is upgraded to the current
   * database layout. The upgrade is done on a copy before anything is
   * replaced, so a backup that can't be upgraded leaves the data as it was.
   * If the current data is too damaged to be read, as when the app can't
   * open it at startup, the damaged file itself is saved instead, so the
   * restore still works and the file is kept in case it can be recovered.
   *
   * @param backup the backup file to restore
   * @return the backup of the data that was replaced
   * @throws IllegalArgumentException if the file isn't a Mailbox Manager
   *     database, or is damaged
   * @throws RuntimeException if the restore fails; the current data is left
   *     in place, and nothing is saved to the {@code backups} folder
   */
  public static Path restore(Path backup) {
    requireMailboxDatabase(backup);
    var saved = unusedName(BACKUP_DIR, "mailboxes-before-restore-" + LocalDateTime.now().format(TIMESTAMP));
    var partial = DATA_DIR.resolve(FILE_NAME + ".partial");
    try {
      try {
        Files.copy(backup, partial, StandardCopyOption.REPLACE_EXISTING);
        initSchema(partial);
        Files.createDirectories(BACKUP_DIR);
        try {
          writeCopy(saved);
        } catch (SQLException unreadable) {
          if (!Files.exists(DB_PATH)) {
            throw unreadable;
          }
          // No one else has it open, so a plain copy is the file as it is.
          Files.copy(DB_PATH, saved);
        }
        Files.move(partial, DB_PATH, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } finally {
        Files.deleteIfExists(partial);
      }
    } catch (IOException | SQLException e) {
      throw new RuntimeException("Failed to restore " + backup, e);
    }
    return saved;
  }

  /**
   * Creates the {@code mailboxes}, {@code business_names},
   * {@code forwarding_addresses}, {@code rental_periods},
   * {@code box_inventory}, {@code prices}, {@code box_sizes},
   * {@code sizes_without_forwarding}, {@code settings},
   * {@code labels}, {@code erased_boxes}, and {@code dated_notes} tables if
   * they don't already exist, and migrates older databases that predate the
   * {@code box_name}, {@code end_date}, {@code notes}, {@code closed_date},
   * {@code key_count}, {@code key_deposit_cents}, {@code forwarding_only},
   * {@code key_deposit_outcome}, {@code deleted_on}, {@code hold_from},
   * {@code hold_until}, and {@code hold_note} columns of
   * {@code mailboxes}, the {@code added_on} column of
   * {@code forwarding_addresses}, and the {@code out_of_service} and
   * {@code out_of_service_reason} columns of {@code box_inventory}. Also adds the
   * indexes that keep loading boxes and payments fast, if they're missing.
   *
   * @throws RuntimeException if the schema cannot be initialized
   */
  public static void initSchema() {
    initSchema(DB_PATH);
  }

  /**
   * Creates the tables and indexes in a database file and upgrades an older
   * one, as {@link #initSchema()} does for the app's own database. Used on its
   * own to upgrade a backup's copy before it's restored.
   *
   * @param file the database file; it's created if it doesn't exist
   * @throws RuntimeException if the schema cannot be initialized
   */
  private static void initSchema(Path file) {
    var createMailboxes = "CREATE TABLE IF NOT EXISTS mailboxes ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        + "first_name TEXT NOT NULL, "
        + "last_name TEXT NOT NULL, "
        + "business_title TEXT, "
        + "box_number TEXT NOT NULL, "
        + "box_name TEXT, "
        + "phone TEXT NOT NULL, "
        + "email TEXT, "
        + "end_date TEXT, "
        + "notes TEXT, "
        + "closed_date TEXT, "
        + "key_count INTEGER, "
        + "key_deposit_cents INTEGER, "
        + "forwarding_only INTEGER NOT NULL DEFAULT 0, "
        + "key_deposit_outcome TEXT, "
        + "deleted_on TEXT, "
        + "hold_from TEXT, "
        + "hold_until TEXT, "
        + "hold_note TEXT)";

    var createBusinessNames = "CREATE TABLE IF NOT EXISTS business_names ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        + "mailbox_id INTEGER NOT NULL, "
        + "name TEXT NOT NULL, "
        + "FOREIGN KEY (mailbox_id) REFERENCES mailboxes(id))";

    var createForwardingAddresses = "CREATE TABLE IF NOT EXISTS forwarding_addresses ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        + "mailbox_id INTEGER NOT NULL, "
        + "street TEXT NOT NULL, "
        + "unit TEXT, "
        + "city TEXT NOT NULL, "
        + "state TEXT NOT NULL, "
        + "zip TEXT NOT NULL, "
        + "note TEXT, "
        + "added_on TEXT, "
        + "FOREIGN KEY (mailbox_id) REFERENCES mailboxes(id))";

    var createRentalPeriods = "CREATE TABLE IF NOT EXISTS rental_periods ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        + "mailbox_id INTEGER NOT NULL, "
        + "recorded_on TEXT NOT NULL, "
        + "start_date TEXT NOT NULL, "
        + "end_date TEXT NOT NULL, "
        + "amount_cents INTEGER, "
        + "payment_method TEXT, "
        + "note TEXT, "
        + "FOREIGN KEY (mailbox_id) REFERENCES mailboxes(id))";

    // A box out of service, such as one with a broken lock, isn't offered
    // as empty; the reason is optional.
    var createBoxInventory = "CREATE TABLE IF NOT EXISTS box_inventory ("
        + "box_number TEXT PRIMARY KEY COLLATE NOCASE, "
        + "size TEXT, "
        + "out_of_service INTEGER NOT NULL DEFAULT 0, "
        + "out_of_service_reason TEXT)";

    // The price of renting a box of a size for a number of months. An empty
    // size is the default price, for boxes with no size or no price of their own.
    var createPrices = "CREATE TABLE IF NOT EXISTS prices ("
        + "size TEXT NOT NULL COLLATE NOCASE, "
        + "months INTEGER NOT NULL, "
        + "amount_cents INTEGER NOT NULL, "
        + "PRIMARY KEY (size, months))";

    // A price change that starts on a later date: the new price for each size
    // and length, or NULL for no price. Every row has the same start date, as
    // there's only one change at a time. On that date they replace the prices.
    var createScheduledPrices = "CREATE TABLE IF NOT EXISTS scheduled_prices ("
        + "size TEXT NOT NULL COLLATE NOCASE, "
        + "months INTEGER NOT NULL, "
        + "amount_cents INTEGER, "
        + "starts_on TEXT NOT NULL, "
        + "PRIMARY KEY (size, months))";

    // What each box size measures, such as 3¾" x 5" x 14", for the price sheet.
    var createBoxSizes = "CREATE TABLE IF NOT EXISTS box_sizes ("
        + "size TEXT PRIMARY KEY COLLATE NOCASE, "
        + "description TEXT NOT NULL)";

    var createSettings = "CREATE TABLE IF NOT EXISTS settings ("
        + "key TEXT PRIMARY KEY, "
        + "value TEXT NOT NULL)";

    // Forwarding labels printed; see LabelRepository.
    var createLabels = "CREATE TABLE IF NOT EXISTS labels ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        + "number TEXT NOT NULL UNIQUE, "
        + "mailbox_id INTEGER NOT NULL, "
        + "printed_at TEXT NOT NULL, "
        + "address TEXT NOT NULL, "
        + "FOREIGN KEY (mailbox_id) REFERENCES mailboxes(id))";

    // Things that happened with a box, each with its day; see DatedNote.
    var createDatedNotes = "CREATE TABLE IF NOT EXISTS dated_notes ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        + "mailbox_id INTEGER NOT NULL, "
        + "noted_on TEXT NOT NULL, "
        + "text TEXT NOT NULL, "
        + "FOREIGN KEY (mailbox_id) REFERENCES mailboxes(id))";

    // The number of each box erased for good from Recently deleted, so its
    // payments, which are kept, can still say which box they were for.
    var createErasedBoxes = "CREATE TABLE IF NOT EXISTS erased_boxes ("
        + "mailbox_id INTEGER PRIMARY KEY, "
        + "box_number TEXT NOT NULL)";

    try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file);
        Statement stmt = conn.createStatement()) {
      stmt.execute(createMailboxes);
      stmt.execute(createBusinessNames);
      stmt.execute(createForwardingAddresses);
      stmt.execute(createRentalPeriods);
      stmt.execute(createBoxInventory);
      stmt.execute(createPrices);
      stmt.execute(createScheduledPrices);
      stmt.execute(createBoxSizes);
      createSizesWithoutForwarding(conn);
      stmt.execute(createSettings);
      stmt.execute(createLabels);
      stmt.execute(createErasedBoxes);
      stmt.execute(createDatedNotes);

      for (var column : List.of("box_name TEXT", "end_date TEXT", "notes TEXT", "closed_date TEXT",
          "key_count INTEGER", "key_deposit_cents INTEGER", "forwarding_only INTEGER NOT NULL DEFAULT 0",
          "key_deposit_outcome TEXT", "deleted_on TEXT", "hold_from TEXT", "hold_until TEXT", "hold_note TEXT")) {
        try {
          stmt.execute("ALTER TABLE mailboxes ADD COLUMN " + column);
        } catch (SQLException alreadyMigrated) {
          // The column already exists on a pre-existing database.
        }
      }
      try {
        stmt.execute("ALTER TABLE forwarding_addresses ADD COLUMN added_on TEXT");
      } catch (SQLException alreadyMigrated) {
        // Added in 1.10; already there on a newer database.
      }
      for (var column : List.of("out_of_service INTEGER NOT NULL DEFAULT 0", "out_of_service_reason TEXT")) {
        try {
          stmt.execute("ALTER TABLE box_inventory ADD COLUMN " + column);
        } catch (SQLException alreadyMigrated) {
          // Added in 1.11; already there on a newer database.
        }
      }

      // Without these, finding a box's names, addresses, or history reads
      // the whole table each time, so loading every box slows down with the
      // square of the number of boxes. Added in 1.11; older versions of the
      // app still open a database that has them.
      stmt.execute("CREATE INDEX IF NOT EXISTS business_names_mailbox ON business_names (mailbox_id)");
      stmt.execute("CREATE INDEX IF NOT EXISTS forwarding_addresses_mailbox ON forwarding_addresses (mailbox_id)");
      stmt.execute("CREATE INDEX IF NOT EXISTS rental_periods_mailbox ON rental_periods (mailbox_id)");
      stmt.execute("CREATE INDEX IF NOT EXISTS dated_notes_mailbox ON dated_notes (mailbox_id)");
      // For the Payments screen, which looks entries up by the day they were paid.
      stmt.execute("CREATE INDEX IF NOT EXISTS rental_periods_recorded_on ON rental_periods (recorded_on)");
    } catch (SQLException e) {
      throw new RuntimeException("Failed to initialize database schema", e);
    }
  }

  /**
   * Creates the {@code sizes_without_forwarding} table if it doesn't exist:
   * the box sizes whose <b>Forwarding</b> checkbox is unticked on the Prices
   * window. It starts with Small in it, as the shop doesn't offer forwarding
   * at the small box price. That's only done when the table is first made, so
   * ticking Small later isn't undone the next time the app starts.
   *
   * @param conn the database, in auto-commit mode, which it's left in
   * @throws SQLException if the table can't be created; nothing is changed
   */
  private static void createSizesWithoutForwarding(Connection conn) throws SQLException {
    try (Statement stmt = conn.createStatement()) {
      try (ResultSet rs = stmt.executeQuery(
          "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'sizes_without_forwarding'")) {
        if (rs.next()) {
          return;
        }
      }
      // Together, so the table is never left without its starting size.
      conn.setAutoCommit(false);
      try {
        stmt.execute("CREATE TABLE sizes_without_forwarding (size TEXT PRIMARY KEY COLLATE NOCASE)");
        stmt.execute("INSERT INTO sizes_without_forwarding (size) VALUES ('small')");
        conn.commit();
      } catch (SQLException e) {
        conn.rollback();
        throw e;
      } finally {
        conn.setAutoCommit(true);
      }
    }
  }

  /**
   * Returns where today's daily backup is written. It may not exist yet.
   *
   * @return today's daily backup file in the {@code backups} folder
   */
  public static Path todaysBackup() {
    return BACKUP_DIR.resolve("mailboxes-" + LocalDate.now() + ".db");
  }

  /**
   * Returns whether a file name is that of a daily backup, such as
   * {@code mailboxes-2026-09-26.db}. Only these are deleted when old.
   *
   * @param fileName the file name to check
   * @return {@code true} for a daily backup's name
   */
  public static boolean isDailyBackupName(String fileName) {
    return fileName.matches(DAILY_BACKUP_NAME);
  }

  /**
   * Writes a consistent copy of the database to {@code target} under a
   * temporary name, renaming it once complete, so a failure never leaves a
   * partial file that looks like a finished backup, and a file being
   * replaced is kept until the new one is ready.
   *
   * @param target where to write the copy; it's replaced if it exists
   * @throws IOException if the copy can't be moved into place
   * @throws SQLException if the copy can't be made
   */
  private static void writeCopy(Path target) throws IOException, SQLException {
    var partial = target.resolveSibling(target.getFileName() + ".partial");
    // VACUUM INTO refuses to overwrite a non-empty file, so clear out any
    // leftover from an earlier failed attempt.
    Files.deleteIfExists(partial);
    try {
      try (Connection conn = connect(); Statement stmt = conn.createStatement()) {
        // VACUUM INTO produces a consistent copy even if the database is in use.
        stmt.execute("VACUUM INTO '" + partial.toString().replace("'", "''") + "'");
      }
      Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(partial);
    }
  }

  /**
   * Deletes all but the newest daily backups in a folder, keeping as many as
   * the {@link Setting#BACKUPS_TO_KEEP} setting allows. Only files named like
   * daily backups are touched.
   *
   * @param folder the folder
   * @throws IOException if the folder can't be listed or a backup can't be
   *     deleted
   * @throws SQLException if the setting can't be read
   */
  private static void deleteOldDailyBackups(Path folder) throws IOException, SQLException {
    // Always keep at least today's backup, even if the setting is out of range.
    var backupsToKeep = Math.max(1, new SettingsRepository().getInt(Setting.BACKUPS_TO_KEEP));
    try (Stream<Path> backups = Files.list(folder)) {
      var old = backups
          .filter(p -> isDailyBackupName(p.getFileName().toString()))
          .sorted(Comparator.reverseOrder())
          .skip(backupsToKeep)
          .collect(Collectors.toList());
      for (var path : old) {
        Files.delete(path);
      }
    }
  }

  /**
   * Checks that a file is a Mailbox Manager database and isn't damaged, before
   * restoring it, so a backup that can't be used is turned away before
   * anything is changed. A copy cut off part way, or with garbage in the
   * middle, still has the first page that lists the tables, so it's checked
   * page by page as well.
   *
   * @param file the file
   * @throws IllegalArgumentException if it isn't a backup, or is damaged,
   *     with a message suitable for showing to the user
   */
  private static void requireMailboxDatabase(Path file) {
    var notABackup = new IllegalArgumentException(
        file.getFileName() + " isn't a Mailbox Manager backup.");
    var damaged = new IllegalArgumentException(
        file.getFileName() + " is damaged, so it can't be restored. Try an older backup.");
    if (!Files.isRegularFile(file)) {
      throw notABackup;
    }
    var config = new SQLiteConfig();
    config.setReadOnly(true);
    try (Connection conn = config.createConnection("jdbc:sqlite:" + file);
        Statement stmt = conn.createStatement()) {
      try (ResultSet rs = stmt.executeQuery(
          "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'mailboxes'")) {
        if (!rs.next()) {
          throw notABackup;
        }
      }
      // Reads every page; a sound file answers with a single "ok".
      try (ResultSet rs = stmt.executeQuery("PRAGMA quick_check")) {
        if (!rs.next() || !"ok".equals(rs.getString(1))) {
          throw damaged;
        }
      }
    } catch (SQLException e) {
      var problem = e.getErrorCode() == SQLITE_CORRUPT ? damaged : notABackup;
      problem.initCause(e);
      throw problem;
    }
  }

  /**
   * Returns a file name for a backup that isn't taken, so an earlier backup
   * is never replaced: the name itself, or with a number added if two are
   * saved in the same second, such as
   * {@code mailboxes-before-restore-2026-09-26-143005-2.db}.
   *
   * @param folder the folder the backup goes in
   * @param stem the name wanted, without {@code .db}
   * @return the file to write; it doesn't exist yet
   */
  private static Path unusedName(Path folder, String stem) {
    var path = folder.resolve(stem + ".db");
    for (var n = 2; Files.exists(path); n++) {
      path = folder.resolve(stem + "-" + n + ".db");
    }
    return path;
  }

  /**
   * Returns when a file was last changed, for sorting backups.
   *
   * @param path the file
   * @return when it was last changed, or the earliest possible time if that
   *     can't be read
   */
  private static FileTime lastModified(Path path) {
    try {
      return Files.getLastModifiedTime(path);
    } catch (IOException e) {
      return FileTime.fromMillis(0);
    }
  }

  /**
   * Returns the folder the app keeps its data in, which depends on the
   * operating system.
   *
   * @return the folder; it may not exist yet
   */
  private static Path resolveDataDir() {
    var home = Paths.get(System.getProperty("user.home"));
    var os = System.getProperty("os.name", "").toLowerCase();
    if (os.contains("mac")) {
      return home.resolve("Library").resolve("Application Support").resolve("MailboxManager");
    }
    if (os.contains("win")) {
      var appData = System.getenv("APPDATA");
      return (appData != null ? Paths.get(appData) : home).resolve("MailboxManager");
    }
    return home.resolve(".mailbox-manager");
  }

  /** Not used: the database is reached with static methods. */
  private Database() {
  }

}
