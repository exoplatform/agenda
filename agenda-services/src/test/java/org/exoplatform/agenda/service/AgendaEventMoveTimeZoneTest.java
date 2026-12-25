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
package org.exoplatform.agenda.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendeeList;
import org.exoplatform.agenda.search.AgendaSearchConnector;
import org.exoplatform.agenda.storage.AgendaEventStorage;
import org.exoplatform.services.listener.ListenerService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.core.space.spi.SpaceService;
import org.exoplatform.social.metadata.MetadataService;

/**
 * The moment a meeting is saved at when a change of its fields moves it: a time
 * given with its offset is that moment, one given without is a time of day in
 * the meeting's zone (EXO-98380).
 */
class AgendaEventMoveTimeZoneTest {

  private static final long          EVENT = 7;

  private static final long          OWNER = 3;

  private static final ZoneId        PARIS = ZoneId.of("Europe/Paris");

  private AgendaEventStorage         eventStorage;

  private AgendaEventServiceImpl     eventService;

  /** A meeting of 28 December, 14:00 to 15:00 in Paris, in its owner's own calendar. */
  @BeforeEach
  void setUp() {
    Identity owner = new Identity(OrganizationIdentityProvider.NAME, "owner");
    owner.setId(String.valueOf(OWNER));
    owner.setEnable(true);
    IdentityManager identityManager = mock(IdentityManager.class);
    when(identityManager.getIdentity(anyString())).thenReturn(owner);
    AgendaCalendarService calendarService = mock(AgendaCalendarService.class);
    Calendar calendar = new Calendar();
    calendar.setId(100);
    calendar.setOwnerId(OWNER);
    when(calendarService.getCalendarById(100)).thenReturn(calendar);
    AgendaEventAttendeeService attendeeService = mock(AgendaEventAttendeeService.class);
    when(attendeeService.getEventAttendees(anyLong())).thenReturn(new EventAttendeeList(List.of()));
    eventStorage = mock(AgendaEventStorage.class);
    when(eventStorage.getEventById(EVENT)).thenAnswer(invocation -> meeting());
    when(eventStorage.updateEvent(any())).thenAnswer(invocation -> invocation.getArgument(0));
    eventService = new AgendaEventServiceImpl(calendarService,
                                              attendeeService,
                                              mock(AgendaEventConferenceService.class),
                                              mock(AgendaEventReminderService.class),
                                              mock(AgendaRemoteEventService.class),
                                              mock(AgendaEventDatePollService.class),
                                              mock(AgendaSearchConnector.class),
                                              eventStorage,
                                              identityManager,
                                              mock(SpaceService.class),
                                              mock(ListenerService.class),
                                              mock(MetadataService.class));
  }

  /** A time in UTC, with a Z, is that moment. */
  @Test
  void aTimeInUtcIsThatMoment() throws Exception {
    assertMovedTo("2026-12-28T13:30:00Z", "2026-12-28T14:30:00Z", move("2026-12-28T13:30:00Z", "2026-12-28T14:30:00Z"));
  }

  /** A time with another zone's offset is that moment, its milliseconds given or not. */
  @Test
  void aTimeOfAnotherZoneIsThatMoment() throws Exception {
    assertMovedTo("2026-12-28T12:00:00Z",
                  "2026-12-28T13:00:00Z",
                  move("2026-12-28T21:00:00+09:00", "2026-12-28T22:00:00.000+09:00"));
  }

  /** A time with the meeting's own offset stays right. */
  @Test
  void aTimeOfTheMeetingsZoneIsThatMoment() throws Exception {
    assertMovedTo("2026-12-28T15:00:00Z",
                  "2026-12-28T16:00:00Z",
                  move("2026-12-28T16:00:00+01:00", "2026-12-28T17:00:00+01:00"));
  }

  /** A time without an offset is a time of day in the meeting's zone. */
  @Test
  void aTimeWithoutAnOffsetIsOfTheMeetingsZone() throws Exception {
    assertMovedTo("2026-12-28T15:00:00Z", "2026-12-28T16:00:00Z", move("2026-12-28T16:00:00", "2026-12-28T17:00:00"));
  }

  /** The calendar page sends the reader's zone after the times it gives in it. */
  @Test
  void aTimeWithoutAnOffsetIsOfTheZoneGivenWithIt() throws Exception {
    Map<String, List<String>> fields = move("2026-12-28T21:00:00", "2026-12-28T22:00:00");
    fields.put("timeZoneId", List.of("Asia/Tokyo"));
    Event saved = assertMovedTo("2026-12-28T12:00:00Z", "2026-12-28T13:00:00Z", fields);
    assertEquals(ZoneId.of("Asia/Tokyo"), saved.getTimeZoneId());
  }

  /** A whole day stays the day written, whatever the offset. */
  @Test
  void aWholeDayKeepsTheDayWritten() throws Exception {
    Event day = meeting();
    day.setAllDay(true);
    when(eventStorage.getEventById(EVENT)).thenReturn(day);
    Event saved = assertMovedTo("2026-12-29T00:00:00Z",
                                "2026-12-30T00:00:00Z",
                                move("2026-12-29T00:00:00+09:00", "2026-12-30T00:00:00+09:00"));
    assertEquals(LocalDate.of(2026, 12, 29), saved.getStart().toLocalDate());
  }

  private Event assertMovedTo(String start, String end, Map<String, List<String>> fields) throws Exception {
    eventService.updateEventFields(EVENT, fields, false, false, OWNER);
    ArgumentCaptor<Event> written = ArgumentCaptor.forClass(Event.class);
    verify(eventStorage).updateEvent(written.capture());
    assertEquals(Instant.parse(start), written.getValue().getStart().toInstant());
    assertEquals(Instant.parse(end), written.getValue().getEnd().toInstant());
    return written.getValue();
  }

  private static Map<String, List<String>> move(String start, String end) {
    Map<String, List<String>> fields = new LinkedHashMap<>();
    fields.put("start", List.of(start));
    fields.put("end", List.of(end));
    return fields;
  }

  private static Event meeting() {
    Event event = new Event();
    event.setId(EVENT);
    event.setCalendarId(100);
    event.setCreatorId(OWNER);
    event.setSummary("Vendor sync");
    event.setStatus(EventStatus.CONFIRMED);
    event.setTimeZoneId(PARIS);
    event.setStart(ZonedDateTime.of(2026, 12, 28, 14, 0, 0, 0, PARIS));
    event.setEnd(ZonedDateTime.of(2026, 12, 28, 15, 0, 0, 0, PARIS));
    return event;
  }
}
