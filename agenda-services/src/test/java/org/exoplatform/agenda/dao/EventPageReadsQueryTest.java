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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Persistence;

import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventAvailability;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.entity.CalendarEntity;
import org.exoplatform.agenda.entity.EventAttendeeEntity;
import org.exoplatform.agenda.entity.EventConferenceEntity;
import org.exoplatform.agenda.entity.EventEntity;
import org.exoplatform.agenda.entity.RemoteEventEntity;
import org.exoplatform.agenda.entity.RemoteProviderEntity;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventAttendeeList;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.model.RemoteEvent;
import org.exoplatform.agenda.storage.AgendaEventAttendeeStorage;
import org.exoplatform.agenda.storage.AgendaEventConferenceStorage;
import org.exoplatform.agenda.storage.AgendaRemoteEventStorage;

/**
 * Runs the reads of the attendees, conferences and remote events of a page of
 * events through Hibernate and HSQLDB: one statement per kind whatever the
 * number of events, none for no event, and for each event the same rows as a
 * read of that event alone.
 */
class EventPageReadsQueryTest {

  private static final long            USER       = 7;

  private final List<String>           statements = new ArrayList<>();

  private Connection                   keeper;

  private EntityManagerFactory         factory;

  private EntityManager                entityManager;

  private AgendaEventAttendeeStorage   attendeeStorage;

  private AgendaEventConferenceStorage conferenceStorage;

  private AgendaRemoteEventStorage     remoteEventStorage;

  private List<Long>                   eventIds;

  /**
   * Builds the schema with the changelog and writes three events: two with
   * attendees, a conference and a remote event of the user, one with none.
   *
   * @throws Exception when the database cannot be built
   */
  @BeforeEach
  void openDatabase() throws Exception {
    String url = "jdbc:hsqldb:mem:agenda-page-reads-" + System.nanoTime();
    keeper = DriverManager.getConnection(url, "sa", "");
    CalendarLinkChangelogTest.update(keeper);
    StatementInspector inspector = sql -> {
      statements.add(sql);
      return sql;
    };
    factory = Persistence.createEntityManagerFactory("agenda-events-test",
                                                     Map.of("jakarta.persistence.jdbc.url",
                                                            url,
                                                            "hibernate.session_factory.statement_inspector",
                                                            inspector));
    entityManager = factory.createEntityManager();
    attendeeStorage = new AgendaEventAttendeeStorage(null, new AttendeeDAO<EventAttendeeEntity>(entityManager) {
    }, null);
    conferenceStorage = new AgendaEventConferenceStorage(null, new ConferenceDAO<EventConferenceEntity>(entityManager) {
    }, null);
    remoteEventStorage = new AgendaRemoteEventStorage(new ProviderDAO<RemoteProviderEntity>(entityManager) {
    }, new RemoteDAO<RemoteEventEntity>(entityManager) {
    });

    entityManager.getTransaction().begin();
    CalendarEntity calendar = new CalendarEntity();
    calendar.setOwnerId(1L);
    calendar.setColor("#000000");
    calendar.setCreatedDate(new Date());
    entityManager.persist(calendar);
    RemoteProviderEntity provider = new RemoteProviderEntity();
    provider.setName("agenda.test");
    provider.setEnabled(true);
    entityManager.persist(provider);
    EventEntity first = event(calendar);
    EventEntity second = event(calendar);
    EventEntity bare = event(calendar);
    for (EventEntity event : List.of(first, second)) {
      attendee(event, 8);
      attendee(event, USER);
      EventConferenceEntity conference = new EventConferenceEntity();
      conference.setEvent(event);
      conference.setType("manual");
      conference.setUrl("https://host/" + event.getId());
      entityManager.persist(conference);
      remoteEvent(event, provider, USER);
      remoteEvent(event, provider, 8);
    }
    entityManager.getTransaction().commit();
    eventIds = List.of(first.getId(), second.getId(), bare.getId());
    entityManager.clear();
    statements.clear();
  }

  /**
   * Closes everything and drops the database.
   *
   * @throws Exception when it cannot be shut down
   */
  @AfterEach
  void closeDatabase() throws Exception {
    if (entityManager != null && entityManager.isOpen()) {
      entityManager.close();
    }
    if (factory != null) {
      factory.close();
    }
    try (Statement statement = keeper.createStatement()) {
      statement.execute("SHUTDOWN");
    }
    keeper.close();
  }

  /**
   * The attendees of the three events are read in one statement, each event's
   * list being what a read of that event returns.
   */
  @Test
  void theAttendeesOfAPageAreReadInOneStatement() {
    Map<Long, EventAttendeeList> read = attendeeStorage.getEventAttendeesByEventIds(eventIds);

    assertEquals(1, statements.size(), statements.toString());
    assertEquals(3, read.size());
    entityManager.clear();
    for (long eventId : eventIds) {
      assertEquals(attendeeStorage.getEventAttendees(eventId).getEventAttendees(), read.get(eventId).getEventAttendees());
    }
    // By identity, whatever the order of their writing
    assertEquals(List.of(USER, 8L),
                 read.get(eventIds.get(0)).getEventAttendees().stream().map(EventAttendee::getIdentityId).toList());
    assertTrue(read.get(eventIds.get(2)).getEventAttendees().isEmpty());
  }

  /**
   * The conferences of the three events are read in one statement.
   */
  @Test
  void theConferencesOfAPageAreReadInOneStatement() {
    Map<Long, List<EventConference>> read = conferenceStorage.getEventConferencesByEventIds(eventIds);

    assertEquals(1, statements.size(), statements.toString());
    assertEquals(3, read.size());
    entityManager.clear();
    for (long eventId : eventIds) {
      assertEquals(conferenceStorage.getEventConferences(eventId), read.get(eventId));
    }
  }

  /**
   * The user's remote events of the three events are read in one statement,
   * and their one provider once; another user's rows are not read.
   */
  @Test
  void theRemoteEventsOfAPageAreReadInOneStatementAndTheirProviderOnce() {
    Map<Long, RemoteEvent> read = remoteEventStorage.findRemoteEventsByEventIds(eventIds, USER);

    assertEquals(2, statements.size(), statements.toString());
    assertEquals(3, read.size());
    assertNull(read.get(eventIds.get(2)));
    entityManager.clear();
    for (long eventId : eventIds) {
      assertEquals(remoteEventStorage.findRemoteEvent(eventId, USER), read.get(eventId));
    }
  }

  /**
   * More identifiers than one statement takes are read in two, and the rows of
   * both are returned.
   */
  @Test
  void aThousandAndOneEventsAreReadInTwoStatements() {
    List<Long> ids = new ArrayList<>(LongStream.range(1_000_000, 1_000_999).boxed().toList());
    ids.add(0, eventIds.get(0));
    ids.add(eventIds.get(1));

    Map<Long, EventAttendeeList> read = attendeeStorage.getEventAttendeesByEventIds(ids);

    assertEquals(2, statements.size(), statements.size() + " statements");
    assertEquals(1001, read.size());
    assertEquals(2, read.get(eventIds.get(0)).getEventAttendees().size());
    assertEquals(2, read.get(eventIds.get(1)).getEventAttendees().size());
  }

  /**
   * No event, no statement.
   */
  @Test
  void anEmptyPageSendsNoStatement() {
    assertTrue(attendeeStorage.getEventAttendeesByEventIds(List.of()).isEmpty());
    assertTrue(conferenceStorage.getEventConferencesByEventIds(List.of()).isEmpty());
    assertTrue(remoteEventStorage.findRemoteEventsByEventIds(List.of(), USER).isEmpty());
    assertTrue(statements.isEmpty(), statements.toString());
  }

  private EventEntity event(CalendarEntity calendar) {
    EventEntity event = new EventEntity();
    event.setCalendar(calendar);
    event.setCreatorId(1L);
    event.setModifierId(1L);
    event.setCreatedDate(new Date());
    event.setStartDate(new Date(2_000_000));
    event.setEndDate(new Date(3_000_000));
    event.setAvailability(EventAvailability.BUSY);
    event.setStatus(EventStatus.CONFIRMED);
    entityManager.persist(event);
    return event;
  }

  private void attendee(EventEntity event, long identityId) {
    EventAttendeeEntity attendee = new EventAttendeeEntity();
    attendee.setEvent(event);
    attendee.setIdentityId(identityId);
    attendee.setResponse(EventAttendeeResponse.ACCEPTED);
    entityManager.persist(attendee);
  }

  private void remoteEvent(EventEntity event, RemoteProviderEntity provider, long identityId) {
    RemoteEventEntity remoteEvent = new RemoteEventEntity();
    remoteEvent.setEventId(event.getId());
    remoteEvent.setIdentityId(identityId);
    remoteEvent.setRemoteProviderId(provider.getId());
    remoteEvent.setRemoteId("remote-" + event.getId() + "-" + identityId);
    entityManager.persist(remoteEvent);
  }

  // The repositories are built through anonymous subclasses of generic ones,
  // because the base repository reads its entity class from the generic
  // superclass of the runtime class.

  private static class AttendeeDAO<E> extends EventAttendeeDAO {
    private final EntityManager entityManager;

    AttendeeDAO(EntityManager entityManager) {
      this.entityManager = entityManager;
    }

    @Override
    protected EntityManager getEntityManager() {
      return entityManager;
    }
  }

  private static class ConferenceDAO<E> extends EventConferenceDAO {
    private final EntityManager entityManager;

    ConferenceDAO(EntityManager entityManager) {
      this.entityManager = entityManager;
    }

    @Override
    protected EntityManager getEntityManager() {
      return entityManager;
    }
  }

  private static class RemoteDAO<E> extends RemoteEventDAO {
    private final EntityManager entityManager;

    RemoteDAO(EntityManager entityManager) {
      this.entityManager = entityManager;
    }

    @Override
    protected EntityManager getEntityManager() {
      return entityManager;
    }
  }

  private static class ProviderDAO<E> extends RemoteProviderDAO {
    private final EntityManager entityManager;

    ProviderDAO(EntityManager entityManager) {
      this.entityManager = entityManager;
    }

    @Override
    protected EntityManager getEntityManager() {
      return entityManager;
    }
  }

}
