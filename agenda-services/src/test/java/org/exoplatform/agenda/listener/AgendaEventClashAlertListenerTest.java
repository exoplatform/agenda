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
package org.exoplatform.agenda.listener;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.model.AgendaEventModification;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventAttendeeList;
import org.exoplatform.agenda.service.AgendaEventClashAlertService;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.container.ExoContainer;
import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.services.listener.Event;

/**
 * A meeting's new dates go to EVA's alerts (EXO-97365); any other change, or
 * a failure, stays out of the move.
 */
@ExtendWith(MockitoExtension.class)
class AgendaEventClashAlertListenerTest {

  @Mock
  private AgendaEventClashAlertService      clashAlertService;

  @Mock
  private ExoContainer                      container;

  @InjectMocks
  private AgendaEventClashAlertListener     listener;

  private MockedStatic<ExoContainerContext> containerContext;

  /** States a container the woven aspect can work with. */
  @BeforeEach
  void establishAContainer() {
    containerContext = mockStatic(ExoContainerContext.class);
    containerContext.when(ExoContainerContext::getCurrentContainer).thenReturn(container);
  }

  /** Takes it away again. */
  @AfterEach
  void forgetTheContainer() {
    containerContext.close();
  }

  /**
   * A new start is handed over with the mover; a new title is not. Mutant:
   * the date test dropped.
   */
  @Test
  void onlyANewDateIsHandedOver() {
    AgendaEventModification title = new AgendaEventModification(20L, 1L, 2L);
    title.addModificationType(AgendaEventModificationType.SUMMARY_UPDATED);
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, title, null));
    verify(clashAlertService, never()).eventChanged(anyLong(), anyLong());

    AgendaEventModification moved = new AgendaEventModification(20L, 1L, 2L);
    moved.addModificationType(AgendaEventModificationType.START_DATE_UPDATED);
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, moved, null));
    verify(clashAlertService).eventChanged(20L, 2L);
  }

  /**
   * A cancellation is handed over as a change; a delete hands its attendees
   * over. Mutant: the status or the delete ignored.
   */
  @Test
  void aCancellationOrADeleteIsHandedOver() {
    AgendaEventModification cancelled = new AgendaEventModification(20L, 1L, 2L);
    cancelled.addModificationType(AgendaEventModificationType.STATUS_UPDATED);
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, cancelled, null));
    verify(clashAlertService).eventChanged(20L, 2L);

    EventAttendeeList attendees = new EventAttendeeList(List.of());
    listener.onEvent(new Event<>(Utils.POST_DELETE_AGENDA_EVENT_EVENT, new AgendaEventModification(21L, 1L, 2L), attendees));
    verify(clashAlertService).eventDeleted(21L, attendees);
  }

  /**
   * A new answer is handed over; the same answer again is not. Mutant: the
   * old answer not compared.
   */
  @Test
  void onlyANewAnswerIsHandedOver() {
    EventAttendee accepted = new EventAttendee(1L, 10L, 5L, EventAttendeeResponse.ACCEPTED);
    listener.onEvent(new Event<>(Utils.POST_EVENT_RESPONSE_SAVED, accepted, accepted));
    verify(clashAlertService, never()).attendeeAnswered(anyLong(), anyLong());

    listener.onEvent(new Event<>(Utils.POST_EVENT_RESPONSE_SAVED,
                                 accepted,
                                 new EventAttendee(1L, 10L, 5L, EventAttendeeResponse.DECLINED)));
    verify(clashAlertService).attendeeAnswered(10L, 5L);
  }

  /**
   * A failure is logged, never thrown back to the move.
   */
  @Test
  void aFailureStaysOutOfTheMove() {
    doThrow(new IllegalStateException("down")).when(clashAlertService).eventChanged(anyLong(), anyLong());
    AgendaEventModification moved = new AgendaEventModification(20L, 1L, 2L);
    moved.addModificationType(AgendaEventModificationType.END_DATE_UPDATED);

    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, moved, null));

    verify(clashAlertService).eventChanged(20L, 2L);
  }

}
