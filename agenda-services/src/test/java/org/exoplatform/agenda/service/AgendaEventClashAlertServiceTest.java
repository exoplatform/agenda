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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventAttendeeList;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.agenda.model.ScheduleConflict;
import org.exoplatform.agenda.model.ScheduleConflictEvent;
import org.exoplatform.agenda.model.ScheduleConflicts;
import org.exoplatform.agenda.util.NotificationUtils;
import org.exoplatform.services.listener.ListenerService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.manager.IdentityManager;

/**
 * The clashes a moved meeting makes, handed to EVA's alerts (EXO-97365):
 * one per other meeting each attendee who accepted it also accepted at the
 * same time, then the list of the clashes that still stand, for every
 * attendee but the one who moved it.
 */
@ExtendWith(MockitoExtension.class)
class AgendaEventClashAlertServiceTest {

  private static final ZonedDateTime        START = ZonedDateTime.now(ZoneOffset.UTC).plusDays(2).withNano(0);

  @Mock
  private AgendaEventService                eventService;

  @Mock
  private AgendaEventAttendeeService        attendeeService;

  @Mock
  private AgendaScheduleConflictService     conflictService;

  @Mock
  private IdentityManager                   identityManager;

  @Mock
  private ListenerService                   listenerService;

  @InjectMocks
  private AgendaEventClashAlertService      service;

  private MockedStatic<NotificationUtils>   notificationUtils;

  /** Links an event by its id, without a portal. */
  @BeforeEach
  void linkWithoutAPortal() {
    notificationUtils = mockStatic(NotificationUtils.class);
    notificationUtils.when(() -> NotificationUtils.getWebEventURL(any(), isNull()))
                     .thenAnswer(invocation -> "/portal/dw/agenda?eventId=" + ((Event) invocation.getArgument(0)).getId());
  }

  /** Takes the stub away. */
  @AfterEach
  void forgetTheLinks() {
    notificationUtils.close();
  }

  /**
   * Mary accepted the moved meeting and another one an hour later, which
   * now overlaps it, and a third one back to back with it: one clash, named
   * by both meetings' ids in order, then her list keeping it. John, who
   * moved it, gets no clash, but his list, which retires his own. Mutants:
   * the mover warned, the mover's list not sent, back to back counted a
   * clash, the keep-list not sent, the other meeting's end left out.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aMoveHandsOverEachClashOfEachAttendeeButTheMover() throws Exception {
    Event moved = event(20L, START, START.plusHours(2), "Review");
    Event overlapping = event(10L, START.plusHours(1), START.plusHours(3), "Budget");
    Event backToBack = event(30L, START.plusHours(2), START.plusHours(3), "Lunch");
    when(eventService.getEventById(20L)).thenReturn(moved);
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED),
                                                                                         attendee(2L, EventAttendeeResponse.ACCEPTED))));
    user(1L, "mary");
    when(conflictService.getScheduleConflicts(moved.getStart(), moved.getEnd(), 1L))
                                                                                 .thenReturn(new ScheduleConflicts(List.of(conflict(moved,
                                                                                                                                    overlapping,
                                                                                                                                    backToBack)),
                                                                                                                   false));

    user(2L, "john");

    assertEquals(1, service.eventChanged(20L, 2L, START.plusHours(5), START.plusHours(7)));

    List<Map<String, String>> broadcasts = broadcasts(3);
    Map<String, String> clash = broadcasts.get(0);
    assertEquals("mary", clash.get("user"));
    assertEquals("MEETING_CLASH", clash.get("kind"));
    assertEquals("event:10|event:20", clash.get("item"));
    assertEquals("Review", clash.get("title"));
    assertEquals("Budget", clash.get("otherTitle"));
    assertEquals(START.toInstant().toString(), clash.get("start"));
    assertEquals(START.plusHours(2).toInstant().toString(), clash.get("end"));
    assertEquals(START.plusHours(3).toInstant().toString(), clash.get("otherEnd"));
    assertEquals("/portal/dw/agenda?eventId=10", clash.get("otherLink"));
    assertEquals("/portal/dw/agenda?eventId=20", clash.get("link"));
    Map<String, String> sync = broadcasts.get(1);
    assertEquals(Map.of("user", "mary", "kind", "MEETING_CLASH", "scope", "event:20", "keep", "event:10|event:20"), sync);
    assertEquals(Map.of("user", "john", "kind", "MEETING_CLASH", "scope", "event:20", "keep", ""), broadcasts.get(2));
  }

  /**
   * John moves a meeting onto another one of his: he is not alerted, but an
   * alert he already had on the two is open again. Mutants: the mover alerted;
   * his clash left out, or not open again.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aClashMadeByTheirOwnMoveOnlyOpensTheMoversAlertAgain() throws Exception {
    Event moved = event(20L, START, START.plusHours(2), "Review");
    Event overlapping = event(10L, START.plusHours(1), START.plusHours(3), "Budget");
    when(eventService.getEventById(20L)).thenReturn(moved);
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(2L, EventAttendeeResponse.ACCEPTED))));
    user(2L, "john");
    when(conflictService.getScheduleConflicts(moved.getStart(), moved.getEnd(), 2L))
                                                                                 .thenReturn(new ScheduleConflicts(List.of(conflict(moved,
                                                                                                                                    overlapping)),
                                                                                                                   false));

    assertEquals(0, service.eventChanged(20L, 2L, START.plusHours(5), START.plusHours(7)));

    List<Map<String, String>> broadcasts = broadcasts(2);
    assertEquals("john", broadcasts.get(0).get("user"));
    assertEquals("event:10|event:20", broadcasts.get(0).get("refresh"));
    assertNull(broadcasts.get(0).get("item"));
    assertEquals("true", broadcasts.get(0).get("reopen"));
    assertEquals("event:10|event:20", broadcasts.get(1).get("keep"));
  }

  /**
   * A move by John started Mary's answer over: she had accepted the moved
   * meeting before it, and still accepts the other one, so the clash is hers,
   * since the move, not she, took her answer back. A second move before she
   * answers finds no former answer: she gets no new clash, and keeps the one
   * that still stands. Mutants: the former answer not read; the clash of an
   * attendee left to answer retired, or one they declined reopened.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aMoveThatStartedTheAnswersOverStillWarnsWhoHadAccepted() throws Exception {
    Event moved = event(20L, START, START.plusHours(2), "Review");
    Event overlapping = event(10L, START.plusHours(1), START.plusHours(3), "Budget");
    when(eventService.getEventById(20L)).thenReturn(moved);
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.NEEDS_ACTION),
                                                                                         attendee(2L, EventAttendeeResponse.ACCEPTED))));
    user(1L, "mary");
    user(2L, "john");
    ScheduleConflict conflict = conflict(moved, overlapping);
    conflict.getEvents().get(0).setResponse(EventAttendeeResponse.NEEDS_ACTION);
    when(conflictService.getScheduleConflicts(moved.getStart(), moved.getEnd(), 1L)).thenReturn(new ScheduleConflicts(List.of(conflict),
                                                                                                                      false));

    assertEquals(0, service.eventChanged(20L, 2L, START.plusHours(5), START.plusHours(7), Set.of()));
    assertEquals(1, service.eventChanged(20L, 2L, START.plusHours(5), START.plusHours(7), Set.of(1L, 2L)));

    List<Map<String, String>> broadcasts = broadcasts(6);
    assertEquals("mary", broadcasts.get(0).get("user"));
    assertEquals("event:10|event:20", broadcasts.get(0).get("refresh"));
    assertEquals("false", broadcasts.get(0).get("reopen"));
    assertEquals("event:10|event:20", broadcasts.get(1).get("keep"));
    assertEquals("mary", broadcasts.get(3).get("user"));
    assertEquals("event:10|event:20", broadcasts.get(3).get("item"));
  }

  /**
   * An attendee who did not accept the moved meeting, or the other one,
   * gets no clash but the list, which retires the ones the move resolved.
   * Mutant: the response of either meeting not read.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void anAttendeeWhoDidNotAcceptGetsTheEmptyList() throws Exception {
    Event moved = event(20L, START, START.plusHours(2), "Review");
    Event tentative = event(10L, START.plusHours(1), START.plusHours(3), "Budget");
    when(eventService.getEventById(20L)).thenReturn(moved);
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED),
                                                                                         attendee(3L, EventAttendeeResponse.TENTATIVE))));
    user(1L, "mary");
    user(3L, "paul");
    ScheduleConflict conflict = conflict(moved, tentative);
    conflict.getEvents().get(1).setResponse(EventAttendeeResponse.TENTATIVE);
    when(conflictService.getScheduleConflicts(moved.getStart(), moved.getEnd(), 1L)).thenReturn(new ScheduleConflicts(List.of(conflict),
                                                                                                                      false));

    assertEquals(0, service.eventChanged(20L, 2L, START.plusHours(5), START.plusHours(7)));

    List<Map<String, String>> broadcasts = broadcasts(2);
    assertEquals("", broadcasts.get(0).get("keep"));
    assertEquals("paul", broadcasts.get(1).get("user"));
    assertEquals("", broadcasts.get(1).get("keep"));
    verify(conflictService, never()).getScheduleConflicts(any(), any(), eq(3L));
  }

  /**
   * A pair that already overlapped before the move, or a change that is not
   * a move, alerts no one, but the list keeps the clash, so its alert, if
   * any, stands, with the meetings' current dates. Mutants: the former dates
   * not compared, the kept clash left out of the list or handed over as new,
   * its dates not given.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aClashThatAlreadyExistedAlertsNoOne() throws Exception {
    Event moved = event(20L, START, START.plusHours(2), "Review");
    Event overlapping = event(10L, START.plusHours(1), START.plusHours(3), "Budget");
    when(eventService.getEventById(20L)).thenReturn(moved);
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED))));
    user(1L, "mary");
    when(conflictService.getScheduleConflicts(moved.getStart(), moved.getEnd(), 1L))
                                                                                 .thenReturn(new ScheduleConflicts(List.of(conflict(moved,
                                                                                                                                    overlapping)),
                                                                                                                   false));

    assertEquals(0, service.eventChanged(20L, 2L, START.plusMinutes(30), START.plusHours(2)));
    assertEquals(0, service.eventChanged(20L, 2L, null, null));

    List<Map<String, String>> broadcasts = broadcasts(4);
    for (int change = 0; change < 2; change++) {
      Map<String, String> refresh = broadcasts.get(2 * change);
      assertEquals("mary", refresh.get("user"));
      assertEquals("event:10|event:20", refresh.get("refresh"));
      assertNull(refresh.get("item"));
      assertEquals("true", refresh.get("reopen"));
      assertEquals(START.toInstant().toString(), refresh.get("start"));
      assertEquals(START.plusHours(2).toInstant().toString(), refresh.get("end"));
      assertEquals(START.plusHours(3).toInstant().toString(), refresh.get("otherEnd"));
      assertEquals("event:10|event:20", broadcasts.get(2 * change + 1).get("keep"));
    }
  }

  /**
   * The clashes of the first attendees only are read, past the cap. Mutant:
   * the cap left out.
   */
  @Test
  void aLargeMeetingHasItsFirstAttendeesRead() {
    when(eventService.getEventById(20L)).thenReturn(event(20L, START, START.plusHours(2), "All hands"));
    List<EventAttendee> attendees = new ArrayList<>();
    for (long id = 1; id <= AgendaEventClashAlertService.MAX_ATTENDEES + 1; id++) {
      attendees.add(attendee(id, EventAttendeeResponse.ACCEPTED));
    }
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(attendees));

    service.eventChanged(20L, 0L, null, null);

    verify(identityManager).getIdentity(String.valueOf(AgendaEventClashAlertService.MAX_ATTENDEES));
    verify(identityManager, never()).getIdentity(String.valueOf(AgendaEventClashAlertService.MAX_ATTENDEES + 1));
  }

  /**
   * A cancelled meeting hands over no clash but every attendee's empty list,
   * which retires its clashes. Mutant: the list sent only for a meeting
   * that qualifies.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aCancelledMeetingRetiresItsClashes() throws Exception {
    Event cancelled = event(20L, START, START.plusHours(2), "Review");
    cancelled.setStatus(EventStatus.CANCELLED);
    when(eventService.getEventById(20L)).thenReturn(cancelled);
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED))));
    user(1L, "mary");

    assertEquals(0, service.eventChanged(20L, 2L, START.plusHours(5), START.plusHours(7)));

    assertEquals(Map.of("user", "mary", "kind", "MEETING_CLASH", "scope", "event:20", "keep", ""), broadcasts(1).get(0));
    verify(conflictService, never()).getScheduleConflicts(any(), any(), anyLong());
  }

  /**
   * An attendee who answers gets the list of that meeting alone, and no new
   * clash; the other attendees get nothing. Mutant: the other attendees
   * read.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void anAnswerSyncsOnlyItsAttendee() throws Exception {
    Event meeting = event(10L, START, START.plusHours(2), "Budget");
    when(eventService.getEventById(10L)).thenReturn(meeting);
    when(attendeeService.getEventAttendees(10L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.DECLINED),
                                                                                         attendee(3L, EventAttendeeResponse.ACCEPTED))));
    user(1L, "mary");

    service.attendeeAnswered(10L, 1L);

    assertEquals(Map.of("user", "mary", "kind", "MEETING_CLASH", "scope", "event:10", "keep", ""), broadcasts(1).get(0));
    verify(conflictService, never()).getScheduleConflicts(any(), any(), anyLong());
  }

  /**
   * A deleted meeting retires its clashes for each attendee read before the
   * delete; a space's row retires nothing.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aDeletedMeetingRetiresItsClashes() throws Exception {
    user(1L, "mary");

    service.eventDeleted(20L, new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED),
                                                            attendee(9L, EventAttendeeResponse.ACCEPTED))));

    assertEquals(Map.of("user", "mary", "kind", "MEETING_CLASH", "scope", "event:20", "keep", ""), broadcasts(1).get(0));
  }

  /**
   * A series, a cancelled meeting, one over, or one longer than a quarter
   * is not read. Mutants: each test of {@code isSingleMeeting} dropped.
   */
  @Test
  void onlyASingleMeetingStillToComeIsRead() {
    assertTrue(AgendaEventClashAlertService.isSingleMeeting(event(1L, START, START.plusHours(1), "a")));

    Event series = event(1L, START, START.plusHours(1), "a");
    series.setRecurrence(new EventRecurrence());
    Event date = event(1L, START, START.plusHours(1), "a");
    date.setParentId(5L);
    Event cancelled = event(1L, START, START.plusHours(1), "a");
    cancelled.setStatus(EventStatus.CANCELLED);
    Event over = event(1L, START.minusDays(3), START.minusDays(3).plusHours(1), "a");
    Event tooLong = event(1L, START, START.plusDays(93), "a");

    for (Event event : List.of(series, date, cancelled, over, tooLong)) {
      assertFalse(AgendaEventClashAlertService.isSingleMeeting(event));
    }
  }

  /**
   * @param count how many maps were broadcast
   * @return them, in order
   * @throws Exception never: the listener service declares it
   */
  @SuppressWarnings("unchecked")
  private List<Map<String, String>> broadcasts(int count) throws Exception {
    ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
    verify(listenerService, times(count)).broadcast(eq(AgendaEventClashAlertService.CANDIDATE_EVENT),
                                                                        eq(null),
                                                                        data.capture());
    return data.getAllValues();
  }

  /**
   * @param id the id
   * @param start its start
   * @param end its end
   * @param summary its title
   * @return a confirmed single meeting
   */
  private static Event event(long id, ZonedDateTime start, ZonedDateTime end, String summary) {
    Event event = new Event();
    event.setId(id);
    event.setStart(start);
    event.setEnd(end);
    event.setSummary(summary);
    event.setStatus(EventStatus.CONFIRMED);
    return event;
  }

  /**
   * @param identityId the attendee
   * @param response their answer
   * @return the row
   */
  private static EventAttendee attendee(long identityId, EventAttendeeResponse response) {
    return new EventAttendee(identityId, 20L, identityId, response);
  }

  /**
   * @param moved the moved meeting, accepted
   * @param others the other meetings of the clash, accepted
   * @return the clash
   */
  private static ScheduleConflict conflict(Event moved, Event... others) {
    List<ScheduleConflictEvent> events = new ArrayList<>();
    events.add(new ScheduleConflictEvent(moved, EventAttendeeResponse.ACCEPTED, false));
    for (Event other : others) {
      events.add(new ScheduleConflictEvent(other, EventAttendeeResponse.ACCEPTED, false));
    }
    return new ScheduleConflict(events, moved.getStart(), moved.getEnd());
  }

  /**
   * @param identityId an identity
   * @param userName its user's name, an enabled user
   */
  private void user(long identityId, String userName) {
    Identity identity = new Identity(OrganizationIdentityProvider.NAME, userName);
    identity.setId(String.valueOf(identityId));
    identity.setEnable(true);
    when(identityManager.getIdentity(String.valueOf(identityId))).thenReturn(identity);
  }

}
