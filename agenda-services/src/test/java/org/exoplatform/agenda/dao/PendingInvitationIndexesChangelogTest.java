/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <gnu.org/licenses>.
 */
package org.exoplatform.agenda.dao;

import static org.exoplatform.agenda.dao.CalendarLinkChangelogTest.CHANGELOG;
import static org.exoplatform.agenda.dao.CalendarLinkChangelogTest.changesetsSince;
import static org.exoplatform.agenda.dao.CalendarLinkChangelogTest.update;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;

/**
 * Runs agenda's real changelog on HSQLDB and checks the two indexes of the
 * pending invitations: the attendee rows of the user and of their spaces are
 * read by identity, waiting ones by the response too, and the calendars of
 * named owners by their owner.
 */
class PendingInvitationIndexesChangelogTest {

  private static final String       ATTENDEE_TABLE     = "EXO_AGENDA_ATTENDEE";

  private static final String       ATTENDEE_INDEX     = "IDX_AGENDA_ATTENDEE_IDENTITY";

  private static final String       ATTENDEE_CHANGESET = "1.0.0-exo-98451-01";

  private static final List<String> ATTENDEE_COLUMNS   = List.of("IDENTITY_ID", "RESPONSE", "EVENT_ID");

  private static final String       CALENDAR_TABLE     = "EXO_AGENDA_CALENDAR";

  private static final String       CALENDAR_INDEX     = "IDX_AGENDA_CALENDAR_OWNER";

  private static final String       CALENDAR_CHANGESET = "1.0.0-exo-98451-02";

  private static final List<String> CALENDAR_COLUMNS   = List.of("OWNER_ID");

  private Connection                connection;

  /**
   * Opens a fresh in-memory database for each test.
   *
   * @throws SQLException when the database cannot be opened
   */
  @BeforeEach
  void openDatabase() throws SQLException {
    connection = DriverManager.getConnection("jdbc:hsqldb:mem:agenda-pending-indexes-changelog-" + System.nanoTime(), "sa", "");
  }

  /**
   * Drops the database.
   *
   * @throws SQLException when it cannot be shut down
   */
  @AfterEach
  void dropDatabase() throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute("SHUTDOWN");
    }
    connection.close();
  }

  /**
   * The changelog creates the index of the attendees on the identity, the
   * response and the event, in this order.
   *
   * @throws Exception when Liquibase fails
   */
  @Test
  void theChangelogCreatesTheAttendeeIndexOnItsThreeColumnsInOrder() throws Exception {
    update(connection);

    assertEquals(ATTENDEE_COLUMNS, indexColumns(ATTENDEE_TABLE, ATTENDEE_INDEX));
  }

  /**
   * The changelog creates the index of the calendars on their owner.
   *
   * @throws Exception when Liquibase fails
   */
  @Test
  void theChangelogCreatesTheCalendarIndexOnTheOwner() throws Exception {
    update(connection);

    assertEquals(CALENDAR_COLUMNS, indexColumns(CALENDAR_TABLE, CALENDAR_INDEX));
  }

  /**
   * Each index is in a changeset of its own: rolling the last one back drops
   * the index of the calendars only, rolling both back drops both, and the
   * changelog applies again from there.
   *
   * @throws Exception when Liquibase fails
   */
  @Test
  void eachIndexRollsBackWithItsChangesetAndReapplies() throws Exception {
    update(connection);

    rollbackSince(CALENDAR_CHANGESET);
    assertTrue(indexColumns(CALENDAR_TABLE, CALENDAR_INDEX).isEmpty());
    assertEquals(ATTENDEE_COLUMNS, indexColumns(ATTENDEE_TABLE, ATTENDEE_INDEX));

    rollbackSince(ATTENDEE_CHANGESET);
    assertTrue(indexColumns(ATTENDEE_TABLE, ATTENDEE_INDEX).isEmpty());

    update(connection);

    assertEquals(ATTENDEE_COLUMNS, indexColumns(ATTENDEE_TABLE, ATTENDEE_INDEX));
    assertEquals(CALENDAR_COLUMNS, indexColumns(CALENDAR_TABLE, CALENDAR_INDEX));
  }

  private void rollbackSince(String changesetId) throws Exception {
    Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
    new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database).rollback(changesetsSince(connection, changesetId),
                                                                                   new Contexts(),
                                                                                   new LabelExpression());
  }

  /**
   * The columns of an index, in their order, empty when it does not exist.
   *
   * @param table the indexed table
   * @param index the name of the index
   * @return the column names
   * @throws SQLException on a metadata failure
   */
  private List<String> indexColumns(String table, String index) throws SQLException {
    List<String> columns = new ArrayList<>();
    try (ResultSet rows = connection.getMetaData().getIndexInfo(null, null, table, false, false)) {
      while (rows.next()) {
        if (index.equals(rows.getString("INDEX_NAME"))) {
          columns.add(rows.getString("COLUMN_NAME"));
        }
      }
    }
    return columns;
  }

}
