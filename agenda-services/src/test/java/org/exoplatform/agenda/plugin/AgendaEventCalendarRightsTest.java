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
package org.exoplatform.agenda.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Modifier;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.stereotype.Service;

import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.service.AgendaCalendarService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.webconferencing.EventCalendarRights;

/**
 * The agenda says to web conferencing who may create the events of a user's
 * calendars, who may edit an event and what links the web conferences of an
 * event hold: a failure of the agenda is read as no right and no link
 * (EXO-91690).
 */
class AgendaEventCalendarRightsTest {

  private AgendaCalendarService        calendarService;

  private AgendaEventService           eventService;

  private AgendaEventConferenceService conferenceService;

  @BeforeEach
  void setUp() {
    calendarService = mock(AgendaCalendarService.class);
    eventService = mock(AgendaEventService.class);
    conferenceService = mock(AgendaEventConferenceService.class);
  }

  @Test
  void testUserMayCreateEventsWhenOneCalendarOfTheOwnerLetsThem() {
    Calendar subscribed = calendar(11, false);
    Calendar personal = calendar(12, false);
    when(calendarService.getCalendarIdsByOwnerId(5)).thenReturn(List.of(11L, 12L));
    when(calendarService.getCalendarById(11)).thenReturn(subscribed);
    when(calendarService.getCalendarById(12)).thenReturn(personal);
    when(eventService.canCreateEvent(personal, 7)).thenReturn(true);

    assertTrue(rights().canCreateEventIn(5, 7));
    assertFalse(rights().canCreateEventIn(5, 8));
  }

  @Test
  void testDeletedOrMissingCalendarGivesNoRight() {
    Calendar deleted = calendar(11, true);
    when(calendarService.getCalendarIdsByOwnerId(5)).thenReturn(List.of(11L, 12L));
    when(calendarService.getCalendarById(11)).thenReturn(deleted);
    when(eventService.canCreateEvent(deleted, 7)).thenReturn(true);

    assertFalse(rights().canCreateEventIn(5, 7));
    verify(eventService, never()).canCreateEvent(deleted, 7);
  }

  @Test
  void testOwnerWithoutCalendarGivesNoRight() {
    when(calendarService.getCalendarIdsByOwnerId(5)).thenReturn(List.of());

    assertFalse(rights().canCreateEventIn(5, 7));
  }

  @Test
  void testFailureOfTheAgendaIsReadAsNoRight() {
    Calendar personal = calendar(12, false);
    when(calendarService.getCalendarIdsByOwnerId(5)).thenReturn(List.of(12L));
    when(calendarService.getCalendarById(12)).thenReturn(personal);
    when(eventService.canCreateEvent(personal, 7)).thenThrow(new IllegalStateException("User with id 7 wasn't found"));

    assertFalse(rights().canCreateEventIn(5, 7));
  }

  @Test
  void testUserMayEditAnEventOfTheOwnerWhenTheAgendaLetsThemUpdateIt() {
    Calendar personal = calendar(12, false);
    Event event = event(42, 12);
    when(eventService.getEventById(42)).thenReturn(event);
    when(calendarService.getCalendarById(12)).thenReturn(personal);
    when(eventService.canUpdateEvent(event, 7)).thenReturn(true);

    assertTrue(rights().canUpdateEvent(42, 5, 7));
    assertFalse(rights().canUpdateEvent(42, 5, 8));
  }

  @Test
  void testEventOfAnotherOwnerOrOfADeletedCalendarGivesNoEditRight() {
    Calendar deleted = calendar(12, true);
    Calendar other = calendar(13, false);
    other.setOwnerId(6);
    Event inDeleted = event(42, 12);
    Event ofOther = event(43, 13);
    when(eventService.getEventById(42)).thenReturn(inDeleted);
    when(eventService.getEventById(43)).thenReturn(ofOther);
    when(calendarService.getCalendarById(12)).thenReturn(deleted);
    when(calendarService.getCalendarById(13)).thenReturn(other);
    when(eventService.canUpdateEvent(any(), anyLong())).thenReturn(true);

    assertFalse(rights().canUpdateEvent(42, 5, 7));
    assertFalse(rights().canUpdateEvent(43, 5, 7));
    assertFalse(rights().canUpdateEvent(44, 5, 7));
  }

  @Test
  void testFailureOfTheAgendaIsReadAsNoEditRight() {
    when(eventService.getEventById(42)).thenThrow(new IllegalStateException("broken"));

    assertFalse(rights().canUpdateEvent(42, 5, 7));
  }

  @Test
  void testConferenceLinksOfTheEventAreTheOnesTheAgendaHolds() {
    when(conferenceService.getEventConferences(42)).thenReturn(List.of(conference("https://meet.example/other"),
                                                                       conference(null),
                                                                       conference("https://site/jitsi/meet/g_5-abc?inviteId=x")));

    assertEquals(List.of("https://meet.example/other", "https://site/jitsi/meet/g_5-abc?inviteId=x"),
                 rights().eventConferenceUrls(42));
    assertTrue(rights().eventConferenceUrls(43).isEmpty());
  }

  @Test
  void testFailureOfTheAgendaIsReadAsNoLink() {
    when(conferenceService.getEventConferences(42)).thenThrow(new IllegalStateException("broken"));

    assertTrue(rights().eventConferenceUrls(42).isEmpty());
  }

  @Test
  void testBeanExistsOnlyWithWebConferencingOnTheClasspath() {
    ApplicationContextRunner runner = new ApplicationContextRunner().withBean(AgendaCalendarService.class, () -> calendarService)
                                                                    .withBean(AgendaEventService.class, () -> eventService)
                                                                    .withBean(AgendaEventConferenceService.class,
                                                                              () -> conferenceService)
                                                                    .withUserConfiguration(AgendaEventCalendarRights.class);

    runner.run(context -> assertEquals(1, context.getBeansOfType(EventCalendarRights.class).size()));
    new ApplicationContextRunner().withClassLoader(new FilteredClassLoader("org.exoplatform.webconferencing"))
                                  .withUserConfiguration(AgendaEventCalendarRights.class)
                                  .run(context -> {
                                    assertNull(context.getStartupFailure());
                                    assertTrue(context.getBeansOfType(EventCalendarRights.class).isEmpty());
                                  });
  }

  /**
   * The Kernel bridge exports to the Kernel, and so to web conferencing's lookup, only the beans whose class carries
   * {@code @Service}, under a name no other context holds, and the bean is proxied for its export, so it must not be
   * final. A {@code @Component} bean, an unnamed bean or a final class still passes the context runner above but is
   * never found by web conferencing, which then reads no right at all.
   */
  @Test
  void testBeanIsExportedToTheKernelAndCanBeProxied() {
    Service service = AgendaEventCalendarRights.class.getAnnotation(Service.class);

    assertNotNull(service);
    assertEquals("agendaEventCalendarRights", service.value());
    assertFalse(Modifier.isFinal(AgendaEventCalendarRights.class.getModifiers()));
  }

  private static EventConference conference(String url) {
    EventConference conference = new EventConference();
    conference.setUrl(url);
    return conference;
  }

  private static Event event(long id, long calendarId) {
    Event event = new Event();
    event.setId(id);
    event.setCalendarId(calendarId);
    return event;
  }

  private EventCalendarRights rights() {
    return new AgendaEventCalendarRights(calendarService, eventService, conferenceService);
  }

  private static Calendar calendar(long id, boolean deleted) {
    Calendar calendar = new Calendar();
    calendar.setId(id);
    calendar.setOwnerId(5);
    calendar.setDeleted(deleted);
    return calendar;
  }
}
