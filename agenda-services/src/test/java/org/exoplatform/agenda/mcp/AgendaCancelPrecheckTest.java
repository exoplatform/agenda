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

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.manager.IdentityManager;

/** What can't be cancelled is refused before the approval card. */
class AgendaCancelPrecheckTest {

  private static final String  DATE  = "2027-03-01T09:00:00Z";

  private final Event          event = new Event();

  private AgendaEventService   agendaEventService;

  private AgendaCancelPrecheck precheck;

  @BeforeEach
  void setUp() {
    agendaEventService = mock(AgendaEventService.class);
    IdentityManager identityManager = mock(IdentityManager.class);
    Identity identity = mock(Identity.class);
    when(identity.getIdentityId()).thenReturn(7L);
    when(identityManager.getOrCreateUserIdentity("mary")).thenReturn(identity);
    when(agendaEventService.getEventById(12L)).thenReturn(event);
    when(agendaEventService.canAccessEvent(event, 7L)).thenReturn(true);
    precheck = new AgendaCancelPrecheck(agendaEventService, identityManager);
  }

  @Test
  void onlyTheTwoCancellationsAreChecked() {
    assertTrue(precheck.supports("cancel_agenda_event"));
    assertTrue(precheck.supports("delete_agenda_event"));
    assertFalse(precheck.supports("decline_agenda_event_invitation"));
    assertFalse(precheck.supports(null));
  }

  @Test
  void aUserWhoMayNotEditCancelsNothing() {
    for (String text : new String[] { refusal("cancel_agenda_event", null), refusal("cancel_agenda_event", DATE),
        refusal("delete_agenda_event", null) }) {
      assertTrue(text.contains("only decline it for themselves"), text);
    }
  }

  @Test
  void aUserWhoMayEditNamesTheDateOrDeletes() {
    when(agendaEventService.canUpdateEvent(event, 7L)).thenReturn(true);
    assertTrue(refusal("cancel_agenda_event", null).contains("no date was given"));
    assertTrue(refusal("cancel_agenda_event", " ").contains("no date was given"));
    assertDoesNotThrow(() -> check("cancel_agenda_event", 12L, DATE, "mary"));
    assertDoesNotThrow(() -> check("delete_agenda_event", "12", null, "mary"));
  }

  @Test
  void anEventTheUserCannotReadIsLeftToTheTool() {
    assertDoesNotThrow(() -> check("delete_agenda_event", null, null, "mary"));
    assertDoesNotThrow(() -> check("delete_agenda_event", 13L, null, "mary"));
    assertDoesNotThrow(() -> check("delete_agenda_event", 12L, null, "nobody"));
    when(agendaEventService.canAccessEvent(event, 7L)).thenReturn(false);
    assertDoesNotThrow(() -> check("delete_agenda_event", 12L, null, "mary"));
    assertDoesNotThrow(() -> check("cancel_agenda_event", 12L, DATE, "mary"));
    when(agendaEventService.getEventById(14L)).thenThrow(new IllegalArgumentException("engine text"));
    assertDoesNotThrow(() -> check("delete_agenda_event", 14L, null, "mary"));
  }

  @Test
  void aCancellationWithoutADateIsRefusedWhateverTheEvent() {
    when(agendaEventService.canAccessEvent(event, 7L)).thenReturn(false);
    when(agendaEventService.getEventById(14L)).thenThrow(new IllegalArgumentException("engine text"));
    for (Object eventId : new Object[] { null, 12L, 13L, 14L }) {
      String text = assertThrows(IllegalArgumentException.class,
                                 () -> check("cancel_agenda_event", eventId, null, "mary")).getMessage();
      assertTrue(text.contains("no date was given"), text);
    }
  }

  private String refusal(String tool, String date) {
    return assertThrows(IllegalArgumentException.class, () -> check(tool, 12L, date, "mary")).getMessage();
  }

  private void check(String tool, Object eventId, String date, String username) {
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("eventId", eventId);
    arguments.put("occurrenceId", date);
    precheck.check(tool, arguments, username);
  }

}
