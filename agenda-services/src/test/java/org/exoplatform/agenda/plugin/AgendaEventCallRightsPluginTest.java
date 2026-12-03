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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.stereotype.Service;

import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.service.AgendaCalendarService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.webconferencing.EventCallRightsPlugin;

/**
 * The agenda says who may create the events of a user's calendars, who may edit an event and what links the web
 * conferences of an event have, to the web conferencing add-on's call of a personal event.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgendaEventCallRightsPluginTest {

  @Mock
  private AgendaCalendarService        calendarService;

  @Mock
  private AgendaEventService           eventService;

  @Mock
  private AgendaEventConferenceService conferenceService;

  @InjectMocks
  private AgendaEventCallRightsPlugin  plugin;

  @Test
  void testPluginIsExportedByTheKernelBridgeOnlyWhenTheWebConferencingAddonIsThere() {
    // the bridge exports a bean whose class carries @Service directly, and the class must load without the add-on
    assertNotNull(AgendaEventCallRightsPlugin.class.getAnnotation(Service.class));
    assertEquals(EventCallRightsPlugin.class,
                 AgendaEventCallRightsPlugin.class.getAnnotation(ConditionalOnClass.class).value()[0]);
    assertTrue(EventCallRightsPlugin.class.isAssignableFrom(AgendaEventCallRightsPlugin.class));
  }

  @Test
  void testUserMayCreateEventsWhenOneCalendarOfTheOwnerLetsThem() {
    Calendar subscribed = calendar(11, false);
    Calendar personal = calendar(12, false);
    when(calendarService.getCalendarIdsByOwnerId(5)).thenReturn(List.of(11L, 12L));
    when(calendarService.getCalendarById(11)).thenReturn(subscribed);
    when(calendarService.getCalendarById(12)).thenReturn(personal);
    when(eventService.canCreateEvent(personal, 7)).thenReturn(true);

    assertTrue(plugin.canCreateEventIn(5, 7));
    assertFalse(plugin.canCreateEventIn(5, 8));
  }

  @Test
  void testDeletedOrMissingCalendarGivesNoRight() {
    Calendar deleted = calendar(11, true);
    when(calendarService.getCalendarIdsByOwnerId(5)).thenReturn(List.of(11L, 12L));
    when(calendarService.getCalendarById(11)).thenReturn(deleted);

    assertFalse(plugin.canCreateEventIn(5, 7));
    verify(eventService, never()).canCreateEvent(deleted, 7);
  }

  @Test
  void testOwnerWithoutCalendarGivesNoRight() {
    when(calendarService.getCalendarIdsByOwnerId(5)).thenReturn(List.of());

    assertFalse(plugin.canCreateEventIn(5, 7));
  }

  @Test
  void testFailureOfTheAgendaIsReadAsNoCreateRight() {
    Calendar personal = calendar(12, false);
    when(calendarService.getCalendarIdsByOwnerId(5)).thenReturn(List.of(12L));
    when(calendarService.getCalendarById(12)).thenReturn(personal);
    when(eventService.canCreateEvent(personal, 7)).thenThrow(new IllegalStateException("User with id 7 wasn't found"));

    assertFalse(plugin.canCreateEventIn(5, 7));
  }

  @Test
  void testUserMayEditAnEventOfTheOwnerWhenTheAgendaLetsThemUpdateIt() {
    Calendar personal = calendar(12, false);
    Event event = event(42, 12);
    when(eventService.getEventById(42)).thenReturn(event);
    when(calendarService.getCalendarById(12)).thenReturn(personal);
    when(eventService.canUpdateEvent(event, 7)).thenReturn(true);

    assertTrue(plugin.canUpdateEvent(42, 5, 7));
    assertFalse(plugin.canUpdateEvent(42, 5, 8));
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

    assertFalse(plugin.canUpdateEvent(42, 5, 7));
    assertFalse(plugin.canUpdateEvent(43, 5, 7));
    assertFalse(plugin.canUpdateEvent(44, 5, 7));
  }

  @Test
  void testFailureOfTheAgendaIsReadAsNoEditRight() {
    when(eventService.getEventById(42)).thenThrow(new IllegalStateException("broken"));

    assertFalse(plugin.canUpdateEvent(42, 5, 7));
  }

  @Test
  void testEventConferenceUrlsAreTheLinksOfItsWebConferences() {
    when(conferenceService.getEventConferences(42)).thenReturn(List.of(conference("https://meet.example/other"),
                                                                       conference(null),
                                                                       conference("https://site/jitsi/meet/g_5-abc?inviteId=x")));

    assertEquals(List.of("https://meet.example/other", "https://site/jitsi/meet/g_5-abc?inviteId=x"),
                 plugin.eventConferenceUrls(42));
  }

  @Test
  void testEventWithoutConferenceOrWithAFailingAgendaHasNoUrl() {
    when(conferenceService.getEventConferences(43)).thenReturn(null);
    when(conferenceService.getEventConferences(44)).thenThrow(new IllegalStateException("broken"));

    assertTrue(plugin.eventConferenceUrls(43).isEmpty());
    assertTrue(plugin.eventConferenceUrls(44).isEmpty());
    assertTrue(plugin.eventConferenceUrls(45).isEmpty());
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

  private static Calendar calendar(long id, boolean deleted) {
    Calendar calendar = new Calendar();
    calendar.setId(id);
    calendar.setOwnerId(5);
    calendar.setDeleted(deleted);
    return calendar;
  }
}
