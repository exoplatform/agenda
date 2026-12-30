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
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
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
import org.exoplatform.agenda.model.EventOccurrence;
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

  /** Links an event by its id, or a date by its series and itself, without a portal. */
  @BeforeEach
  void linkWithoutAPortal() {
    notificationUtils = mockStatic(NotificationUtils.class);
    notificationUtils.when(() -> NotificationUtils.getWebEventURL(any(), isNull()))
                     .thenAnswer(invocation -> "/portal/dw/agenda?eventId=" + ((Event) invocation.getArgument(0)).getId());
    notificationUtils.when(() -> NotificationUtils.getWebEventURL(any(), notNull()))
                     .thenAnswer(invocation -> dateLink(((Event) invocation.getArgument(0)).getParentId(), invocation.getArgument(1)));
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

    service.eventDeleted(20L,
                         event(20L, START, START.plusHours(2), "Review"),
                         new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED),
                                                       attendee(9L, EventAttendeeResponse.ACCEPTED))));

    List<Map<String, String>> broadcasts = broadcasts(2);
    assertEquals(Map.of("user", "mary", "kind", "MEETING_CLASH", "scope", "event:20", "keep", ""), broadcasts.get(0));
    // then read again, the resolved ones included, to be deleted
    assertEquals(Map.of("kind", "MEETING_CLASH", "recheck", "event:20", "series", "20", "user", "mary", "settled", "true"),
                 broadcasts.get(1));
  }

  /**
   * A single meeting and one date of a series are read; a series, a cancelled
   * meeting, one over, or one longer than a quarter is not. Mutants: each test
   * of {@code canClash} dropped, a date of a series left out again.
   */
  @Test
  void onlyAMeetingStillToComeIsRead() {
    assertTrue(AgendaEventClashAlertService.canClash(event(1L, START, START.plusHours(1), "a")));
    assertTrue(AgendaEventClashAlertService.canClash(date(1L, START, START, START.plusHours(1), "a")));

    Event series = event(1L, START, START.plusHours(1), "a");
    series.setRecurrence(new EventRecurrence());
    Event cancelled = event(1L, START, START.plusHours(1), "a");
    cancelled.setStatus(EventStatus.CANCELLED);
    Event over = event(1L, START.minusDays(3), START.minusDays(3).plusHours(1), "a");
    Event tooLong = event(1L, START, START.plusDays(93), "a");

    for (Event event : List.of(series, cancelled, over, tooLong)) {
      assertFalse(AgendaEventClashAlertService.canClash(event));
    }
  }

  /**
   * One date of a series, moved: its new clash is handed over under the
   * date's key, its list retires the others, and one more list retires an
   * alert kept under its row's id. No map names another date. Mutants: a date
   * skipped, the key read from the row's id or from its new start, the row's
   * list left out, the date linked by its row or by its new start.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aMovedDateOfASeriesIsReadAsASingleMeeting() throws Exception {
    ZonedDateTime formerStart = START.plusHours(5);
    Event moved = date(20L, formerStart, START, START.plusHours(2), "Weekly");
    Event other = event(10L, START.plusHours(1), START.plusHours(3), "Budget");
    String dateKey = "event:5@" + formerStart.toEpochSecond();
    when(eventService.getEventById(20L)).thenReturn(moved);
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED))));
    user(1L, "mary");
    when(conflictService.getScheduleConflicts(moved.getStart(), moved.getEnd(), 1L))
                                                                                 .thenReturn(new ScheduleConflicts(List.of(conflict(moved,
                                                                                                                                    other)),
                                                                                                                   false));

    assertEquals(1, service.eventChanged(20L, 2L, formerStart, formerStart.plusHours(2)));

    List<Map<String, String>> broadcasts = broadcasts(3);
    assertEquals("event:10|" + dateKey, broadcasts.get(0).get("item"));
    assertEquals(dateLink(5L, formerStart), broadcasts.get(0).get("link"));
    assertEquals("/portal/dw/agenda?eventId=10", broadcasts.get(0).get("otherLink"));
    assertEquals(Map.of("user", "mary", "kind", "MEETING_CLASH", "scope", dateKey, "keep", "event:10|" + dateKey), broadcasts.get(1));
    assertEquals(Map.of("user", "mary", "kind", "MEETING_CLASH", "scope", "event:20", "keep", ""), broadcasts.get(2));
  }

  /**
   * One date of a series, cancelled while an attendee accepts it: its clashes
   * are retired under both keys, without reading the calendar. Mutants: a date
   * skipped on a change, a cancelled date read as one that still stands.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aCancelledDateOfASeriesRetiresItsClashes() throws Exception {
    Event date = date(20L, START, START, START.plusHours(2), "Weekly");
    date.setStatus(EventStatus.CANCELLED);
    when(eventService.getEventById(20L)).thenReturn(date);
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED))));
    user(1L, "mary");

    service.eventChanged(20L, 2L, null, null);

    assertDateRetired(broadcasts(2));
    verify(conflictService, never()).getScheduleConflicts(any(), any(), anyLong());
  }

  /**
   * One date of a series, declined by one attendee: their clashes are retired
   * under both keys, and the other attendee gets nothing. Mutant: a date
   * skipped on an answer.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aDeclinedDateOfASeriesRetiresItsClashes() throws Exception {
    when(eventService.getEventById(20L)).thenReturn(date(20L, START, START, START.plusHours(2), "Weekly"));
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.DECLINED),
                                                                                         attendee(3L, EventAttendeeResponse.ACCEPTED))));
    user(1L, "mary");

    service.attendeeAnswered(20L, 1L);

    assertDateRetired(broadcasts(2));
  }

  /**
   * An answer saved on a date over for more than a day reads nothing, one on a
   * date that ended less than a day ago still retires its clashes. Mutants:
   * the test of the end dropped, or its day of margin.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void anAnswerToADateLongOverIsNotRead() throws Exception {
    ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
    when(eventService.getEventById(20L)).thenReturn(date(20L, now.minusHours(27), now.minusHours(27), now.minusHours(25), "Weekly"));

    service.attendeeAnswered(20L, 1L);

    verify(attendeeService, never()).getEventAttendees(anyLong());

    when(eventService.getEventById(21L)).thenReturn(date(21L, now.minusHours(25), now.minusHours(25), now.minusHours(23), "Weekly"));
    when(attendeeService.getEventAttendees(21L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.DECLINED))));
    user(1L, "mary");

    service.attendeeAnswered(21L, 1L);

    assertEquals("event:5@" + now.minusHours(25).toEpochSecond(), broadcasts(2).get(0).get("scope"));
  }

  /**
   * Two series: the clash of a date of each is named by both dates' keys, the
   * other one having no row, and the changed date is no clash of its own, even
   * read from its series before its row was stored. Mutant: the changed date
   * recognised by its row's id.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aClashOfTwoSeriesIsNamedByBothDates() throws Exception {
    Event moved = date(20L, START, START, START.plusHours(2), "Weekly");
    Event other = date(0L, START.plusHours(1), START.plusHours(1), START.plusHours(3), "Daily");
    other.setParentId(7L);
    Event computed = date(0L, START, START, START.plusHours(2), "Weekly");
    when(conflictService.getScheduleConflicts(moved.getStart(), moved.getEnd(), 1L))
                                                                                 .thenReturn(new ScheduleConflicts(List.of(conflict(computed,
                                                                                                                                    other)),
                                                                                                                   false));

    assertEquals(List.of(other), service.clashingMeetings(moved, 1L));
    assertEquals("event:7@" + START.plusHours(1).toEpochSecond(), AgendaEventClashAlertService.eventKey(other));
    assertEquals(dateLink(7L, START.plusHours(1)), AgendaEventClashAlertService.eventPath(other));
  }

  /**
   * A change of a series, or an answer to it, reads no calendar and hands over
   * no clash: it asks EVA for the alerts open on its dates, all users' or the
   * one who answered. A single meeting asks for none unless its recurrence
   * changed. Mutants: the user left out of an answer's request, or named in a
   * change's.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aSeriesAsksForItsOpenAlertsOnly() throws Exception {
    Event series = event(5L, START, START.plusHours(2), "Weekly");
    series.setRecurrence(new EventRecurrence());
    when(eventService.getEventById(5L)).thenReturn(series);
    when(eventService.getEventById(20L)).thenReturn(event(20L, START, START.plusHours(2), "Review"));
    user(1L, "mary");

    assertEquals(0, service.eventChanged(5L, 2L, START.plusHours(5), START.plusHours(7)));
    service.seriesChanged(5L, 6L, false, false);
    service.attendeeAnswered(5L, 1L);
    service.seriesChanged(20L, 0L, false, false);
    service.seriesChanged(20L, 0L, true, false);

    List<Map<String, String>> broadcasts = broadcasts(3);
    assertEquals(Map.of("kind", "MEETING_CLASH", "recheck", "event:5", "series", "5", "following", "6", "shortened", "false"),
                 broadcasts.get(0));
    assertEquals(Map.of("kind",
                        "MEETING_CLASH",
                        "recheck",
                        "event:5",
                        "series",
                        "5",
                        "following",
                        "0",
                        "shortened",
                        "false",
                        "user",
                        "mary",
                        "reopen",
                        "true"),
                 broadcasts.get(1));
    assertEquals("event:20", broadcasts.get(2).get("recheck"));
    verify(attendeeService, never()).getEventAttendees(anyLong());
    verify(conflictService, never()).getScheduleConflicts(any(), any(), anyLong());
  }

  /**
   * An alert resolved before is open again only when the user's own answer
   * asked for it and they accept both meetings. Mutants: the request not read;
   * either answer not read.
   *
   * @throws Exception never: the listener service declares it
   */
  @Test
  void anAlertIsOpenAgainOnlyWhenTheUserAcceptsBoth() throws Exception {
    Event series = event(5L, START, START.plusHours(1), "Weekly");
    series.setRecurrence(new EventRecurrence());
    when(eventService.getEventById(5L)).thenReturn(series);
    when(eventService.getEventById(20L)).thenReturn(event(20L, START, START.plusHours(1), "Review"));
    when(eventService.getExceptionalOccurrenceEvent(eq(5L), any())).thenReturn(date(30L, START, START, START.plusHours(1), "Weekly"));
    Identity mary = new Identity(OrganizationIdentityProvider.NAME, "mary");
    mary.setId("1");
    when(identityManager.getOrCreateUserIdentity("mary")).thenReturn(mary);
    Map<String, String> alert = new HashMap<>(Map.of("kind", "MEETING_CLASH", "user", "mary", "series", "5", "following", "0"));
    alert.put("item", "event:20|event:5@" + START.toEpochSecond());
    alert.put("reopen", "true");

    answers(EventAttendeeResponse.ACCEPTED, EventAttendeeResponse.ACCEPTED);
    service.checkAlert(alert);
    answers(EventAttendeeResponse.NEEDS_ACTION, EventAttendeeResponse.ACCEPTED);
    service.checkAlert(alert);
    answers(EventAttendeeResponse.ACCEPTED, EventAttendeeResponse.NEEDS_ACTION);
    service.checkAlert(alert);
    answers(EventAttendeeResponse.ACCEPTED, EventAttendeeResponse.ACCEPTED);
    alert.remove("reopen");
    service.checkAlert(alert);

    assertEquals(List.of("true", "false", "false", "false"), broadcasts(4).stream().map(map -> map.get("reopen")).toList());
  }

  /**
   * The answer an attendee already had is read again on a series, whose other
   * dates may have had another one, and not on a single meeting. Mutants: the
   * series test dropped; nothing asked for.
   *
   * @throws Exception never: the listener service declares it
   */
  @Test
  void theSameAnswerIsReadAgainOnASeriesOnly() throws Exception {
    Event series = event(5L, START, START.plusHours(2), "Weekly");
    series.setRecurrence(new EventRecurrence());
    when(eventService.getEventById(5L)).thenReturn(series);
    when(eventService.getEventById(20L)).thenReturn(event(20L, START, START.plusHours(2), "Review"));
    user(1L, "mary");

    service.sameAnswerGiven(20L, 1L);
    service.sameAnswerGiven(5L, 1L);

    assertEquals("event:5", broadcasts(1).get(0).get("recheck"));
    verify(attendeeService, never()).getEventAttendees(anyLong());
  }

  /**
   * An alert that names no date of the series, or lacks its user, kind or
   * second meeting, is left as it is. Mutants: each test dropped.
   *
   * @throws Exception never: the listener service declares it
   */
  @Test
  void anAlertOfAnotherItemIsLeftAsItIs() throws Exception {
    Map<String, String> alert = Map.of("kind", "MEETING_CLASH", "user", "mary", "series", "5", "following", "0");
    for (String item : List.of("event:20|event:51@1800", "event:5@1800", "event:20|event:51")) {
      Map<String, String> other = new HashMap<>(alert);
      other.put("item", item);
      service.checkAlert(other);
    }
    Map<String, String> noUser = new HashMap<>(alert);
    noUser.put("item", "event:20|event:5@1800");
    noUser.remove("user");
    service.checkAlert(noUser);
    Map<String, String> otherKind = new HashMap<>(alert);
    otherKind.put("item", "event:20|event:5@1800");
    otherKind.put("kind", "TASK_DUE_SOON");
    service.checkAlert(otherKind);

    verify(listenerService, never()).broadcast(any(), any(), any());
  }

  /**
   * A clash with a date the user is asked to answer again stands; one with a
   * date, or another meeting, they declined or left does not; the alert of one
   * they left is deleted. Mutants: NEEDS_ACTION read as a decline; the other
   * meeting's answer not read; a missing attendee read as present; a decline
   * read as gone.
   *
   * @throws Exception never: the listener service declares it
   */
  @Test
  void aClashStandsWhileTheUserDeclinedNeither() throws Exception {
    Event series = event(5L, START, START.plusHours(1), "Weekly");
    series.setRecurrence(new EventRecurrence());
    when(eventService.getEventById(5L)).thenReturn(series);
    when(eventService.getEventById(20L)).thenReturn(event(20L, START, START.plusHours(1), "Review"));
    Event row = date(30L, START, START, START.plusHours(1), "Weekly");
    when(eventService.getExceptionalOccurrenceEvent(eq(5L), any())).thenReturn(row);
    Identity mary = new Identity(OrganizationIdentityProvider.NAME, "mary");
    mary.setId("1");
    when(identityManager.getOrCreateUserIdentity("mary")).thenReturn(mary);
    String item = "event:20|event:5@" + START.toEpochSecond();
    Map<String, String> alert = Map.of("kind", "MEETING_CLASH", "user", "mary", "item", item, "series", "5", "following", "0");

    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED))));
    when(attendeeService.getEventAttendees(30L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.NEEDS_ACTION))));
    service.checkAlert(alert);
    assertEquals(item, broadcasts(1).get(0).get("refresh"));
    assertEquals("false", broadcasts(1).get(0).get("reopen"));

    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.DECLINED))));
    service.checkAlert(alert);
    assertEquals(item, broadcasts(2).get(1).get("scope"));

    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(2L, EventAttendeeResponse.ACCEPTED))));
    service.checkAlert(alert);
    List<Map<String, String>> left = broadcasts(4);
    assertEquals(item, left.get(2).get("scope"));
    assertEquals(Map.of("user", "mary", "kind", "MEETING_CLASH", "gone", item), left.get(3));
  }

  /**
   * A deleted date of a series retires its clashes under the date's key and
   * under its row's id. Mutant: the former meeting not read.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aDeletedDateOfASeriesRetiresItsClashes() throws Exception {
    user(1L, "mary");

    service.eventDeleted(20L,
                         date(20L, START, START.plusHours(4), START.plusHours(5), "Weekly"),
                         new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED))));

    List<Map<String, String>> broadcasts = broadcasts(3);
    assertEquals("event:5@" + START.toEpochSecond(), broadcasts.get(0).get("scope"));
    assertEquals("event:20", broadcasts.get(1).get("scope"));
    assertEquals("event:5@" + START.toEpochSecond(), broadcasts.get(2).get("recheck"));
    assertEquals("5", broadcasts.get(2).get("series"));
  }

  /**
   * A former alert may name a date by a row made again since: when the meeting
   * that didn't change isn't found, the alert is resolved, not deleted. Mutant:
   * a meeting not found read as deleted, whichever it is.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void theOtherMeetingNotFoundIsNotGone() throws Exception {
    Identity mary = new Identity(OrganizationIdentityProvider.NAME, "mary");
    mary.setId("1");
    when(identityManager.getOrCreateUserIdentity("mary")).thenReturn(mary);
    when(eventService.getEventById(20L)).thenReturn(event(20L, START, START.plusHours(1), "Review"));
    lenient().when(eventService.getEventById(77L)).thenReturn(null);
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED))));

    service.checkAlert(Map.of("kind", "MEETING_CLASH", "user", "mary", "item", "event:20|event:77", "series", "20"));

    assertEquals("event:20|event:77", broadcasts(1).get(0).get("scope"));
  }

  /**
   * A meeting deleted for more people than the bound has the alerts of the first
   * ones read again, and everybody's open ones with one request; a person with
   * two rows and a space take no other's place. Mutants: no bound; rows counted;
   * the others' open alerts left.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aDeleteAsksForABoundedNumberOfPeople() throws Exception {
    List<EventAttendee> people = new ArrayList<>();
    for (long id = 1; id <= 201; id++) {
      user(id, "user" + id);
      people.add(attendee(id, EventAttendeeResponse.ACCEPTED));
    }

    people.add(0, attendee(1L, EventAttendeeResponse.ACCEPTED));
    when(identityManager.getIdentity("999")).thenReturn(new Identity("space", "team"));
    people.add(0, attendee(999L, EventAttendeeResponse.ACCEPTED));

    service.eventDeleted(20L, event(20L, START, START.plusHours(2), "Review"), new EventAttendeeList(people));

    List<Map<String, String>> broadcasts = broadcasts(403);
    assertEquals(202, broadcasts.stream().filter(map -> map.get("scope") != null).count());
    assertEquals(200, broadcasts.stream().filter(map -> "true".equals(map.get("settled"))).map(map -> map.get("user")).distinct().count());
    assertEquals(1, broadcasts.stream().filter(map -> map.get("recheck") != null && map.get("user") == null).count());
  }

  /**
   * A date of a series deleted before it had a row is told with no people, once
   * its row is stored cancelled: they are read from it. Mutant: nothing told without the people.
   *
   * @throws Exception never: the services declare it
   */
  @Test
  void aDateStoredAlreadyCancelledIsReadFromItsRow() throws Exception {
    Event date = date(20L, START, START, START.plusHours(2), "Weekly");
    date.setStatus(EventStatus.CANCELLED);
    when(eventService.getEventById(20L)).thenReturn(date);
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, EventAttendeeResponse.ACCEPTED))));
    user(1L, "mary");

    service.eventDeleted(20L, null, null);

    List<Map<String, String>> broadcasts = broadcasts(3);
    assertDateRetired(broadcasts.subList(0, 2));
    assertEquals("event:5@" + START.toEpochSecond(), broadcasts.get(2).get("recheck"));
    assertEquals("true", broadcasts.get(2).get("settled"));
  }

  /**
   * An all-day date keeps its key once it has a row, also on a day whose
   * midnight the zone skips, where the date's id is past midnight until the
   * row holds midnight. A timed date made all-day alone keeps it too. Mutants:
   * the id of a date with no row not normalised, the id of a row normalised
   * by the row's own all-day flag.
   */
  @Test
  void anAllDayDateKeepsItsKeyOnceItHasARow() {
    ZonedDateTime midnight = ZonedDateTime.of(2027, 4, 30, 0, 0, 0, 0, ZoneOffset.UTC);
    Event computed = date(0L, midnight.plusHours(1), midnight, midnight.plusDays(1), "Fair");
    computed.setAllDay(true);
    computed.setTimeZoneId(ZoneId.of("Africa/Cairo"));
    Event stored = date(20L, midnight, midnight, midnight.plusDays(1), "Fair");
    stored.setAllDay(true);
    stored.setTimeZoneId(ZoneId.of("Africa/Cairo"));

    assertEquals("event:5@" + midnight.toEpochSecond(), AgendaEventClashAlertService.eventKey(computed));
    assertEquals(AgendaEventClashAlertService.eventKey(computed), AgendaEventClashAlertService.eventKey(stored));
    assertEquals(dateLink(5L, midnight), AgendaEventClashAlertService.eventPath(computed));
    assertEquals(dateLink(5L, midnight), AgendaEventClashAlertService.eventPath(stored));

    Event madeAllDay = date(21L, midnight.plusHours(10), midnight, midnight.plusDays(1), "Weekly");
    madeAllDay.setAllDay(true);
    assertEquals("event:5@" + midnight.plusHours(10).toEpochSecond(), AgendaEventClashAlertService.eventKey(madeAllDay));
  }

  /**
   * Checks that mary's clashes of the date 20 of the series 5 are retired under
   * the date's key, then under its row's.
   *
   * @param broadcasts the maps broadcast
   */
  private static void assertDateRetired(List<Map<String, String>> broadcasts) {
    assertEquals(Map.of("user", "mary", "kind", "MEETING_CLASH", "scope", "event:5@" + START.toEpochSecond(), "keep", ""),
                 broadcasts.get(0));
    assertEquals(Map.of("user", "mary", "kind", "MEETING_CLASH", "scope", "event:20", "keep", ""), broadcasts.get(1));
  }

  /**
   * @param single user 1's answer to meeting 20
   * @param date their answer to the date stored in row 30
   */
  private void answers(EventAttendeeResponse single, EventAttendeeResponse date) {
    when(attendeeService.getEventAttendees(20L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, single))));
    when(attendeeService.getEventAttendees(30L)).thenReturn(new EventAttendeeList(List.of(attendee(1L, date))));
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
   * @param id the id of the date's row, 0 for none
   * @param occurrenceId the instant the series gives the date
   * @param start its start
   * @param end its end
   * @param summary its title
   * @return a confirmed date of the series 5
   */
  private static Event date(long id, ZonedDateTime occurrenceId, ZonedDateTime start, ZonedDateTime end, String summary) {
    Event date = event(id, start, end, summary);
    date.setParentId(5L);
    date.setOccurrence(new EventOccurrence(occurrenceId));
    return date;
  }

  /**
   * @param seriesId a series
   * @param date one of its dates
   * @return the link that opens it, as the stub builds it
   */
  private static String dateLink(long seriesId, ZonedDateTime date) {
    return "/portal/dw/agenda?parentId=" + seriesId + "&occurrenceId=" + date.toInstant();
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
