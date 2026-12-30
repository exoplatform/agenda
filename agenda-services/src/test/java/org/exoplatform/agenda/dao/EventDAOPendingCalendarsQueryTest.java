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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Persistence;

import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventAvailability;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.entity.CalendarEntity;
import org.exoplatform.agenda.entity.EventAttendeeEntity;
import org.exoplatform.agenda.entity.EventEntity;
import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.model.PendingEventCalendar;
import org.exoplatform.agenda.search.AgendaSearchConnector;
import org.exoplatform.agenda.service.AgendaCalendarService;
import org.exoplatform.agenda.service.AgendaEventAttendeeService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventDatePollService;
import org.exoplatform.agenda.service.AgendaEventReminderService;
import org.exoplatform.agenda.service.AgendaEventServiceImpl;
import org.exoplatform.agenda.service.AgendaRemoteEventService;
import org.exoplatform.agenda.storage.AgendaEventStorage;
import org.exoplatform.commons.utils.ListAccess;
import org.exoplatform.services.listener.ListenerService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.identity.provider.SpaceIdentityProvider;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.core.space.model.Space;
import org.exoplatform.social.core.space.spi.SpaceService;
import org.exoplatform.social.metadata.MetadataService;

/**
 * Runs the queries of a user's pending events through Hibernate and HSQLDB, on
 * the schema agenda's real changelog builds, and the service over them. The
 * reference is the longer list those events can be selected with: the
 * calendars of every event the user is an attendee of, and the calendars of
 * the user and of their spaces that aren't subscribed ones.
 * <p>
 * <b>What this does not verify.</b> HSQLDB proves the grammar and the logic;
 * the plan MySQL, PostgreSQL or Oracle choose is not run here.
 */
class EventDAOPendingCalendarsQueryTest {

  private static final long       USER         = 7;

  private static final long       SPACE        = 11;

  private static final long       STRANGER     = 1;

  private static final List<Long> ATTENDEE_IDS = List.of(USER, SPACE);

  private static final Date       PAST         = new Date(3_000_000);

  /** The service reads the events still to come from the current date. */
  private static final Date       NOW          = new Date();

  private static final Date       FUTURE       = new Date(NOW.getTime() + 315_360_000_000L);

  private Connection              keeper;

  private EntityManagerFactory    factory;

  private EntityManager           entityManager;

  private EventDAO                dao;

  private long                    directCalendar;

  private long                    userCalendar;

  private long                    spaceCalendar;

  private long                    foreignCalendar;

  private long                    attendedForeignCalendar;

  private long                    subscribedCalendar;

  private long                    endedCalendar;

  private long                    answeredCalendar;

  private long                    movedCalendar;

  private long                    unmovedCalendar;

  private long                    busyCalendar;

  private long                    twiceCalendar;

  private long                    partlyAnsweredCalendar;

  private long                    endlessCalendar;

  private long                    declinedCalendar;

  private long                    strangerCalendar;

  private long                    tentativeCalendar;

  /**
   * Builds the schema with the changelog, opens the persistence unit on it, and
   * writes one calendar for each way an event is, or isn't, pending for the
   * user.
   *
   * @throws Exception when the database cannot be built
   */
  @BeforeEach
  void openDatabase() throws Exception {
    String url = "jdbc:hsqldb:mem:agenda-pending-calendars-" + System.nanoTime();
    keeper = DriverManager.getConnection(url, "sa", "");
    CalendarLinkChangelogTest.update(keeper);
    factory = Persistence.createEntityManagerFactory("agenda-events-test", Map.of("jakarta.persistence.jdbc.url", url));
    entityManager = factory.createEntityManager();
    dao = new EntityManagerEventDAO<EventEntity>(entityManager) {
    };
    entityManager.getTransaction().begin();

    directCalendar = calendarOf(STRANGER);
    waiting(directCalendar, USER);

    userCalendar = calendarOf(USER);
    waiting(userCalendar, SPACE);

    spaceCalendar = calendarOf(SPACE);
    attend(waiting(spaceCalendar, SPACE), STRANGER, EventAttendeeResponse.DECLINED);

    foreignCalendar = calendarOf(STRANGER);
    waiting(foreignCalendar, SPACE);

    attendedForeignCalendar = calendarOf(STRANGER);
    waiting(attendedForeignCalendar, SPACE);
    attend(event(attendedForeignCalendar, PAST), USER, EventAttendeeResponse.ACCEPTED);
    attend(event(attendedForeignCalendar, PAST), USER, EventAttendeeResponse.DECLINED);

    subscribedCalendar = calendarOf(SPACE);
    entityManager.find(CalendarEntity.class, subscribedCalendar).setSubscription(true);
    waiting(subscribedCalendar, SPACE);

    endedCalendar = calendarOf(SPACE);
    attend(event(endedCalendar, PAST), SPACE, EventAttendeeResponse.NEEDS_ACTION);

    answeredCalendar = calendarOf(SPACE);
    attend(waiting(answeredCalendar, SPACE), USER, EventAttendeeResponse.DECLINED);

    movedCalendar = calendarOf(SPACE);
    occurrence(movedCalendar, true);

    unmovedCalendar = calendarOf(SPACE);
    occurrence(unmovedCalendar, false);

    busyCalendar = calendarOf(SPACE);
    waiting(busyCalendar, SPACE);
    waiting(busyCalendar, USER);

    twiceCalendar = calendarOf(SPACE);
    attendFrom(waiting(twiceCalendar, SPACE), SPACE, EventAttendeeResponse.NEEDS_ACTION);

    partlyAnsweredCalendar = calendarOf(SPACE);
    attendFrom(waiting(partlyAnsweredCalendar, USER), USER, EventAttendeeResponse.ACCEPTED);

    endlessCalendar = calendarOf(SPACE);
    attend(event(endlessCalendar, null), SPACE, EventAttendeeResponse.NEEDS_ACTION);

    declinedCalendar = calendarOf(SPACE);
    attend(event(declinedCalendar, FUTURE), SPACE, EventAttendeeResponse.DECLINED);

    strangerCalendar = calendarOf(SPACE);
    waiting(strangerCalendar, STRANGER);

    tentativeCalendar = calendarOf(SPACE);
    waiting(tentativeCalendar, SPACE).setStatus(EventStatus.TENTATIVE);

    entityManager.getTransaction().commit();
    entityManager.clear();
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
   * The number is the one the reference list of calendars gives, and the list
   * is read in calendars giving the same events as the reference.
   *
   * @throws Exception never
   */
  @Test
  void theNumberAndTheListAreThoseOfTheReferenceCalendarList() throws Exception {
    List<Long> reference = referenceCalendarIds();
    Set<Long> referenceEvents = new TreeSet<>(dao.getPendingEventIds(USER, ATTENDEE_IDS, reference, NOW, 0, 100));
    AgendaEventStorage storage = spy(new AgendaEventStorage(null, dao, null));
    doReturn(Collections.emptyList()).when(storage)
                                     .getPendingEventIds(anyLong(), any(), any(), any(), anyInt(), anyInt());
    AgendaEventServiceImpl service = service(storage);

    assertEquals(9, referenceEvents.size());
    assertEquals(referenceEvents.size(), service.countPendingEvents(null, USER));

    service.getPendingEvents(null, USER, ZoneOffset.UTC, 0, 100);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<Long>> calendarIds = ArgumentCaptor.forClass(List.class);
    verify(storage).getPendingEventIds(eq(USER), isNull(), eq(ATTENDEE_IDS), calendarIds.capture(), eq(0), eq(100));
    assertEquals(new TreeSet<>(List.of(directCalendar,
                                       userCalendar,
                                       spaceCalendar,
                                       attendedForeignCalendar,
                                       movedCalendar,
                                       busyCalendar,
                                       twiceCalendar,
                                       endlessCalendar)),
                 new TreeSet<>(calendarIds.getValue()));
    assertEquals(referenceEvents,
                 new TreeSet<>(dao.getPendingEventIds(USER, ATTENDEE_IDS, calendarIds.getValue(), NOW, 0, 100)));
  }

  /**
   * Each calendar of the pending events is told with its owner and whether a
   * feed fills it.
   */
  @Test
  void theOwnerAndTheSubscriptionOfEachCalendarAreTold() {
    Map<Long, PendingEventCalendar> calendars = pendingCalendars();

    assertEquals(STRANGER, calendars.get(directCalendar).ownerId());
    assertEquals(USER, calendars.get(userCalendar).ownerId());
    assertEquals(SPACE, calendars.get(spaceCalendar).ownerId());
    assertFalse(calendars.get(spaceCalendar).subscription());
    assertTrue(calendars.get(subscribedCalendar).subscription());
    assertEquals(STRANGER, calendars.get(foreignCalendar).ownerId());
  }

  /**
   * A calendar is marked when the user is invited by name to one of its pending
   * events, among others waiting for a space.
   */
  @Test
  void aCalendarWithAnInvitationByNameIsMarked() {
    Map<Long, PendingEventCalendar> calendars = pendingCalendars();

    assertTrue(calendars.get(directCalendar).userInvited());
    assertTrue(calendars.get(busyCalendar).userInvited(), "one of its two events invites the user");
    assertFalse(calendars.get(spaceCalendar).userInvited());
    assertFalse(calendars.get(attendedForeignCalendar).userInvited(), "the event the user answered has ended");
  }

  /**
   * Each pending event is counted once, with the rows of one person on one
   * event too.
   */
  @Test
  void eachPendingEventIsCountedOnce() {
    Map<Long, PendingEventCalendar> calendars = pendingCalendars();

    assertEquals(2, calendars.get(busyCalendar).eventCount());
    assertEquals(1, calendars.get(twiceCalendar).eventCount());
    assertEquals(1, calendars.get(spaceCalendar).eventCount());
  }

  /**
   * An event with no end is pending, an ended one is not.
   */
  @Test
  void anEventIsPendingUntilItEnds() {
    Map<Long, PendingEventCalendar> calendars = pendingCalendars();

    assertEquals(1, calendars.get(endlessCalendar).eventCount());
    assertNull(calendars.get(endedCalendar));
  }

  /**
   * An event the user answered isn't pending, though a row still waits, for the
   * space or for the user. Neither is an event no one waits to answer.
   */
  @Test
  void anAnsweredEventIsNotPending() {
    Map<Long, PendingEventCalendar> calendars = pendingCalendars();

    assertNull(calendars.get(answeredCalendar));
    assertNull(calendars.get(partlyAnsweredCalendar));
    assertNull(calendars.get(declinedCalendar));
  }

  /**
   * An exceptional occurrence is pending on its own only when its period
   * changed.
   */
  @Test
  void anOccurrenceIsPendingOnlyWhenItsPeriodChanged() {
    Map<Long, PendingEventCalendar> calendars = pendingCalendars();

    assertEquals(1, calendars.get(movedCalendar).eventCount());
    assertNull(calendars.get(unmovedCalendar));
  }

  /**
   * Only a confirmed event waiting for the user or for one of their spaces is
   * pending: neither is one waiting for someone else, nor one not yet confirmed.
   */
  @Test
  void onlyAConfirmedEventWaitingForTheUserIsPending() {
    Map<Long, PendingEventCalendar> calendars = pendingCalendars();

    assertNull(calendars.get(strangerCalendar));
    assertNull(calendars.get(tentativeCalendar));
  }

  /**
   * Of the calendars asked, those holding an event the user is an attendee of
   * are named, once each, whether the event has ended or not.
   */
  @Test
  void theCalendarsTheUserAttendsAreNamedAmongTheOnesAsked() {
    assertEquals(List.of(attendedForeignCalendar),
                 dao.getAttendedCalendarIds(USER, List.of(foreignCalendar, attendedForeignCalendar, subscribedCalendar)));
  }

  /** The pending calendars of the user, one item per calendar. */
  private Map<Long, PendingEventCalendar> pendingCalendars() {
    return dao.getPendingEventCalendars(USER, ATTENDEE_IDS, NOW)
              .stream()
              .collect(Collectors.toMap(PendingEventCalendar::calendarId, Function.identity()));
  }

  /**
   * The service over the given storage, for a user member of one space, every
   * calendar of the database being one that exists.
   */
  private AgendaEventServiceImpl service(AgendaEventStorage storage) {
    IdentityManager identityManager = mock(IdentityManager.class);
    SpaceService spaceService = mock(SpaceService.class);
    Identity user = new Identity(OrganizationIdentityProvider.NAME, "john");
    user.setId(String.valueOf(USER));
    when(identityManager.getIdentity(String.valueOf(USER))).thenReturn(user);
    Identity spaceIdentity = new Identity(SpaceIdentityProvider.NAME, "team");
    spaceIdentity.setId(String.valueOf(SPACE));
    when(identityManager.getOrCreateIdentity(SpaceIdentityProvider.NAME, "team")).thenReturn(spaceIdentity);
    Space space = new Space();
    space.setPrettyName("team");
    when(spaceService.getMemberSpaces("john")).thenReturn(new ListAccess<Space>() {
      @Override
      public Space[] load(int offset, int limit) {
        return new Space[] { space };
      }

      @Override
      public int getSize() {
        return 1;
      }
    });
    AgendaCalendarService calendarService = mock(AgendaCalendarService.class);
    when(calendarService.getCalendarById(anyLong())).thenReturn(new Calendar());
    return new AgendaEventServiceImpl(calendarService,
                                      mock(AgendaEventAttendeeService.class),
                                      mock(AgendaEventConferenceService.class),
                                      mock(AgendaEventReminderService.class),
                                      mock(AgendaRemoteEventService.class),
                                      mock(AgendaEventDatePollService.class),
                                      mock(AgendaSearchConnector.class),
                                      storage,
                                      identityManager,
                                      spaceService,
                                      mock(ListenerService.class),
                                      mock(MetadataService.class));
  }

  private List<Long> referenceCalendarIds() {
    Set<Long> ids = new TreeSet<>(entityManager.createQuery("SELECT DISTINCT cal.id FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " INNER JOIN ev.calendar cal"
        + " WHERE att.identityId = :userIdentityId", Long.class).setParameter("userIdentityId", USER).getResultList());
    ids.addAll(entityManager.createNamedQuery("AgendaCalendar.getCalendarIdsByOwnerIds", Long.class)
                            .setParameter("ownerIds", ATTENDEE_IDS)
                            .getResultList());
    return new ArrayList<>(ids);
  }

  private long calendarOf(long ownerId) {
    CalendarEntity calendar = new CalendarEntity();
    calendar.setOwnerId(ownerId);
    calendar.setColor("#000000");
    calendar.setCreatedDate(new Date());
    entityManager.persist(calendar);
    entityManager.flush();
    return calendar.getId();
  }

  private EventEntity event(long calendarId, Date end) {
    EventEntity event = new EventEntity();
    event.setCalendar(entityManager.find(CalendarEntity.class, calendarId));
    event.setCreatorId(STRANGER);
    event.setModifierId(STRANGER);
    event.setCreatedDate(new Date());
    event.setStartDate(new Date(2_000_000));
    event.setEndDate(end);
    event.setAvailability(EventAvailability.BUSY);
    event.setStatus(EventStatus.CONFIRMED);
    entityManager.persist(event);
    entityManager.flush();
    return event;
  }

  private void attend(EventEntity event, long identityId, EventAttendeeResponse response) {
    attend(event, identityId, response, null);
  }

  /** A second row of the identity on the event, holding from one of its dates. */
  private void attendFrom(EventEntity event, long identityId, EventAttendeeResponse response) {
    attend(event, identityId, response, new Date(2_000_000));
  }

  private void attend(EventEntity event, long identityId, EventAttendeeResponse response, Date fromOccurrence) {
    EventAttendeeEntity attendee = new EventAttendeeEntity();
    attendee.setEvent(event);
    attendee.setIdentityId(identityId);
    attendee.setResponse(response);
    attendee.setFromOccurrenceId(fromOccurrence);
    entityManager.persist(attendee);
    entityManager.flush();
  }

  /** An upcoming event of the calendar, waiting for the answer of an identity. */
  private EventEntity waiting(long calendarId, long identityId) {
    EventEntity event = event(calendarId, FUTURE);
    attend(event, identityId, EventAttendeeResponse.NEEDS_ACTION);
    return event;
  }

  /** An exceptional occurrence waiting for the space, under a series with no row of its own waiting. */
  private void occurrence(long calendarId, boolean periodChanged) {
    EventEntity series = event(calendarId, FUTURE);
    EventEntity occurrence = waiting(calendarId, SPACE);
    occurrence.setParent(series);
    occurrence.setOccurrenceId(new Date(2_000_000));
    occurrence.setOccurrencePeriodChanged(periodChanged);
    entityManager.flush();
  }

  /**
   * The event repository over a given entity manager. Generic, and built
   * through an anonymous subclass, because the base repository reads its
   * entity class from the generic superclass of the runtime class.
   *
   * @param <E> the entity class the base repository reads, {@code EventEntity}
   */
  private static class EntityManagerEventDAO<E> extends EventDAO {

    private final EntityManager entityManager;

    EntityManagerEventDAO(EntityManager entityManager) {
      super(null, null, null, null, null, null, null);
      this.entityManager = entityManager;
    }

    @Override
    protected EntityManager getEntityManager() {
      return entityManager;
    }
  }

}
