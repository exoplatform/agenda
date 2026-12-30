/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package org.exoplatform.agenda.rest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

import javax.ws.rs.core.Response;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.ArgumentCaptor;

import org.exoplatform.agenda.constant.EventAccess;
import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventVisibility;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.model.EventDateOption;
import org.exoplatform.agenda.model.EventFilter;
import org.exoplatform.agenda.model.EventSearchResult;
import org.exoplatform.agenda.model.RemoteEvent;
import org.exoplatform.agenda.rest.model.EventAttendeeEntity;
import org.exoplatform.agenda.rest.model.EventEntity;
import org.exoplatform.agenda.rest.model.EventList;
import org.exoplatform.agenda.rest.model.EventSearchResultEntity;
import org.exoplatform.agenda.service.AgendaEventAttendeeService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.agenda.service.AgendaRemoteEventService;
import org.exoplatform.agenda.service.BaseAgendaEventTest;
import org.exoplatform.agenda.service.RecordingStatementInspector;
import org.exoplatform.agenda.util.RestUtils;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.services.rest.ApplicationContext;
import org.exoplatform.services.rest.impl.ApplicationContextImpl;
import org.exoplatform.services.security.ConversationState;
import org.exoplatform.social.core.identity.model.Identity;

/**
 * Pins the reads of the lists of events answered outside the agenda page: the
 * pending invitations, the date polls, the search and the changed dates of a
 * series read the attendees, conferences and remote events of their events once
 * for the whole list, and answer what reading event by event answers, a masked
 * event included. Runs on the container's services and database.
 */
public class AgendaEventRestListReadsTest extends BaseAgendaEventTest {

  private static final List<String>    TABLES = List.of("EXO_AGENDA_ATTENDEE",
                                                        "EXO_AGENDA_CONFERENCE",
                                                        "EXO_AGENDA_REMOTE_EVENT");

  /** The zone the lists are asked in, as the REST layer builds it */
  private static final ZoneId          UTC    = ZoneId.of("UTC");

  private AgendaEventService           eventService;

  private AgendaEventAttendeeService   attendeeService;

  private AgendaEventConferenceService conferenceService;

  private AgendaRemoteEventService     remoteEventService;

  private AgendaEventRest              rest;

  private long                         userId;

  private long                         inviteeId;

  /** The event the lists hand back masked, 0 for none */
  private long                         maskedId;

  @Before
  public void setUpRest() {
    ApplicationContext requestContext = mock(ApplicationContext.class);
    when(requestContext.getBaseUri()).thenReturn(URI.create("http://localhost/rest/"));
    ApplicationContextImpl.setCurrent(requestContext);
    userId = Long.parseLong(testuser1Identity.getId());
    inviteeId = Long.parseLong(testuser2Identity.getId());
    maskedId = 0;
    eventService = mock(AgendaEventService.class, AdditionalAnswers.delegatesTo(agendaEventService));
    attendeeService = mock(AgendaEventAttendeeService.class, AdditionalAnswers.delegatesTo(agendaEventAttendeeService));
    conferenceService = mock(AgendaEventConferenceService.class,
                             AdditionalAnswers.delegatesTo(agendaEventConferenceService));
    remoteEventService = mock(AgendaRemoteEventService.class, AdditionalAnswers.delegatesTo(agendaRemoteEventService));
    rest = new AgendaEventRest(identityManager,
                               null,
                               agendaCalendarService,
                               eventService,
                               conferenceService,
                               remoteEventService,
                               agendaEventDatePollService,
                               agendaEventReminderService,
                               attendeeService,
                               container);
  }

  @After
  public void tearDownRest() {
    RecordingStatementInspector.stop();
    ConversationState.setCurrent(null);
    ApplicationContextImpl.setCurrent(null);
  }

  /**
   * The pending invitations: the single events and the series, each series read
   * as a whole, with the attendee who answered from a date listed once.
   *
   * @throws Exception when the events can't be created or listed
   */
  @Test
  public void thePendingListReadsItsAttendeesAndConferencesOnce() throws Exception {
    doAnswer(invocation -> withMasked(agendaEventService.getPendingEvents(invocation.getArgument(0),
                                                                          invocation.getArgument(1),
                                                                          invocation.getArgument(2),
                                                                          invocation.getArgument(3),
                                                                          invocation.getArgument(4),
                                                                          invocation.getArgument(5))))
                                                                                                      .when(eventService)
                                                                                                      .getPendingEvents(any(),
                                                                                                                        anyLong(),
                                                                                                                        any(),
                                                                                                                        anyInt(),
                                                                                                                        anyInt(),
                                                                                                                        any());
    maskedId = singleEvent(0).getId();
    seriesAnsweredFromADate(0);
    actAs(testuser2Identity);
    Map<String, Long> fewReads = reads(() -> rest.getPendingEvents(null, 0, 100, "UTC", "attendees,conferences"));
    Map<String, Long> fewResponseReads = reads(() -> rest.getPendingEvents(null, 0, 100, "UTC", "response"));

    actAs(testuser1Identity);
    for (int i = 1; i < 4; i++) {
      singleEvent(i);
      seriesAnsweredFromADate(i);
    }
    actAs(testuser2Identity);

    assertEquals(fewReads, reads(() -> rest.getPendingEvents(null, 0, 100, "UTC", "attendees,conferences")));
    assertEquals(fewResponseReads, reads(() -> rest.getPendingEvents(null, 0, 100, "UTC", "response")));
    for (String expand : List.of("attendees,conferences", "response", "all")) {
      clearInvocations(attendeeService, conferenceService, remoteEventService);
      List<EventEntity> answered = listed(rest.getPendingEvents(null, 0, 100, "UTC", expand));
      assertNoReadEventByEvent();
      verify(attendeeService, never()).getEventAttendeesByEventIds(any());

      assertEquals(expand,
                   oneByOne(withMasked(agendaEventService.getPendingEvents(null, inviteeId, UTC, 0, 100)), expand),
                   answered);
      assertEquals(8, answered.size());
    }
    clearInvocations(conferenceService);
    List<EventEntity> answered = listed(rest.getPendingEvents(null, 0, 100, "UTC", "attendees,conferences"));
    assertConferencesReadForTheShownEventsOnly(answered);
    assertMaskedShowsNothing(answered);
    EventEntity series = answered.stream().filter(event -> event.getRecurrence() != null).findFirst().orElseThrow();
    assertEquals("the attendee who answered from a date is listed once",
                 2,
                 series.getAttendees().size());
  }

  /**
   * The date polls the user is invited to.
   *
   * @throws Exception when the polls can't be created or listed
   */
  @Test
  public void theDatePollListReadsItsAttendeesAndConferencesOnce() throws Exception {
    doAnswer(invocation -> withMasked(agendaEventService.getEventDatePolls(invocation.getArgument(0),
                                                                           invocation.getArgument(1),
                                                                           invocation.getArgument(2),
                                                                           invocation.getArgument(3))))
                                                                                                       .when(eventService)
                                                                                                       .getEventDatePolls(any(),
                                                                                                                          any(),
                                                                                                                          anyLong(),
                                                                                                                          any());
    maskedId = datePoll(0).getId();
    datePoll(1);
    actAs(testuser2Identity);
    Map<String, Long> fewReads = reads(() -> rest.getDatePolls(null, 0, 100, null, null, "UTC", "attendees,conferences", false));

    actAs(testuser1Identity);
    datePoll(2);
    datePoll(3);
    datePoll(4);
    actAs(testuser2Identity);

    assertEquals(fewReads, reads(() -> rest.getDatePolls(null, 0, 100, null, null, "UTC", "attendees,conferences", false)));
    for (String expand : List.of("attendees,conferences", "dateOptions,response")) {
      clearInvocations(attendeeService, conferenceService, remoteEventService);
      List<EventEntity> answered = listed(rest.getDatePolls(null, 0, 100, null, null, "UTC", expand, false));
      assertNoReadEventByEvent();
      verify(attendeeService, never()).getEventAttendeesByEventIds(any());

      EventFilter filter = new EventFilter((List<Long>) null, 0, 100);
      assertEquals(expand,
                   oneByOne(withMasked(agendaEventService.getEventDatePolls(filter, UTC, inviteeId)), expand),
                   answered);
      assertEquals(5, answered.size());
    }
    clearInvocations(conferenceService);
    List<EventEntity> answered = listed(rest.getDatePolls(null, 0, 100, null, null, "UTC", "attendees,conferences", false));
    assertConferencesReadForTheShownEventsOnly(answered);
    assertMaskedShowsNothing(answered);
  }

  /**
   * The search hits, a series among them read as a whole.
   *
   * @throws Exception when the events can't be created or searched
   */
  @Test
  public void theSearchReadsItsAttendeesAndConferencesOnce() throws Exception {
    List<EventSearchResult> hits = new ArrayList<>();
    hits.add(hit(singleEvent(0), false));
    hits.add(hit(seriesAnsweredFromADate(0), true));
    Event masked = singleEvent(1);
    EventSearchResult maskedHit = hit(masked, false);
    maskedHit.setMasked(true);
    maskedId = masked.getId();
    hits.add(maskedHit);
    doReturn(hits).when(eventService).search(any());
    actAs(testuser1Identity);
    Map<String, Long> fewReads = reads(() -> rest.search("x", "UTC", "attendees,conferences", null, null, null, 0, 20));
    Map<String, Long> fewResponseReads = reads(() -> rest.search("x", "UTC", "response", null, null, null, 0, 20));

    for (int i = 2; i < 5; i++) {
      hits.add(hit(singleEvent(i), false));
      hits.add(hit(seriesAnsweredFromADate(i), true));
    }

    assertEquals(fewReads, reads(() -> rest.search("x", "UTC", "attendees,conferences", null, null, null, 0, 20)));
    assertEquals(fewResponseReads, reads(() -> rest.search("x", "UTC", "response", null, null, null, 0, 20)));
    for (String expand : List.of("attendees,conferences", "response", "all")) {
      clearInvocations(attendeeService, conferenceService, remoteEventService);
      List<?> answered = (List<?>) rest.search("x", "UTC", expand, null, null, null, 0, 20).getEntity();
      assertNoReadEventByEvent();

      List<EventSearchResultEntity> expected =
                                             hits.stream()
                                                 .map(hit -> RestUtils.getEventSearchResultEntity(identityManager,
                                                                                                  agendaCalendarService,
                                                                                                  agendaEventService,
                                                                                                  agendaRemoteEventService,
                                                                                                  agendaEventDatePollService,
                                                                                                  agendaEventReminderService,
                                                                                                  agendaEventConferenceService,
                                                                                                  agendaEventAttendeeService,
                                                                                                  hit,
                                                                                                  null,
                                                                                                  UTC,
                                                                                                  List.of(expand.split(","))))
                                                 .collect(Collectors.toList());
      assertEquals(expand, expected, answered);
    }
    clearInvocations(attendeeService, conferenceService);
    List<?> answered = (List<?>) rest.search("x", "UTC", "attendees,conferences", null, null, null, 0, 20).getEntity();
    assertAttendeesReadForTheShownEventsOnly(answered);
    assertConferencesReadForTheShownEventsOnly(answered);
    EventEntity maskedEntity = (EventEntity) answered.get(2);
    assertTrue(maskedEntity.getAttendees() == null || maskedEntity.getAttendees().isEmpty());
    assertTrue(maskedEntity.getConferences() == null || maskedEntity.getConferences().isEmpty());
    List<EventAttendeeEntity> seriesAttendees = ((EventEntity) answered.get(1)).getAttendees();
    assertEquals("the attendee who answered from a date is listed once", 2, seriesAttendees.size());
  }

  /**
   * The changed dates of a series. The service still reads and checks each date
   * on its own; the answer reads their conferences and remote events once, and
   * their attendees once.
   *
   * @throws Exception when the series can't be created or listed
   */
  @Test
  public void theChangedDatesReadTheirAttendeesAndConferencesOnce() throws Exception {
    doAnswer(invocation -> withMasked(agendaEventService.getExceptionalOccurrenceEvents(invocation.getArgument(0),
                                                                                        invocation.getArgument(1),
                                                                                        invocation.getArgument(2))))
                                                                                                                    .when(eventService)
                                                                                                                    .getExceptionalOccurrenceEvents(anyLong(),
                                                                                                                                                    any(),
                                                                                                                                                    anyLong());
    Event series = newEventInstance(firstDay(), firstDay().plusHours(1), false);
    series.getRecurrence().setUntil(firstDay().plusDays(10).toLocalDate());
    long seriesId = createEvent(series, userId, testuser1Identity, testuser2Identity).getId();
    List<ZonedDateTime> dates = occurrenceIds(seriesId);
    maskedId = agendaEventService.saveEventExceptionalOccurrence(seriesId, dates.get(0)).getId();
    agendaEventService.saveEventExceptionalOccurrence(seriesId, dates.get(1));
    actAs(testuser1Identity);
    Callable<Object> list = () -> rest.getEventExceptionalOccurrences(seriesId, "attendees,conferences", "UTC");
    Callable<Object> read = () -> agendaEventService.getExceptionalOccurrenceEvents(seriesId, UTC, userId);
    Map<String, Long> fewListReads = reads(list);
    Map<String, Long> fewServiceReads = reads(read);

    for (int i = 2; i < 6; i++) {
      agendaEventService.saveEventExceptionalOccurrence(seriesId, dates.get(i));
    }

    Map<String, Long> manyListReads = reads(list);
    Map<String, Long> manyServiceReads = reads(read);
    for (String table : TABLES) {
      assertEquals(table,
                   fewListReads.get(table) - fewServiceReads.get(table),
                   manyListReads.get(table) - manyServiceReads.get(table));
    }
    for (String expand : List.of("attendees,conferences", "response", "conferences", "all")) {
      clearInvocations(attendeeService, conferenceService, remoteEventService);
      Object answered = rest.getEventExceptionalOccurrences(seriesId, expand, "UTC").getEntity();
      assertNoReadEventByEvent();

      assertEquals(expand,
                   oneByOne(withMasked(agendaEventService.getExceptionalOccurrenceEvents(seriesId, UTC, userId)),
                            expand),
                   answered);
      assertEquals(6, ((List<?>) answered).size());
    }
    clearInvocations(attendeeService, conferenceService);
    @SuppressWarnings("unchecked")
    List<EventEntity> answered = (List<EventEntity>) rest.getEventExceptionalOccurrences(seriesId,
                                                                                         "attendees,conferences",
                                                                                         "UTC")
                                                         .getEntity();
    assertAttendeesReadForTheShownEventsOnly(answered);
    assertConferencesReadForTheShownEventsOnly(answered);
    assertMaskedShowsNothing(answered);
  }

  private void assertNoReadEventByEvent() throws Exception {
    verify(attendeeService, never()).getEventAttendees(anyLong());
    verify(attendeeService, never()).getSeriesAttendees(anyLong());
    verify(attendeeService, never()).getSeriesAttendee(anyLong(), anyLong());
    verify(conferenceService, never()).getEventConferences(anyLong());
    verify(remoteEventService, never()).findRemoteEvent(anyLong(), anyLong());
  }

  @SuppressWarnings("unchecked")
  private void assertAttendeesReadForTheShownEventsOnly(List<?> answered) throws Exception {
    ArgumentCaptor<Collection<Long>> ids = ArgumentCaptor.forClass(Collection.class);
    verify(attendeeService).getEventAttendeesByEventIds(ids.capture());
    assertEquals(shownIds(answered), new HashSet<>(ids.getValue()));
  }

  @SuppressWarnings("unchecked")
  private void assertConferencesReadForTheShownEventsOnly(List<?> answered) {
    ArgumentCaptor<Collection<Long>> ids = ArgumentCaptor.forClass(Collection.class);
    verify(conferenceService).getEventConferencesByEventIds(ids.capture());
    assertEquals(shownIds(answered), new HashSet<>(ids.getValue()));
  }

  /**
   * @return the events of an answer whose content the reader sees
   */
  private Set<Long> shownIds(List<?> answered) {
    return answered.stream()
                   .map(event -> ((EventEntity) event).getId())
                   .filter(id -> id != maskedId)
                   .collect(Collectors.toSet());
  }

  private void assertMaskedShowsNothing(List<EventEntity> events) {
    EventEntity masked = events.stream().filter(event -> event.getId() == maskedId).findFirst().orElseThrow();
    assertTrue(masked.isMasked());
    assertTrue(masked.getAttendees() == null || masked.getAttendees().isEmpty());
    assertTrue(masked.getConferences() == null || masked.getConferences().isEmpty());
    EventEntity shown = events.stream().filter(event -> event.getId() != maskedId).findFirst().orElseThrow();
    assertFalse(shown.getAttendees().isEmpty());
    assertFalse(shown.getConferences().isEmpty());
  }

  /**
   * Masks one event of a list, as the service masks a private event of a
   * calendar shared for viewing.
   */
  private List<Event> withMasked(List<Event> events) {
    events.stream().filter(event -> event.getId() == maskedId).forEach(event -> {
      event.setVisibility(EventVisibility.PRIVATE);
      Utils.maskForAccess(event, EventAccess.SHARED);
    });
    return events;
  }

  private List<EventEntity> oneByOne(List<Event> events, String expand) {
    return events.stream()
                 .map(event -> RestUtils.getEventEntity(identityManager,
                                                        agendaCalendarService,
                                                        agendaEventService,
                                                        agendaRemoteEventService,
                                                        agendaEventDatePollService,
                                                        agendaEventReminderService,
                                                        agendaEventConferenceService,
                                                        agendaEventAttendeeService,
                                                        event,
                                                        null,
                                                        UTC,
                                                        List.of(expand.split(","))))
                 .collect(Collectors.toList());
  }

  private List<EventEntity> listed(Response response) {
    assertEquals(String.valueOf(response.getEntity()), 200, response.getStatus());
    return ((EventList) response.getEntity()).getEvents();
  }

  /**
   * @return how many statements of a call, on a warm cache, name each table
   */
  private Map<String, Long> reads(Callable<?> call) throws Exception {
    restartTransaction();
    call.call();
    restartTransaction();
    RecordingStatementInspector.start();
    call.call();
    List<RecordingStatementInspector.RecordedStatement> statements = RecordingStatementInspector.stop();
    return TABLES.stream()
                 .collect(Collectors.toMap(table -> table,
                                           table -> statements.stream()
                                                              .filter(statement -> statement.sql()
                                                                                            .toUpperCase()
                                                                                            .contains(table + " "))
                                                              .count()));
  }

  private ZonedDateTime firstDay() {
    return getDate().withZoneSameInstant(ZoneOffset.UTC).plusDays(3);
  }

  private Event singleEvent(int index) throws Exception {
    Event event = newEventInstance(firstDay().plusMinutes(index), firstDay().plusMinutes(index + 30), false);
    event.setRecurrence(null);
    long id = createEvent(event, userId, testuser1Identity, testuser2Identity).getId();
    agendaRemoteEventService.saveRemoteEvent(id,
                                             new RemoteEvent(0,
                                                             id,
                                                             inviteeId,
                                                             "copy-" + id,
                                                             remoteProvider.getId(),
                                                             remoteProvider.getName()),
                                             inviteeId);
    return agendaEventService.getEventById(id);
  }

  /**
   * A daily series whose organiser answered one way, then another from its
   * second date: two rows.
   */
  private Event seriesAnsweredFromADate(int index) throws Exception {
    ZonedDateTime start = firstDay().plusHours(2).plusMinutes(index);
    Event series = newEventInstance(start, start.plusMinutes(30), false);
    series.getRecurrence().setUntil(start.plusDays(3).toLocalDate());
    long seriesId = createEvent(series, userId, testuser1Identity, testuser2Identity).getId();
    List<ZonedDateTime> dates = occurrenceIds(seriesId);
    agendaEventAttendeeService.sendEventResponse(seriesId, userId, EventAttendeeResponse.DECLINED);
    agendaEventAttendeeService.sendUpcomingEventResponse(seriesId, dates.get(1), userId, EventAttendeeResponse.ACCEPTED);
    assertEquals(2, agendaEventAttendeeService.getEventAttendees(seriesId).getEventAttendees(userId).size());
    return agendaEventService.getEventById(seriesId);
  }

  private List<ZonedDateTime> occurrenceIds(long seriesId) {
    Event stored = agendaEventService.getEventById(seriesId);
    ZonedDateTime start = stored.getStart();
    return agendaEventService.getEventOccurrencesInPeriod(stored, start.minusDays(1), start.plusDays(10), stored.getTimeZoneId(), 0)
                             .stream()
                             .map(occurrence -> occurrence.getOccurrence().getId())
                             .toList();
  }

  private Event datePoll(int index) throws Exception {
    ZonedDateTime start = firstDay().plusDays(2).plusMinutes(index);
    Event poll = newEventInstance(start, start.plusDays(1), false);
    poll.setRecurrence(null);
    return agendaEventService.createEvent(poll,
                                          new ArrayList<>(List.of(new EventAttendee(0,
                                                                                    inviteeId,
                                                                                    EventAttendeeResponse.NEEDS_ACTION))),
                                          new ArrayList<>(List.of(new EventConference(0,
                                                                                      0,
                                                                                      "web",
                                                                                      "https://host/poll" + index,
                                                                                      null,
                                                                                      null,
                                                                                      null))),
                                          new ArrayList<>(),
                                          new ArrayList<>(List.of(dateOption(start), dateOption(start.plusDays(1)))),
                                          null,
                                          true,
                                          userId);
  }

  private EventDateOption dateOption(ZonedDateTime start) {
    return new EventDateOption(0, 0, start, start.plusHours(1), false, false, null);
  }

  private EventSearchResult hit(Event event, boolean recurrent) {
    EventSearchResult hit = new EventSearchResult();
    hit.setId(event.getId());
    hit.setCalendarId(event.getCalendarId());
    hit.setStart(event.getStart());
    hit.setEnd(event.getEnd());
    hit.setTimeZoneId(ZoneOffset.UTC);
    hit.setRecurrent(recurrent);
    return hit;
  }

  private void actAs(Identity identity) {
    ConversationState.setCurrent(new ConversationState(new org.exoplatform.services.security.Identity(identity.getRemoteId())));
  }
}
