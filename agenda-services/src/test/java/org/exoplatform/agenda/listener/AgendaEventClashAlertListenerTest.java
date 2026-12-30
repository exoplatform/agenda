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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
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
import org.exoplatform.services.listener.Asynchronous;
import org.exoplatform.services.listener.Event;
import org.exoplatform.services.listener.ListenerService;

import jakarta.annotation.PostConstruct;

/**
 * A meeting's new dates go to EVA's alerts (EXO-97365); any other change, or
 * a failure, stays out of the move.
 */
@ExtendWith(MockitoExtension.class)
class AgendaEventClashAlertListenerTest {

  private static final ZonedDateTime        FORMER_START = ZonedDateTime.of(2027, 3, 9, 10, 0, 0, 0, ZoneOffset.UTC);

  @Mock
  private AgendaEventClashAlertService      clashAlertService;

  @Mock
  private ExoContainer                      container;

  @Mock
  private ListenerService                   listenerService;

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
   * A new start is handed over with the mover; a new title is told as such,
   * never as a change, and not again when the meeting moved too; another change
   * is neither. Mutants: the date test dropped; the title ignored, or told as a
   * change.
   */
  @Test
  void onlyANewDateIsHandedOver() {
    AgendaEventModification title = new AgendaEventModification(20L, 1L, 2L);
    title.addModificationType(AgendaEventModificationType.SUMMARY_UPDATED);
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, title, null));
    verify(clashAlertService).titleChanged(20L);
    AgendaEventModification colour = new AgendaEventModification(20L, 1L, 2L);
    colour.addModificationType(AgendaEventModificationType.COLOR_UPDATED);
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, colour, null));
    verify(clashAlertService, times(1)).titleChanged(anyLong());
    verify(clashAlertService, never()).seriesChanged(anyLong(), anyLong(), anyBoolean(), anyBoolean());
    verify(clashAlertService, never()).eventChanged(anyLong(), anyLong(), any(), any(), any());

    AgendaEventModification moved = new AgendaEventModification(20L, 1L, 2L);
    moved.addModificationType(AgendaEventModificationType.START_DATE_UPDATED);
    moved.addModificationType(AgendaEventModificationType.SUMMARY_UPDATED);
    moved.setFormerStart(FORMER_START);
    moved.setFormerEnd(FORMER_START.plusHours(1));
    moved.setFormerAcceptedIdentityIds(Set.of(5L));
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, moved, null));
    verify(clashAlertService).eventChanged(20L, 2L, FORMER_START, FORMER_START.plusHours(1), Set.of(5L));
    verify(clashAlertService, times(1)).titleChanged(anyLong());
  }

  /**
   * A cancelled meeting confirmed again is told as restored, not as a mere
   * change of status. Mutant: told as a change.
   */
  @Test
  void aMeetingConfirmedAgainIsToldAsRestored() {
    AgendaEventModification undone = new AgendaEventModification(20L, 1L, 2L);
    undone.addModificationType(AgendaEventModificationType.STATUS_UPDATED);
    undone.setRestored(true);
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, undone, null));

    verify(clashAlertService).eventRestored(20L, 2L, null);
    verify(clashAlertService, never()).eventChanged(anyLong(), anyLong(), any(), any(), any());
  }

  /**
   * Those a change took out of a meeting are told last, once what it resolved
   * is, with the series that holds the following dates and whether it ends
   * sooner. Mutants: told first; either left out.
   */
  @Test
  void thePeopleAChangeTookOutAreToldLast() {
    AgendaEventModification split = new AgendaEventModification(20L, 1L, 2L);
    split.addModificationType(AgendaEventModificationType.RECURRENCE_UPDATED);
    split.addModificationType(AgendaEventModificationType.STATUS_UPDATED);
    split.setFollowingEventId(30L);
    split.setShortened(true);
    split.setRemovedIdentityIds(Set.of(5L));
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, split, null));

    InOrder order = inOrder(clashAlertService);
    order.verify(clashAlertService).seriesChanged(20L, 30L, true, true);
    order.verify(clashAlertService).eventChanged(20L, 2L, null, null, null);
    order.verify(clashAlertService).attendeesLeft(20L, 30L, true, Set.of(5L));
  }

  /**
   * A cancellation is handed over as a change; a delete hands its attendees
   * over, with the meeting as it was. Mutants: the status or the delete
   * ignored, the former meeting not passed.
   */
  @Test
  void aCancellationOrADeleteIsHandedOver() {
    AgendaEventModification cancelled = new AgendaEventModification(20L, 1L, 2L);
    cancelled.addModificationType(AgendaEventModificationType.STATUS_UPDATED);
    cancelled.setFormerStart(FORMER_START);
    cancelled.setFormerEnd(FORMER_START.plusHours(1));
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, cancelled, null));
    // a change of status is no move: no former dates nor answers are passed
    verify(clashAlertService).eventChanged(20L, 2L, null, null, null);

    EventAttendeeList attendees = new EventAttendeeList(List.of());
    AgendaEventModification deleted = new AgendaEventModification(21L, 1L, 2L);
    org.exoplatform.agenda.model.Event formerEvent = new org.exoplatform.agenda.model.Event();
    formerEvent.setId(21L);
    deleted.setFormerEvent(formerEvent);
    listener.onEvent(new Event<>(Utils.POST_DELETE_AGENDA_EVENT_EVENT, deleted, attendees));
    verify(clashAlertService).eventDeleted(21L, formerEvent, attendees);
  }

  /**
   * A full save that cancels a meeting and notifies its attendees is told as
   * deleted alone: it is handed over as a change that is no move. The status
   * and DELETED are not told together today: that case guards against a double
   * hand-over. Mutants: DELETED ignored on an update; a second hand-over for
   * it.
   */
  @Test
  void aCancellationToldAsDeletedIsHandedOverOnce() {
    AgendaEventModification notified = new AgendaEventModification(20L, 1L, 2L);
    notified.addModificationType(AgendaEventModificationType.DELETED);
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, notified, null));
    verify(clashAlertService).eventChanged(20L, 2L, null, null, null);

    AgendaEventModification both = new AgendaEventModification(21L, 1L, 2L);
    both.addModificationType(AgendaEventModificationType.STATUS_UPDATED);
    both.addModificationType(AgendaEventModificationType.DELETED);
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, both, null));
    verify(clashAlertService).eventChanged(21L, 2L, null, null, null);
    verify(clashAlertService, never()).eventDeleted(anyLong(), any(), any());
  }

  /**
   * A new answer is handed over; the same answer again is told apart, since
   * only a series reads it. Mutants: the old answer not compared; the same
   * answer dropped.
   */
  @Test
  void onlyANewAnswerIsHandedOver() {
    EventAttendee accepted = new EventAttendee(1L, 10L, 5L, EventAttendeeResponse.ACCEPTED);
    listener.onEvent(new Event<>(Utils.POST_EVENT_RESPONSE_SAVED, accepted, accepted));
    verify(clashAlertService).sameAnswerGiven(10L, 5L);
    verify(clashAlertService, never()).attendeeAnswered(anyLong(), anyLong());

    listener.onEvent(new Event<>(Utils.POST_EVENT_RESPONSE_SAVED,
                                 accepted,
                                 new EventAttendee(1L, 10L, 5L, EventAttendeeResponse.DECLINED)));
    verify(clashAlertService).attendeeAnswered(10L, 5L);
  }

  /**
   * The start over of a move is no answer: it is not handed over, so that it
   * does not retire the clash the move hands over. Mutant: the NEEDS_ACTION
   * test dropped.
   */
  @Test
  void aMoveStartingTheAnswersOverIsNoAnswer() {
    listener.onEvent(new Event<>(Utils.POST_EVENT_RESPONSE_SAVED,
                                 new EventAttendee(1L, 10L, 5L, EventAttendeeResponse.ACCEPTED),
                                 new EventAttendee(1L, 10L, 5L, EventAttendeeResponse.NEEDS_ACTION)));
    verify(clashAlertService, never()).attendeeAnswered(anyLong(), anyLong());
  }

  /**
   * A change of a series is handed over with the series that holds its
   * following dates, one of its recurrence or time zone alone included.
   * Mutants: either not listened to; the following series left out.
   */
  @Test
  void aChangeOfTheRecurrenceIsHandedOver() {
    AgendaEventModification shortened = new AgendaEventModification(20L, 1L, 2L);
    shortened.addModificationType(AgendaEventModificationType.RECURRENCE_UPDATED);
    shortened.setFollowingEventId(30L);
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, shortened, null));

    verify(clashAlertService).seriesChanged(20L, 30L, true, false);

    AgendaEventModification otherZone = new AgendaEventModification(21L, 1L, 2L);
    otherZone.addModificationType(AgendaEventModificationType.TIMEZONE_UPDATED);
    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, otherZone, null));

    verify(clashAlertService).seriesChanged(21L, 0L, false, false);
    verify(clashAlertService, never()).eventChanged(anyLong(), anyLong(), any(), any(), any());
  }

  /**
   * An alert EVA asks to check is handed over; anything but a map is not.
   */
  @Test
  void anAlertToCheckIsHandedOver() {
    listener.onEvent(new Event<>(AgendaEventClashAlertService.CHECK_EVENT, null, "not a map"));
    verifyNoInteractions(clashAlertService);

    listener.onEvent(new Event<>(AgendaEventClashAlertService.CHECK_EVENT, null, Map.of("user", "mary")));
    verify(clashAlertService).checkAlert(Map.of("user", "mary"));
  }

  /**
   * It listens, asynchronously, to the changes, answers and deletes of
   * meetings, and to the alerts to check. Mutants: a registration, @Asynchronous or @PostConstruct
   * removed.
   *
   * @throws Exception never: the method exists
   */
  @Test
  void itListensAsynchronouslyToChangesAnswersAndDeletes() throws Exception {
    listener.init();

    verify(listenerService).addListener(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, listener);
    verify(listenerService).addListener(Utils.POST_EVENT_RESPONSE_SAVED, listener);
    verify(listenerService).addListener(Utils.POST_DELETE_AGENDA_EVENT_EVENT, listener);
    verify(listenerService).addListener(AgendaEventClashAlertService.CHECK_EVENT, listener);
    assertTrue(AgendaEventClashAlertListener.class.isAnnotationPresent(Asynchronous.class));
    assertTrue(AgendaEventClashAlertListener.class.getMethod("init").isAnnotationPresent(PostConstruct.class));
  }

  /**
   * A failure is logged, never thrown back to the move.
   */
  @Test
  void aFailureStaysOutOfTheMove() {
    doThrow(new IllegalStateException("down")).when(clashAlertService).eventChanged(anyLong(), anyLong(), any(), any(), any());
    AgendaEventModification moved = new AgendaEventModification(20L, 1L, 2L);
    moved.addModificationType(AgendaEventModificationType.END_DATE_UPDATED);

    listener.onEvent(new Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, moved, null));

    verify(clashAlertService).eventChanged(20L, 2L, null, null, null);
  }

}
