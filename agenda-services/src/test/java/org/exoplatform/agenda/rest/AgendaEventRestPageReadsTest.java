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
package org.exoplatform.agenda.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.ws.rs.core.Response;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventAttendeeList;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.model.EventFilter;
import org.exoplatform.agenda.model.EventOccurrence;
import org.exoplatform.agenda.model.RemoteEvent;
import org.exoplatform.agenda.rest.model.EventEntity;
import org.exoplatform.agenda.rest.model.EventList;
import org.exoplatform.agenda.service.AgendaCalendarService;
import org.exoplatform.agenda.service.AgendaEventAttendeeService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventDatePollService;
import org.exoplatform.agenda.service.AgendaEventReminderService;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.agenda.service.AgendaRemoteEventService;
import org.exoplatform.agenda.util.RestUtils;
import org.exoplatform.services.security.ConversationState;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.manager.IdentityManager;

/**
 * Pins the reads of the event listing for a page holding single events, two
 * computed occurrences of a series and an exceptional occurrence of it: the
 * conferences and remote events are asked once for the page, the attendees are
 * the ones the event read handed back, and each event shows its own.
 */
class AgendaEventRestPageReadsTest {

  private static final long             USER        = 7L;

  private static final long             SERIES      = 5L;

  private static final long             EXCEPTIONAL = 6L;

  private static final long             MASKED      = 9L;

  private static final ZonedDateTime    START       = ZonedDateTime.of(2026, 10, 5, 9, 0, 0, 0, ZoneOffset.UTC);

  private AgendaEventAttendeeService    attendeeService;

  private AgendaEventConferenceService  conferenceService;

  private AgendaRemoteEventService      remoteEventService;

  private AgendaEventRest               rest;

  private IdentityManager               identityManager;

  @BeforeEach
  void setUp() throws Exception {
    AgendaEventService eventService = Mockito.mock(AgendaEventService.class);
    attendeeService = Mockito.mock(AgendaEventAttendeeService.class);
    conferenceService = Mockito.mock(AgendaEventConferenceService.class);
    remoteEventService = Mockito.mock(AgendaRemoteEventService.class);
    identityManager = Mockito.mock(IdentityManager.class);
    Identity user = Mockito.mock(Identity.class);
    when(user.getId()).thenReturn(String.valueOf(USER));
    when(identityManager.getOrCreateIdentity(OrganizationIdentityProvider.NAME, "john")).thenReturn(user);

    List<Event> events = List.of(event(1, 0, null),
                                 event(2, 0, null),
                                 event(0, SERIES, START.plusDays(1)),
                                 event(0, SERIES, START.plusDays(2)),
                                 event(EXCEPTIONAL, SERIES, START.plusDays(3)),
                                 masked(event(MASKED, 0, null)));
    when(eventService.getEventById(SERIES)).thenAnswer(invocation -> event(SERIES, 0, null));
    when(eventService.getEvents(any(EventFilter.class), any(ZoneId.class), anyLong(), any())).thenAnswer(invocation -> {
      Map<Long, EventAttendeeList> attendees = invocation.getArgument(3);
      for (long eventId : List.of(1L, 2L, SERIES, EXCEPTIONAL)) {
        attendees.put(eventId,
                      new EventAttendeeList(List.of(attendee(eventId * 10, eventId, USER),
                                                    attendee(eventId * 10 + 1, eventId, 8))));
      }
      return events;
    });

    Map<Long, List<EventConference>> conferences = new HashMap<>();
    Map<Long, RemoteEvent> remoteEvents = new HashMap<>();
    for (long eventId : List.of(1L, 2L, SERIES, EXCEPTIONAL)) {
      conferences.put(eventId, List.of(new EventConference(eventId, eventId, "manual", "https://host/" + eventId, null, null, null)));
      remoteEvents.put(eventId, new RemoteEvent(eventId, eventId, USER, "remote-" + eventId, 1, "agenda.test"));
    }
    // As the service answers: an entry for each requested event, null without a
    // remote event
    remoteEvents.put(MASKED, null);
    when(conferenceService.getEventConferencesByEventIds(any())).thenReturn(conferences);
    when(remoteEventService.findRemoteEventsByEventIds(any(), anyLong())).thenReturn(remoteEvents);

    rest = new AgendaEventRest(identityManager,
                               null,
                               Mockito.mock(AgendaCalendarService.class),
                               eventService,
                               conferenceService,
                               remoteEventService,
                               Mockito.mock(AgendaEventDatePollService.class),
                               Mockito.mock(AgendaEventReminderService.class),
                               attendeeService,
                               null);
    ConversationState.setCurrent(new ConversationState(new org.exoplatform.services.security.Identity("john")));
  }

  @AfterEach
  void tearDown() {
    ConversationState.setCurrent(null);
  }

  /**
   * The page is filled from one read per kind.
   */
  @Test
  void aPageOfEventsAsksEachServiceOnce() {
    List<EventEntity> events = list("attendees,conferences");

    verify(conferenceService).getEventConferencesByEventIds(List.of(1L, 2L, SERIES, EXCEPTIONAL));
    verify(remoteEventService).findRemoteEventsByEventIds(List.of(1L, 2L, SERIES, EXCEPTIONAL, MASKED), USER);
    verify(conferenceService, never()).getEventConferences(anyLong());
    verify(remoteEventService, never()).findRemoteEvent(anyLong(), anyLong());
    verify(attendeeService, never()).getEventAttendees(anyLong());

    assertEquals(6, events.size());
    // A masked event shows no attendee and no conference, and its conferences
    // are not read
    assertTrue(events.get(5).getAttendees() == null || events.get(5).getAttendees().isEmpty());
    assertTrue(events.get(5).getConferences() == null || events.get(5).getConferences().isEmpty());
    assertShows(events.get(0), 1, "remote-1");
    assertShows(events.get(1), 2, "remote-2");
    // A computed occurrence shows the series' attendees and conference, and
    // the series' remote event on its parent only
    for (EventEntity occurrence : events.subList(2, 4)) {
      assertEquals(2, occurrence.getAttendees().size());
      assertEquals("https://host/" + SERIES, occurrence.getConferences().get(0).getUrl());
      assertEquals(null, occurrence.getRemoteId());
      assertEquals("remote-" + SERIES, occurrence.getParent().getRemoteId());
    }
    // An exceptional occurrence shows its own
    assertShows(events.get(4), EXCEPTIONAL, "remote-" + EXCEPTIONAL);
    assertEquals("remote-" + SERIES, events.get(4).getParent().getRemoteId());
  }

  /**
   * With the response only, each event shows the reader's own attendee row,
   * from the rows handed back.
   */
  @Test
  void theResponseExpandShowsTheReadersRowOnly() {
    List<EventEntity> events = list("response");

    assertEquals(List.of(10L), events.get(0).getAttendees().stream().map(attendee -> attendee.getId()).toList());
    assertEquals(EventAttendeeResponse.ACCEPTED, events.get(0).getAttendees().get(0).getResponse());
    verify(attendeeService, never()).getEventAttendees(anyLong());
    verify(conferenceService, never()).getEventConferencesByEventIds(any());
  }

  /**
   * A masked occurrence takes nothing from the series' attendees an earlier
   * fill kept.
   */
  @Test
  void aMaskedOccurrenceTakesNoAttendeeOfItsSeries() {
    EventEntity series = new EventEntity();
    series.setId(SERIES);
    EventEntity occurrence = new EventEntity();
    occurrence.setParent(series);
    occurrence.setMasked(true);
    Map<Long, EventAttendeeList> attendeesBySeries = new HashMap<>();
    attendeesBySeries.put(SERIES, new EventAttendeeList(List.of(attendee(1, SERIES, USER))));

    RestUtils.fillAttendees(identityManager,
                            attendeeService,
                            occurrence,
                            START,
                            attendeesBySeries,
                            0,
                            Map.of());

    assertTrue(occurrence.getAttendees() == null || occurrence.getAttendees().isEmpty());
  }

  private void assertShows(EventEntity event, long eventId, String remoteId) {
    assertEquals(List.of(eventId * 10, eventId * 10 + 1),
                 event.getAttendees().stream().map(attendee -> attendee.getId()).toList());
    assertEquals("https://host/" + eventId, event.getConferences().get(0).getUrl());
    assertEquals(remoteId, event.getRemoteId());
  }

  private List<EventEntity> list(String expand) {
    Response response = rest.getEvents(null,
                                       USER,
                                       expand,
                                       "2026-10-05T00:00:00Z",
                                       "2026-10-12T00:00:00Z",
                                       "UTC",
                                       0,
                                       null,
                                       null,
                                       null,
                                       false);
    assertEquals(200, response.getStatus());
    return ((EventList) response.getEntity()).getEvents();
  }

  private static EventAttendee attendee(long id, long eventId, long identityId) {
    return new EventAttendee(id, eventId, identityId, null, null, EventAttendeeResponse.ACCEPTED, null);
  }

  private static Event masked(Event event) {
    event.setMasked(true);
    return event;
  }

  private static Event event(long id, long parentId, ZonedDateTime occurrenceId) {
    Event event = new Event();
    event.setId(id);
    event.setParentId(parentId);
    event.setTimeZoneId(ZoneOffset.UTC);
    event.setStart(START);
    event.setEnd(START.plusHours(1));
    if (occurrenceId != null) {
      event.setOccurrence(new EventOccurrence(occurrenceId));
    }
    return event;
  }

}
