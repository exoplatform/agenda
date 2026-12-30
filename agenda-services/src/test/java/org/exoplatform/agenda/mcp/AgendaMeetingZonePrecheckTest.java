/**
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.exoplatform.agenda.mcp;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.manager.IdentityManager;

import io.meeds.social.timezone.service.UserTimeZoneService;

/** The assistant corrects a meeting's times before anybody sees a card. */
class AgendaMeetingZonePrecheckTest {

  private static final String       WRONG  = "2027-04-12T10:00:00+01:00";

  private static final String       RIGHT  = "2027-04-12T10:00:00+02:00";

  private final Event               event  = new Event();

  private AgendaEventService        agendaEventService;

  private UserTimeZoneService       userTimeZoneService;

  private AgendaMeetingZonePrecheck precheck;

  @BeforeEach
  void setUp() {
    agendaEventService = mock(AgendaEventService.class);
    userTimeZoneService = mock(UserTimeZoneService.class);
    IdentityManager identityManager = mock(IdentityManager.class);
    Identity identity = mock(Identity.class);
    when(identity.getIdentityId()).thenReturn(7L);
    when(identityManager.getOrCreateUserIdentity("mary")).thenReturn(identity);
    when(userTimeZoneService.getUserTimeZone("mary")).thenReturn("Europe/Paris");
    event.setTimeZoneId(ZoneOffset.UTC);
    when(agendaEventService.getEventById(12L)).thenReturn(event);
    when(agendaEventService.canUpdateEvent(event, 7L)).thenReturn(true);
    precheck = new AgendaMeetingZonePrecheck(new AgendaMeetingZone(userTimeZoneService), agendaEventService, identityManager);
  }

  @Test
  void onlyTheToolsThatWriteTimesAreChecked() {
    assertTrue(precheck.supports("create_agenda_event"));
    assertTrue(precheck.supports("update_agenda_event"));
    assertTrue(precheck.supports("create_date_poll"));
    assertFalse(precheck.supports("get_agenda_events"));
    assertFalse(precheck.supports(null));
  }

  @Test
  void aStartOrAnEndOfAnotherSeasonIsGivenBack() {
    assertTrue(refusal("create_agenda_event", Map.of("start", WRONG, "end", RIGHT)).contains(RIGHT));
    assertTrue(refusal("create_agenda_event", Map.of("start", RIGHT, "end", WRONG)).contains(RIGHT));
    assertTrue(refusal("update_agenda_event", Map.of("eventId", "12", "start", WRONG)).contains(RIGHT));
    assertAccepted("create_agenda_event", Map.of("start", RIGHT, "end", RIGHT));
    assertAccepted("update_agenda_event", Map.of("eventId", 12L, "summary", "New title"));
  }

  @Test
  void everySlotOfAPollIsRead() {
    String text = refusal("create_date_poll",
                          Map.of("proposedSlots",
                                 List.of(RIGHT + "|" + "2027-04-12T11:00:00+01:00", "2027-04-13T10:00:00+01:00 | 2027-04-13T11:00:00+02:00")));
    assertTrue(text.contains("'2027-04-12T11:00:00+01:00'") && text.contains("write 2027-04-13T10:00:00+02:00"), text);
    assertAccepted("create_date_poll", Map.of("proposedSlots", List.of("not a slot")));
    assertAccepted("create_date_poll", Map.of());
  }

  @Test
  void onlyARepeatedMeetingNeedsAZone() {
    when(userTimeZoneService.getUserTimeZone("mary")).thenReturn(null);
    assertAccepted("create_agenda_event", Map.of("start", WRONG));
    assertTrue(refusal("create_agenda_event", Map.of("start", RIGHT, "recurrenceFrequency", "WEEKLY")).contains("which city"));
    assertTrue(refusal("update_agenda_event", Map.of("eventId", 12L, "recurrenceFrequency", "WEEKLY")).contains("which city"));
  }

  @Test
  void aSeriesOneOfItsDatesAndAMeetingWithAZoneKeepTheirs() {
    when(userTimeZoneService.getUserTimeZone("mary")).thenReturn(null);
    Map<String, Object> repeat = Map.of("eventId", 12L, "recurrenceFrequency", "DAILY");
    event.setTimeZoneId(ZoneId.of("UTC"));
    assertTrue(refusal("update_agenda_event", repeat).contains("which city"));
    event.setTimeZoneId(ZoneId.of("Asia/Tokyo"));
    assertAccepted("update_agenda_event", repeat);
    event.setTimeZoneId(ZoneOffset.UTC);
    event.setParentId(3L);
    assertAccepted("update_agenda_event", repeat);
    event.setParentId(0L);
    event.setRecurrence(new EventRecurrence());
    assertAccepted("update_agenda_event", repeat);
  }

  @Test
  void anAllDayMeetingHasNoHour() {
    event.setAllDay(true);
    assertAccepted("update_agenda_event", Map.of("eventId", 12L, "start", WRONG, "recurrenceFrequency", "WEEKLY"));
  }

  @Test
  void anEventTheUserMayNotEditIsLeftToTheTool() {
    assertAccepted("update_agenda_event", Map.of("start", WRONG));
    assertAccepted("update_agenda_event", Map.of("eventId", 13L, "start", WRONG));
    when(agendaEventService.canUpdateEvent(event, 7L)).thenReturn(false);
    assertAccepted("update_agenda_event", Map.of("eventId", 12L, "start", WRONG));
    when(agendaEventService.getEventById(14L)).thenThrow(new IllegalArgumentException("engine text"));
    assertAccepted("update_agenda_event", Map.of("eventId", 14L, "start", WRONG));
  }

  private String refusal(String tool, Map<String, Object> arguments) {
    return assertThrows(IllegalArgumentException.class, () -> precheck.check(tool, new HashMap<>(arguments), "mary")).getMessage();
  }

  private void assertAccepted(String tool, Map<String, Object> arguments) {
    assertDoesNotThrow(() -> precheck.check(tool, new HashMap<>(arguments), "mary"));
  }

}
