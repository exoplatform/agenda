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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import javax.ws.rs.core.Response;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.exoplatform.agenda.rest.model.EventList;
import org.exoplatform.agenda.service.AgendaCalendarService;
import org.exoplatform.agenda.service.AgendaEventAttendeeService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventDatePollService;
import org.exoplatform.agenda.service.AgendaEventReminderService;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.agenda.service.AgendaRemoteEventService;
import org.exoplatform.services.security.ConversationState;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.manager.IdentityManager;

/**
 * The date polls endpoint asked for their number alone: the list isn't read,
 * the number, the limit and the refusal are those of the list.
 */
class AgendaEventRestDatePollsSizeTest {

  private static final long  USER = 7L;

  private AgendaEventService agendaEventService;

  private AgendaEventRest    rest;

  @BeforeEach
  void setUp() {
    agendaEventService = mock(AgendaEventService.class);
    IdentityManager identityManager = mock(IdentityManager.class);
    Identity user = mock(Identity.class);
    when(user.getId()).thenReturn(String.valueOf(USER));
    when(identityManager.getOrCreateIdentity(OrganizationIdentityProvider.NAME, "john")).thenReturn(user);
    rest = new AgendaEventRest(identityManager,
                               null,
                               mock(AgendaCalendarService.class),
                               agendaEventService,
                               mock(AgendaEventConferenceService.class),
                               mock(AgendaRemoteEventService.class),
                               mock(AgendaEventDatePollService.class),
                               mock(AgendaEventReminderService.class),
                               mock(AgendaEventAttendeeService.class),
                               null);
    ConversationState.setCurrent(new ConversationState(new org.exoplatform.services.security.Identity("john")));
  }

  @AfterEach
  void tearDown() {
    ConversationState.setCurrent(null);
  }

  /**
   * The number alone: no list is read, and none is sent.
   *
   * @throws Exception never
   */
  @Test
  void theSizeAloneReadsNoList() throws Exception {
    when(agendaEventService.countEventDatePolls(any(), eq(USER))).thenReturn(4L);

    EventList eventList = (EventList) datePolls(true).getEntity();

    assertEquals(4, eventList.getSize());
    assertEquals(10, eventList.getLimit());
    assertNull(eventList.getEvents());
    verify(agendaEventService, never()).getEventDatePolls(any(), any(), anyLong(), any());
  }

  /**
   * Without the parameter, the list comes with its number.
   *
   * @throws Exception never
   */
  @Test
  void theListComesWithItsSizeOtherwise() throws Exception {
    when(agendaEventService.countEventDatePolls(any(), eq(USER))).thenReturn(4L);
    when(agendaEventService.getEventDatePolls(any(), any(), eq(USER), any())).thenReturn(List.of());

    EventList eventList = (EventList) datePolls(false).getEntity();

    assertEquals(4, eventList.getSize());
    assertEquals(10, eventList.getLimit());
    assertEquals(List.of(), eventList.getEvents());
    verify(agendaEventService).getEventDatePolls(any(), any(), eq(USER), any());
  }

  /**
   * A calendar the user can't access is refused with the same status in both.
   *
   * @throws Exception never
   */
  @Test
  void aRefusedCalendarHasTheSameStatusInBoth() throws Exception {
    when(agendaEventService.countEventDatePolls(any(), eq(USER))).thenThrow(new IllegalAccessException("refused"));
    when(agendaEventService.getEventDatePolls(any(), any(), eq(USER), any())).thenThrow(new IllegalAccessException("refused"));

    int listStatus = datePolls(false).getStatus();

    assertEquals(500, listStatus);
    assertEquals(listStatus, datePolls(true).getStatus());
  }

  private Response datePolls(boolean onlySize) {
    return rest.getDatePolls(List.of(), 0, 0, null, null, null, null, onlySize);
  }

}
