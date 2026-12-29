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

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.manager.IdentityManager;

/** A date poll is refused a new start or end before the approval card. */
class AgendaDatePollMovePrecheckTest {

  private static final ZonedDateTime START = ZonedDateTime.of(2027, 3, 1, 9, 0, 0, 0, ZoneOffset.UTC);

  private AgendaEventService         agendaEventService;

  private AgendaDatePollMovePrecheck precheck;

  private Event                      event;

  @BeforeEach
  void setUp() throws Exception {
    agendaEventService = mock(AgendaEventService.class);
    IdentityManager identityManager = mock(IdentityManager.class);
    Identity identity = mock(Identity.class);
    when(identity.getIdentityId()).thenReturn(7L);
    when(identityManager.getOrCreateUserIdentity("mary")).thenReturn(identity);
    event = new Event();
    event.setId(12L);
    event.setStatus(EventStatus.TENTATIVE);
    event.setStart(START);
    event.setEnd(START.plusHours(1));
    when(agendaEventService.getEventById(12L, ZoneOffset.UTC, 7L)).thenReturn(event);
    precheck = new AgendaDatePollMovePrecheck(agendaEventService, identityManager);
  }

  @Test
  void onlyTheUpdateIsChecked() {
    assertTrue(precheck.supports("update_agenda_event"));
    assertFalse(precheck.supports("create_date_poll"));
    assertFalse(precheck.supports(null));
  }

  @Test
  void aDatePollIsNotMoved() {
    assertThrows(IllegalArgumentException.class, () -> check(12L, "2027-03-02T09:00:00Z", null));
    assertThrows(IllegalArgumentException.class, () -> check(12, null, "2027-03-01T12:00:00Z"));
    assertThrows(IllegalArgumentException.class, () -> check("12", "2027-03-02T09:00:00Z", null));
  }

  @Test
  void anythingElseIsLeftToTheTool() throws Exception {
    // The same moment given again, no date, an unreadable one, no event
    assertDoesNotThrow(() -> check(12L, "2027-03-01T10:00:00+01:00", null));
    assertDoesNotThrow(() -> check(12L, null, null));
    assertDoesNotThrow(() -> check(12L, "tomorrow", null));
    assertDoesNotThrow(() -> check(null, "2027-03-02T09:00:00Z", null));
    assertDoesNotThrow(() -> check(13L, "2027-03-02T09:00:00Z", null));

    event.setAllDay(true);
    assertDoesNotThrow(() -> check(12L, "tomorrow", null));
    when(agendaEventService.getEventById(14L, ZoneOffset.UTC, 7L)).thenThrow(new IllegalArgumentException("engine text"));
    assertDoesNotThrow(() -> check(14L, "2027-03-02T09:00:00Z", null));

    event.setAllDay(false);
    event.setStatus(EventStatus.CONFIRMED);
    assertDoesNotThrow(() -> check(12L, "2027-03-02T09:00:00Z", null));

    when(agendaEventService.getEventById(12L, ZoneOffset.UTC, 7L)).thenThrow(new IllegalAccessException());
    assertDoesNotThrow(() -> check(12L, "2027-03-02T09:00:00Z", null));
  }

  private void check(Object eventId, String start, String end) {
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("eventId", eventId);
    arguments.put("start", start);
    arguments.put("end", end);
    precheck.check("update_agenda_event", arguments, "mary");
  }

}
