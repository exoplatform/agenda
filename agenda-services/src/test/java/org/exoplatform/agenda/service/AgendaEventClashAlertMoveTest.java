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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventAvailability;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.job.DailyReminderComputingJob;
import org.exoplatform.agenda.listener.AgendaEventClashAlertListener;
import org.exoplatform.agenda.constant.EventRecurrenceFrequency;
import org.exoplatform.agenda.constant.EventRecurrenceType;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.agenda.model.AgendaEventModification;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventAttendeeList;
import org.exoplatform.agenda.model.EventSplit;
import org.exoplatform.agenda.util.AgendaDateUtils;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.container.component.RequestLifeCycle;
import org.exoplatform.services.listener.Listener;

/**
 * EXO-97365: the clash alert of a meeting moved onto another one, through
 * agenda's real answer reset. A move of a confirmed meeting starts every
 * answer over but the mover's ({@code AgendaReplyOnSaveListener}, run
 * synchronously by the update), so the clash service, which reads the
 * answers, must be told who had accepted before the move. Nothing is mocked:
 * the services are the container's, the reset is the registered listener, and
 * the clash service is built with those services.
 */
public class AgendaEventClashAlertMoveTest extends BaseAgendaEventTest {

  private static final long WAIT_MILLIS = 10_000L;

  /**
   * A move by the full update path: the attendee who had accepted both
   * meetings has her answer to the moved one started over by the real reset,
   * and still gets the clash, with the mover getting none.
   * <p>
   * Mutant: {@code eventChanged} called with {@code null} instead of
   * {@code getFormerAcceptedIdentityIds()} (or the update not recording the
   * former answers) must fail the clash assertion, since the answer to the
   * moved meeting is NEEDS_ACTION by then.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testFullUpdateMoveStillWarnsWhoHadAccepted() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = ZonedDateTime.now(ZoneOffset.UTC).plusDays(1).withHour(10).withMinute(0).withSecond(0).withNano(0);
    Event meetingA = createAcceptedMeeting("Meeting A", day, day.plusHours(1), moverId, attendeeId);
    Event meetingB = createAcceptedMeeting("Meeting B", day.plusHours(4), day.plusHours(5), moverId, attendeeId);

    AtomicReference<AgendaEventModification> move = new AtomicReference<>();
    AtomicBoolean listening = new AtomicBoolean(true);
    listenToUpdates(meetingB.getId(), move, listening);
    try {
      Event toSave = agendaEventService.getEventById(meetingB.getId(), null, moverId);
      toSave.setStart(day.plusMinutes(30));
      toSave.setEnd(day.plusMinutes(90));
      List<EventAttendee> attendees = agendaEventAttendeeService.getEventAttendees(meetingB.getId()).getEventAttendees();
      agendaEventService.updateEvent(toSave, attendees, null, null, null, null, false, moverId);
    } finally {
      listening.set(false);
    }

    assertMoveWarnsTheAttendee(meetingA, meetingB, move.get(), moverId, attendeeId);
  }

  /**
   * A move by the fields (PATCH) path, which a drag and drop in the calendar
   * takes: same expectation as the full update.
   * <p>
   * Mutant: as for the full update, on the former answers the patch path
   * reads before it saves.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testFieldsUpdateMoveStillWarnsWhoHadAccepted() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = ZonedDateTime.now(ZoneOffset.UTC).plusDays(1).withHour(10).withMinute(0).withSecond(0).withNano(0);
    Event meetingA = createAcceptedMeeting("Meeting A", day, day.plusHours(1), moverId, attendeeId);
    Event meetingB = createAcceptedMeeting("Meeting B", day.plusHours(4), day.plusHours(5), moverId, attendeeId);

    AtomicReference<AgendaEventModification> move = new AtomicReference<>();
    AtomicBoolean listening = new AtomicBoolean(true);
    listenToUpdates(meetingB.getId(), move, listening);
    try {
      Map<String, List<String>> fields = Map.of("start",
                                                List.of(AgendaDateUtils.toRFC3339Date(day.plusMinutes(30),
                                                                                      meetingB.getTimeZoneId(),
                                                                                      false)),
                                                "end",
                                                List.of(AgendaDateUtils.toRFC3339Date(day.plusMinutes(90),
                                                                                      meetingB.getTimeZoneId(),
                                                                                      false)));
      agendaEventService.updateEventFields(meetingB.getId(), fields, false, false, moverId);
    } finally {
      listening.set(false);
    }

    assertMoveWarnsTheAttendee(meetingA, meetingB, move.get(), moverId, attendeeId);
  }

  /**
   * Checks what a move of meeting B onto meeting A must leave: the attendee's
   * answer to B started over by the real reset, her former acceptance
   * recorded on the modification, and, through a real clash service, one
   * clash for her naming both meetings and none for the mover.
   *
   * @param meetingA the meeting the attendee still accepts
   * @param meetingB the meeting that was moved onto A
   * @param modification the modification the update broadcast, null if none
   * @param moverId the identity of the user who moved B
   * @param attendeeId the identity of the attendee who had accepted both
   * @throws Exception when a read fails unexpectedly
   */
  private void assertMoveWarnsTheAttendee(Event meetingA,
                                          Event meetingB,
                                          AgendaEventModification modification,
                                          long moverId,
                                          long attendeeId) throws Exception { // NOSONAR
    assertNotNull("the move broadcast its modification", modification);
    assertEquals(moverId, modification.getModifierId());
    long deadline = System.currentTimeMillis() + WAIT_MILLIS;
    // The reset runs synchronously in the update; the bounded wait is only a
    // guard against a listener made asynchronous
    while (agendaEventAttendeeService.getEventResponse(meetingB.getId(), null, attendeeId) != EventAttendeeResponse.NEEDS_ACTION
           && System.currentTimeMillis() < deadline) {
      Thread.sleep(100);
    }
    assertEquals("agenda's real reset started the attendee's answer over",
                 EventAttendeeResponse.NEEDS_ACTION,
                 agendaEventAttendeeService.getEventResponse(meetingB.getId(), null, attendeeId));
    assertEquals("she still accepts the other meeting",
                 EventAttendeeResponse.ACCEPTED,
                 agendaEventAttendeeService.getEventResponse(meetingA.getId(), null, attendeeId));
    assertNotNull(modification.getFormerAcceptedIdentityIds());
    assertTrue("the update recorded who had accepted before the reset",
               modification.getFormerAcceptedIdentityIds().contains(attendeeId));

    List<Map<String, String>> candidates = handedOver(modification);

    // The maps with an item are the clashes; the others only retire the ones
    // that no longer stand
    List<Map<String, String>> clashes = new ArrayList<>();
    for (Map<String, String> candidate : candidates) {
      if (candidate.get("item") != null) {
        clashes.add(candidate);
      }
    }
    assertEquals("one clash is handed over: " + clashes, 1, clashes.size());
    Map<String, String> clash = clashes.get(0);
    assertEquals("MEETING_CLASH", clash.get("kind"));
    assertEquals(testuser2Identity.getRemoteId(), clash.get("user"));
    assertEquals(Set.of(AgendaEventClashAlertService.eventKey(meetingA), AgendaEventClashAlertService.eventKey(meetingB)),
                 Set.of(clash.get("item").split("\\|")));
    for (Map<String, String> candidate : clashes) {
      assertTrue("the mover is not warned of a clash he made", !testuser1Identity.getRemoteId().equals(candidate.get("user")));
    }
  }

  /**
   * One date of a series, stored by the reminder job before anyone changes it,
   * is moved onto another meeting, moved away and cancelled, as the calendar
   * does it. Its key is the one it had before the job stored it, so the clash
   * is named by it, then retired; the next date of the series is never named.
   * <p>
   * Mutants: a date of a series skipped; its key read from its row's id.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testDateStoredByTheReminderJobIsMovedThenCancelled() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = ZonedDateTime.now(ZoneOffset.UTC).plusDays(1).withHour(10).withMinute(0).withSecond(0).withNano(0);
    Event meeting = createAcceptedMeeting("Meeting A", day, day.plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day.plusHours(4), day.plusHours(5), false, ZoneId.of("UTC"), moverId, attendeeId);
    List<Event> dates = computedDates(series, day, day.plusDays(1));
    assertEquals(2, dates.size());
    String dateKey = AgendaEventClashAlertService.eventKey(dates.get(0));
    String nextDateKey = AgendaEventClashAlertService.eventKey(dates.get(1));

    new DailyReminderComputingJob().execute(null);

    Event stored = agendaEventStorage.findExceptionalOccurrence(series, dates.get(0).getOccurrence().getId());
    assertNotNull("the job stored the date", stored);
    assertEquals(dateKey, AgendaEventClashAlertService.eventKey(stored));

    List<Map<String, String>> onto = handedOver(change(stored, datesOf(stored, day.plusMinutes(30)), moverId));
    List<Map<String, String>> clashes = onto.stream().filter(candidate -> candidate.get("item") != null).toList();
    assertEquals("one clash is handed over: " + onto, 1, clashes.size());
    assertEquals(testuser2Identity.getRemoteId(), clashes.get(0).get("user"));
    assertEquals(Set.of(AgendaEventClashAlertService.eventKey(meeting), dateKey), Set.of(clashes.get(0).get("item").split("\\|")));
    assertEquals(clashes.get(0).get("item"), keptBy(onto, dateKey));

    List<Map<String, String>> away = handedOver(change(stored, datesOf(stored, day.plusHours(6)), moverId));
    assertEquals("", keptBy(away, dateKey));

    List<Map<String, String>> cancelled = handedOver(change(stored,
                                                            Map.of("status", List.of(EventStatus.CANCELLED.name())),
                                                            moverId));
    assertEquals("", keptBy(cancelled, dateKey));

    for (List<Map<String, String>> candidates : List.of(onto, away, cancelled)) {
      assertTrue("the next date is not named: " + candidates,
                 candidates.stream().noneMatch(candidate -> candidate.values().stream().anyMatch(value -> value.contains(nextDateKey))));
    }
  }

  /**
   * One date of a series that clashes, cancelled as the calendar's page does
   * it, its attendees notified: the change is told as deleted alone, and the
   * listener still has the clash retired, once, with no new clash.
   * <p>
   * Mutant: DELETED ignored by the listener on an update.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testDateCancelledWithItsAttendeesNotifiedRetiresTheClash() throws Exception { // NOSONAR
    long organizerId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event meeting = createAcceptedMeeting("Meeting A", day, day.plusHours(1), organizerId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), organizerId, attendeeId);
    Event date = computedDates(series, day, day).get(0);
    String dateKey = AgendaEventClashAlertService.eventKey(date);
    String item = itemOf(meeting, date);
    assertEquals("the two meetings clash",
                 item,
                 answered(service -> service.seriesChanged(series.getId(), 0, true, false), item).get(0).get("refresh"));

    date.setStatus(EventStatus.CANCELLED);
    eventUpdateReference.set(null);
    agendaEventService.createEvent(date, List.of(), List.of(), List.of(), null, null, true, organizerId);

    AgendaEventModification cancelled = eventUpdateReference.get();
    assertNotNull("the save broadcast an update", cancelled);
    assertEquals(Set.of(AgendaEventModificationType.DELETED), cancelled.getModificationTypes());
    List<Map<String, String>> told = handedOver(clashService -> {
      AgendaEventClashAlertListener listener = new AgendaEventClashAlertListener();
      ReflectionTestUtils.setField(listener, "clashAlertService", clashService);
      listener.onEvent(new org.exoplatform.services.listener.Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, cancelled, null));
    });
    assertEquals("", keptBy(told, dateKey));
    assertTrue("nothing but closed clashes: " + told,
               told.stream().allMatch(map -> map.get("settled") != null || map.get("scope") != null && "".equals(map.get("keep"))));
    assertGone(settledAnswered(told, item), item);
  }

  /**
   * One date of a series that has no row yet, saved at other dates as the form
   * does it: the clash is named by the key the date had before. Its link opens
   * the moved date, and still opens the date once its row is deleted, then made
   * again.
   * <p>
   * Mutants: as for the date the reminder job stored; the link made with the
   * row's id, or with the date's new start.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testDateWithNoRowMovedByTheFormIsRead() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = ZonedDateTime.now(ZoneOffset.UTC).plusDays(1).withHour(10).withMinute(0).withSecond(0).withNano(0);
    Event meeting = createAcceptedMeeting("Meeting A", day, day.plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day.plusHours(4), day.plusHours(5), false, ZoneId.of("UTC"), moverId, attendeeId);
    Event date = computedDates(series, day, day).get(0);
    String dateKey = AgendaEventClashAlertService.eventKey(date);

    date.setStart(day.plusMinutes(30));
    date.setEnd(day.plusMinutes(90));
    eventUpdateReference.set(null);
    Event saved = agendaEventService.createEvent(date, List.of(), List.of(), List.of(), null, null, false, moverId);

    assertTrue("the date has a row", saved.getId() > 0);
    assertNotNull("the save broadcast an update", eventUpdateReference.get());
    assertEquals(saved.getId(), eventUpdateReference.get().getEventId());
    List<Map<String, String>> candidates = handedOver(eventUpdateReference.get());
    List<Map<String, String>> clashes = candidates.stream().filter(candidate -> candidate.get("item") != null).toList();
    assertEquals("one clash is handed over: " + candidates, 1, clashes.size());
    assertEquals(Set.of(AgendaEventClashAlertService.eventKey(meeting), dateKey), Set.of(clashes.get(0).get("item").split("\\|")));

    // the alert's link outlives the row (EXO-98628)
    String link = clashes.get(0).get("link");
    ZonedDateTime occurrenceId = dateOfLink(link, series.getId());
    assertEquals(day.plusHours(4).toInstant(), occurrenceId.toInstant());
    assertEquals(saved.getId(), agendaEventService.getEventOccurrence(series.getId(), occurrenceId, ZoneOffset.UTC, attendeeId).getId());

    restartTransaction();
    agendaEventStorage.deleteEventById(saved.getId());
    restartTransaction();
    Event computed = agendaEventService.getEventOccurrence(series.getId(), occurrenceId, ZoneOffset.UTC, attendeeId);
    assertEquals(0, computed.getId());
    assertEquals(day.plusHours(4).toInstant(), computed.getStart().toInstant());

    Event again = agendaEventService.saveEventExceptionalOccurrence(series.getId(), occurrenceId);
    assertNotEquals(saved.getId(), again.getId());
    assertEquals(again.getId(), agendaEventService.getEventOccurrence(series.getId(), occurrenceId, ZoneOffset.UTC, attendeeId).getId());
    assertEquals(link, AgendaEventClashAlertService.eventPath(again));
  }

  /**
   * One date of a series that clashes where the series puts it, moved away and
   * back once the attendee accepted it again: the clash is retired, then handed
   * over again under the same key. The attendee's decline of that date alone
   * retires it.
   * <p>
   * Mutants: a date of a series skipped on a change, or on an answer.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testDateMovedBackThenDeclined() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = ZonedDateTime.now(ZoneOffset.UTC).plusDays(1).withHour(10).withMinute(0).withSecond(0).withNano(0);
    Event meeting = createAcceptedMeeting("Meeting A", day.plusMinutes(30), day.plusMinutes(90), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    Event date = computedDates(series, day, day).get(0);
    String dateKey = AgendaEventClashAlertService.eventKey(date);
    Event stored = agendaEventService.saveEventExceptionalOccurrence(series.getId(), date.getOccurrence().getId());

    List<Map<String, String>> away = handedOver(change(stored, datesOf(stored, day.plusHours(6)), moverId));
    assertEquals("", keptBy(away, dateKey));

    agendaEventAttendeeService.sendEventResponse(stored.getId(), attendeeId, EventAttendeeResponse.ACCEPTED);
    List<Map<String, String>> back = handedOver(change(stored, datesOf(stored, day), moverId));
    List<Map<String, String>> clashes = back.stream().filter(candidate -> candidate.get("item") != null).toList();
    assertEquals("one clash is handed over: " + back, 1, clashes.size());
    assertEquals(Set.of(AgendaEventClashAlertService.eventKey(meeting), dateKey), Set.of(clashes.get(0).get("item").split("\\|")));
    assertEquals(clashes.get(0).get("item"), keptBy(back, dateKey));

    agendaEventAttendeeService.sendEventResponse(stored.getId(), attendeeId, EventAttendeeResponse.DECLINED);
    List<Map<String, String>> declined = handedOver(clashService -> clashService.attendeeAnswered(stored.getId(), attendeeId));
    assertEquals("", keptBy(declined, dateKey));
  }

  /**
   * An all-day date with no row, moved by the form onto the day of another
   * meeting, its identifier posted past midnight, as the series gives it on a
   * day whose midnight the zone skips: the row keeps midnight, and the clash is
   * named by the key the date had before.
   * <p>
   * Mutant: the posted identifier written over the row's.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testAllDayDateMovedByTheFormKeepsItsKey() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZoneId zone = ZoneId.of("America/New_York");
    LocalDate firstDay = LocalDate.now(ZoneOffset.UTC).plusDays(2);
    LocalDate otherDay = firstDay.plusDays(5);
    ZonedDateTime meetingStart = otherDay.atTime(10, 0).atZone(ZoneOffset.UTC);
    Event meeting = createAcceptedMeeting("Meeting A", meetingStart, meetingStart.plusHours(1), moverId, attendeeId);
    ZonedDateTime start = firstDay.atStartOfDay(zone);
    Event series = createAcceptedSeries(start, start, true, zone, moverId, attendeeId);
    Event date = computedDates(series, start, start).get(0);
    String dateKey = AgendaEventClashAlertService.eventKey(date);

    date.getOccurrence().setId(date.getOccurrence().getId().plusHours(1));
    date.setStart(otherDay.atStartOfDay(zone));
    date.setEnd(otherDay.atStartOfDay(zone));
    eventUpdateReference.set(null);
    Event saved = agendaEventService.createEvent(date, List.of(), List.of(), List.of(), null, null, false, moverId);

    assertEquals(dateKey, AgendaEventClashAlertService.eventKey(agendaEventService.getEventById(saved.getId())));
    assertNotNull("the save broadcast an update", eventUpdateReference.get());
    List<Map<String, String>> candidates = handedOver(eventUpdateReference.get());
    List<Map<String, String>> clashes = candidates.stream().filter(candidate -> candidate.get("item") != null).toList();
    assertEquals("one clash is handed over: " + candidates, 1, clashes.size());
    assertEquals(Set.of(AgendaEventClashAlertService.eventKey(meeting), dateKey), Set.of(clashes.get(0).get("item").split("\\|")));
  }

  /**
   * An all-day date west and east of UTC, and a timed one on each side of the
   * change to summer time, have the same key before and after they have a row.
   * <p>
   * Mutant: the key read from the date's start.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testDateKeepsItsKeyOnceStored() throws Exception { // NOSONAR
    LocalDate summerTime = LocalDate.of(LocalDate.now().getYear() + 1, 3, 31).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
    assertKeysKeptOnceStored(summerTime.minusDays(1), true, ZoneId.of("America/New_York"));
    assertKeysKeptOnceStored(summerTime.minusDays(1), true, ZoneId.of("Asia/Tokyo"));
    assertKeysKeptOnceStored(summerTime.minusDays(1), false, ZoneId.of("Europe/Paris"));
  }

  /**
   * Checks that each of three daily dates has the same key computed from its
   * series and read from its row, and that no two dates share one.
   *
   * @param firstDay the first date
   * @param allDay whether the series is all-day; at 9:00 otherwise
   * @param zone the series' zone
   * @throws Exception when a write fails unexpectedly
   */
  private void assertKeysKeptOnceStored(LocalDate firstDay, boolean allDay, ZoneId zone) throws Exception { // NOSONAR
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime start = allDay ? firstDay.atStartOfDay(zone) : firstDay.atTime(9, 0).atZone(zone);
    Event series = createAcceptedSeries(start, allDay ? start : start.plusHours(1), allDay, zone, creatorId, attendeeId);
    List<Event> dates = computedDates(series, start, start.plusDays(2));
    assertEquals(3, dates.size());
    Set<String> keys = new HashSet<>();
    for (Event date : dates) {
      String key = AgendaEventClashAlertService.eventKey(date);
      Event saved = agendaEventService.saveEventExceptionalOccurrence(series.getId(), date.getOccurrence().getId());
      Event stored = agendaEventService.getEventById(saved.getId());
      assertEquals(zone + ", all-day " + allDay, key, AgendaEventClashAlertService.eventKey(stored));
      keys.add(key);
    }
    assertEquals(3, keys.size());
  }

  /**
   * Every date of a series moves by half an hour and still overlaps the
   * meeting: the open alert goes on under the date's new key with its new
   * dates, and no new clash is handed over. The series then moves away: the
   * alert is resolved.
   * <p>
   * Mutants: a change of a series asking for nothing; the alert always
   * resolved; always kept; the former key left out.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testSeriesMovedKeepsThenResolvesTheAlert() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event meeting = createAcceptedMeeting("Meeting A", day.plusDays(1), day.plusDays(1).plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    String item = itemOf(meeting, computedDates(series, day, day.plusDays(1)).get(1));

    List<Map<String, String>> kept = answered(change(series, datesOf(series, day.plusMinutes(30)), moverId), item);
    assertEquals("one answer: " + kept, 1, kept.size());
    String renamed = itemOf(meeting, computedDates(series, day, day.plusDays(1)).get(1));
    assertNotEquals(item, renamed);
    assertEquals(renamed, kept.get(0).get("refresh"));
    assertEquals(item, kept.get(0).get("former"));
    assertEquals("false", kept.get(0).get("reopen"));
    assertEquals(testuser2Identity.getRemoteId(), kept.get(0).get("user"));
    assertEquals(day.plusDays(1).plusMinutes(30).toInstant().toString(), kept.get(0).get("start"));

    assertResolved(answered(change(series, datesOf(series, day.plusHours(6)), moverId), renamed), renamed);
  }

  /**
   * "This and upcoming" with the same dates: the dates pass to another series,
   * and the alert goes on under the key they have there. A second one, that
   * moves them away, resolves it.
   * <p>
   * Mutant: the shortened series not naming its continuation, so the alert is
   * resolved while the clash stands.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testSplitSeriesCarriesTheAlertToTheContinuation() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event meeting = createAcceptedMeeting("Meeting A", day.plusDays(2), day.plusDays(2).plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    String item = itemOf(meeting, computedDates(series, day, day.plusDays(2)).get(2));

    Event continuation = split(series, day.plusDays(1), day.plusDays(1), moverId);
    AgendaEventModification shortened = eventUpdateReference.get();
    assertEquals(series.getId(), shortened.getEventId());
    assertEquals(continuation.getId(), shortened.getFollowingEventId());
    List<Map<String, String>> kept = answered(shortened, item);
    assertEquals("one answer: " + kept, 1, kept.size());
    assertEquals(item, kept.get(0).get("former"));
    String renamed = kept.get(0).get("refresh");
    assertTrue(renamed, renamed.contains("event:" + continuation.getId() + "@" + day.plusDays(2).toEpochSecond()));

    split(continuation, day.plusDays(2), day.plusDays(2).plusHours(6), moverId);
    assertResolved(answered(eventUpdateReference.get(), renamed), renamed);
  }

  /**
   * A series that ends before the date, as "cancel this and upcoming" does it,
   * deletes the alert on that date, a resolved one too, and keeps the one on an
   * earlier date. A later change, that ends it no sooner, deletes nothing.
   * <p>
   * Mutants: a change of the recurrence alone not listened to; an end already
   * there read as a new one.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testSeriesEndedEarlierResolvesTheAlertsPastItsEnd() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event early = createAcceptedMeeting("Early", day, day.plusHours(1), moverId, attendeeId);
    Event late = createAcceptedMeeting("Late", day.plusDays(2), day.plusDays(2).plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    List<Event> dates = computedDates(series, day, day.plusDays(2));
    String earlyItem = itemOf(early, dates.get(0));
    String lateItem = itemOf(late, dates.get(2));

    AgendaEventModification ended = endAt(series, day.plusDays(1).toLocalDate(), moverId);

    assertTrue("the change says so", ended.isShortened());
    assertGone(answered(ended, lateItem), lateItem);
    assertGone(settledAnswered(told(ended), lateItem), lateItem);
    List<Map<String, String>> kept = answered(ended, earlyItem);
    assertEquals("one answer: " + kept, 1, kept.size());
    assertEquals(earlyItem, kept.get(0).get("refresh"));
    assertNull(kept.get(0).get("former"));

    AgendaEventModification moved = change(series, datesOf(series, day.plusMinutes(15)), moverId);
    assertFalse("an end already there is no news", moved.isShortened());
    assertResolved(answered(moved, lateItem), lateItem);
    assertTrue("nobody is out of it", settledRequests(told(moved)).isEmpty());
  }

  /**
   * A cancelled series and a deleted one each delete the alert, a resolved one
   * too; one the attendee declines resolves it; an acceptance of the whole
   * series keeps it, or opens it again after a decline.
   * <p>
   * Mutants: the answer not read; the delete of a series asking for nothing; a
   * decline read as gone.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testSeriesCancelledDeclinedOrDeletedResolvesTheAlert() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event meeting = createAcceptedMeeting("Meeting A", day, day.plusHours(1), moverId, attendeeId);

    Event declined = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    String item = itemOf(meeting, computedDates(declined, day, day).get(0));
    List<Map<String, String>> kept = answered(service -> service.attendeeAnswered(declined.getId(), attendeeId), item);
    assertEquals(item, kept.get(0).get("refresh"));
    agendaEventAttendeeService.sendEventResponse(declined.getId(), attendeeId, EventAttendeeResponse.DECLINED);
    assertResolved(answered(service -> service.attendeeAnswered(declined.getId(), attendeeId), item), item);
    agendaEventAttendeeService.sendEventResponse(declined.getId(), attendeeId, EventAttendeeResponse.ACCEPTED);
    List<Map<String, String>> back = answered(service -> service.attendeeAnswered(declined.getId(), attendeeId), item);
    assertEquals("one answer: " + back, 1, back.size());
    assertEquals(item, back.get(0).get("refresh"));
    assertEquals("true", back.get(0).get("reopen"));

    Event cancelled = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    String cancelledItem = itemOf(meeting, computedDates(cancelled, day, day).get(0));
    AgendaEventModification cancellation = change(cancelled, Map.of("status", List.of(EventStatus.CANCELLED.name())), moverId);
    assertGone(answered(cancellation, cancelledItem), cancelledItem);
    assertGone(settledAnswered(told(cancellation), cancelledItem), cancelledItem);

    Event deleted = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    String deletedItem = itemOf(meeting, computedDates(deleted, day, day).get(0));
    eventDeletionReference.set(null);
    // A delete comes in its own request, not in the one that created the series
    RequestLifeCycle.restartTransaction();
    EventAttendeeList people = agendaEventAttendeeService.getEventAttendees(deleted.getId());
    agendaEventService.deleteEventById(deleted.getId(), moverId);
    AgendaEventModification deletion = eventDeletionReference.get();
    assertNotNull("the delete was broadcast", deletion);
    assertGone(answered(service -> service.eventDeleted(deleted.getId(), deletion.getFormerEvent(), null), deletedItem),
               deletedItem);
    assertGone(settledAnswered(handedOver(service -> service.eventDeleted(deleted.getId(), deletion.getFormerEvent(), people)),
                               deletedItem),
               deletedItem);
  }

  /**
   * A meeting that isn't repeated, once cancelled, deletes the alert of an
   * attendee who still has their row on it: one request asks for theirs, open
   * or resolved.
   * <p>
   * Mutant: a cancelled meeting read as one that still stands.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testCancelledSingleMeetingDeletesTheAlert() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event meeting = createAcceptedMeeting("Meeting A", day, day.plusHours(1), moverId, attendeeId);
    Event cancelled = createAcceptedMeeting("Meeting B", day, day.plusHours(1), moverId, attendeeId);
    String item = itemOf(meeting, cancelled);
    AgendaEventModification cancellation = change(cancelled, Map.of("status", List.of(EventStatus.CANCELLED.name())), moverId);
    assertTrue("the attendee keeps their row",
               agendaEventAttendeeService.getEventAttendees(cancelled.getId())
                                         .getEventAttendees()
                                         .stream()
                                         .anyMatch(attendee -> attendee.getIdentityId() == attendeeId));
    assertGone(settledAnswered(told(cancellation), item), item);
  }

  /**
   * A series that gives other days resolves the alert on a day it no longer
   * gives: the meeting is still the user's. So does one moved earlier with its
   * end, which is no sooner end, though the date is past it.
   * <p>
   * Mutants: a date no longer given read as gone; an end that moved with the
   * series read as a sooner one.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testSeriesOnOtherDaysResolvesTheAlert() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock().plusDays(7);
    Event meeting = createAcceptedMeeting("Meeting A", day.plusDays(1), day.plusDays(1).plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    String item = itemOf(meeting, computedDates(series, day, day.plusDays(1)).get(1));
    AgendaEventModification everyOtherDay = save(series, toSave -> toSave.getRecurrence().setInterval(2), moverId);
    assertFalse(everyOtherDay.isShortened());
    assertResolved(answered(everyOtherDay, item), item);

    Event ending = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    String endingItem = itemOf(meeting, computedDates(ending, day, day.plusDays(1)).get(1));
    save(ending, toSave -> {
      toSave.getRecurrence().setCount(0);
      toSave.getRecurrence().setUntil(day.plusDays(2).toLocalDate());
    }, moverId);
    AgendaEventModification earlier = save(ending, toSave -> {
      toSave.setStart(day.minusDays(4));
      toSave.setEnd(day.minusDays(4).plusHours(1));
      toSave.getRecurrence().setUntil(day.minusDays(2).toLocalDate());
    }, moverId);
    assertFalse("the end moved with the series", earlier.isShortened());
    assertResolved(answered(earlier, endingItem), endingItem);
  }

  /**
   * A meeting renamed keeps its alert, which gets the present titles, on a
   * single meeting, on one date of a series and on the whole series; the clash
   * of an attendee a move left to answer again stands too.
   * <p>
   * Mutants: the title not listened to; told as a change, which closes the
   * clash of who has to answer again; one date asked for by its row's id.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testRenamedMeetingGivesTheAlertItsPresentTitle() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event meeting = createAcceptedMeeting("Meeting A", day, day.plusHours(1), moverId, attendeeId);
    Event single = createAcceptedMeeting("Meeting B", day, day.plusHours(1), moverId, attendeeId);
    String item = itemOf(meeting, single);
    change(single, datesOf(single, day.plusMinutes(30)), moverId);
    assertEquals(EventAttendeeResponse.NEEDS_ACTION,
                 agendaEventAttendeeService.getEventResponse(single.getId(), null, attendeeId));
    assertRenamed(answered(change(single, Map.of("summary", List.of("Budget")), moverId), item), item, "Budget");

    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    Event date = computedDates(series, day, day).get(0);
    String dateItem = itemOf(meeting, date);
    assertRenamed(answered(change(series, Map.of("summary", List.of("Weekly")), moverId), dateItem), dateItem, "Weekly");
    Event stored = agendaEventService.saveEventExceptionalOccurrence(series.getId(), date.getOccurrence().getId());
    assertRenamed(answered(change(stored, Map.of("summary", List.of("This one")), moverId), dateItem), dateItem, "This one");
  }

  /**
   * An attendee taken out of a meeting, of one date of a series or of the whole
   * series has the alerts on it deleted, resolved ones included; the other
   * attendees' are not read, nor those on the series' other dates when one date
   * alone changed.
   * <p>
   * Mutants: a removal not listened to; the removed ones not recorded by the
   * save; a missing row read as a decline.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testRemovedAttendeeHasTheAlertDeleted() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event meeting = createAcceptedMeeting("Meeting A", day, day.plusHours(1), moverId, attendeeId);
    Event single = createAcceptedMeeting("Meeting B", day, day.plusHours(1), moverId, attendeeId);
    String item = itemOf(meeting, single);
    assertGone(settledAnswered(told(without(single, attendeeId, moverId)), item), item);

    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    List<Event> dates = computedDates(series, day, day.plusDays(1));
    String dateItem = itemOf(meeting, dates.get(0));
    Event stored = agendaEventService.saveEventExceptionalOccurrence(series.getId(), dates.get(0).getOccurrence().getId());
    List<Map<String, String>> toldOfTheDate = told(without(stored, attendeeId, moverId));
    assertGone(settledAnswered(toldOfTheDate, dateItem), dateItem);
    assertEquals(List.of(AgendaEventClashAlertService.eventKey(dates.get(0))),
                 settledRequests(toldOfTheDate).stream().map(request -> request.get("recheck")).toList());

    Event next = createAcceptedMeeting("Next day", day.plusDays(1), day.plusDays(1).plusHours(1), moverId, attendeeId);
    String nextItem = itemOf(next, dates.get(1));
    assertGone(settledAnswered(told(without(series, attendeeId, moverId)), nextItem), nextItem);
  }

  /**
   * "This and upcoming" without an attendee: their alerts from there on are
   * deleted, the ones before it stay, a resolved one resolved. Those of who
   * goes on are not read again.
   * <p>
   * Mutants: the continuation's people not read; an earlier date read there.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testSplitWithoutAnAttendeeDeletesTheirNextAlertsOnly() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event early = createAcceptedMeeting("Early", day, day.plusHours(1), moverId, attendeeId);
    Event late = createAcceptedMeeting("Late", day.plusDays(2), day.plusDays(2).plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    List<Event> dates = computedDates(series, day, day.plusDays(2));
    String earlyItem = itemOf(early, dates.get(0));
    String lateItem = itemOf(late, dates.get(2));

    Event edits = agendaEventService.getEventById(series.getId()).clone();
    edits.setStart(day.plusDays(1));
    edits.setEnd(day.plusDays(1).plusHours(1));
    eventUpdateReference.set(null);
    agendaEventService.splitEvent(series.getId(),
                                  new EventSplit(edits, null, null, List.of(), new HashSet<>(Set.of(attendeeId)), null),
                                  day.plusDays(1),
                                  false,
                                  false,
                                  moverId);
    AgendaEventModification shortened = eventUpdateReference.get();
    assertEquals(Set.of(attendeeId), shortened.getRemovedIdentityIds());

    assertGone(answered(shortened, lateItem), lateItem);
    assertGone(settledAnswered(told(shortened), lateItem), lateItem);
    agendaEventAttendeeService.sendEventResponse(early.getId(), attendeeId, EventAttendeeResponse.DECLINED);
    assertResolved(settledAnswered(told(shortened), earlyItem), earlyItem);
  }

  /**
   * "This and upcoming" that moves the dates away from the meeting resolves the
   * alert of who goes on, and has no resolved one read again.
   * <p>
   * Mutant: the end of the split series read as its last dates being gone.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testSplitThatMovesTheDatesAwayDeletesNothing() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event late = createAcceptedMeeting("Late", day.plusDays(2), day.plusDays(2).plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    String item = itemOf(late, computedDates(series, day, day.plusDays(2)).get(2));

    split(series, day.plusDays(1), day.plusDays(1).plusHours(6), moverId);

    AgendaEventModification shortened = eventUpdateReference.get();
    assertTrue("the series ends sooner", shortened.isShortened());
    assertResolved(answered(shortened, item), item);
    assertTrue("nobody is out of it", settledRequests(told(shortened)).isEmpty());
  }

  /**
   * A single meeting that becomes a series keeps its alert, under the key of
   * its first date.
   * <p>
   * Mutant: the key it had as a single meeting not read.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testMeetingMadeASeriesKeepsItsAlert() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event meeting = createAcceptedMeeting("Meeting A", day, day.plusHours(1), moverId, attendeeId);
    Event single = createAcceptedMeeting("Meeting B", day, day.plusHours(1), moverId, attendeeId);
    String item = itemOf(meeting, single);

    Event toSave = agendaEventService.getEventById(single.getId(), null, moverId);
    toSave.setRecurrence(newEventInstance(day, day.plusHours(1), false).getRecurrence());
    eventUpdateReference.set(null);
    agendaEventService.updateEvent(toSave,
                                   agendaEventAttendeeService.getEventAttendees(single.getId()).getEventAttendees(),
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   moverId);

    List<Map<String, String>> kept = answered(eventUpdateReference.get(), item);
    assertEquals("one answer: " + kept, 1, kept.size());
    assertEquals(item, kept.get(0).get("former"));
    assertTrue(kept.toString(), kept.get(0).get("refresh").contains("event:" + single.getId() + "@" + day.toEpochSecond()));
  }

  /**
   * One date the user moved alone stays where they put it when the series
   * moves: it is read from its row, not from the series.
   * <p>
   * Mutant: the row of a date not read.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testDateWithARowIsReadFromItsRow() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event meeting = createAcceptedMeeting("Meeting A", day, day.plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    Event date = computedDates(series, day, day).get(0);
    String item = itemOf(meeting, date);
    assertEquals(item, answered(service -> service.seriesChanged(series.getId(), 0, true, false), item).get(0).get("refresh"));

    Event stored = agendaEventService.saveEventExceptionalOccurrence(series.getId(), date.getOccurrence().getId());
    change(stored, datesOf(stored, day.plusHours(6)), moverId);

    assertResolved(answered(service -> service.seriesChanged(series.getId(), 0, true, false), item), item);
  }

  /**
   * Both meetings are dates of a series: the one that did not change is read
   * by its own date.
   * <p>
   * Mutant: the other side read as a single meeting.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testTwoSeriesAreReadByTheirDates() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    Event other = createAcceptedSeries(day.plusMinutes(30), day.plusMinutes(90), false, ZoneId.of("UTC"), moverId, attendeeId);
    Event otherDate = computedDates(other, day, day.plusDays(1)).get(1);
    String item = itemOf(otherDate, computedDates(series, day, day.plusDays(1)).get(1));

    List<Map<String, String>> kept = answered(change(series, datesOf(series, day.plusMinutes(15)), moverId), item);
    assertEquals("one answer: " + kept, 1, kept.size());
    assertNotNull(kept.toString(), kept.get(0).get("refresh"));
    assertTrue(kept.toString(), kept.get(0).get("refresh").contains(AgendaEventClashAlertService.eventKey(otherDate)));
    assertEquals(otherDate.getStart().toInstant().toString(), kept.get(0).get("otherStart"));
  }

  /**
   * All-day series west and east of UTC, a timed one in Paris on each side of
   * the change to summer time, and one in Auckland, whose UTC day is the day
   * before: an unchanged clash is found and keeps its key.
   * <p>
   * Mutants: a date read by its UTC day; an all-day date read in the series'
   * zone.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testAnUnchangedClashKeepsItsKeyInEveryZone() throws Exception { // NOSONAR
    LocalDate summerTime = LocalDate.of(LocalDate.now().getYear() + 1, 3, 31).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
    assertClashesKept(summerTime.minusDays(1), true, ZoneId.of("America/New_York"));
    assertClashesKept(summerTime.minusDays(1), true, ZoneId.of("Asia/Tokyo"));
    assertClashesKept(summerTime.minusDays(1), true, ZoneId.of("Europe/Paris"));
    assertClashesKept(summerTime.minusDays(1), false, ZoneId.of("Europe/Paris"));
    assertClashesKept(summerTime.minusDays(1), false, ZoneId.of("Pacific/Auckland"));
  }

  /**
   * An all-day date on the day the clock goes forward, an hour short, is that
   * day alone: once the series ends with it, the alert on the day after is
   * deleted, not passed to it.
   * <p>
   * Mutant: the last day of a date read from its computed end.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testAnAllDayDateOfAShortDayIsThatDayAlone() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZoneId zone = ZoneId.of("Europe/Paris");
    LocalDate shortDay = LocalDate.of(LocalDate.now().getYear() + 1, 3, 31).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
    ZonedDateTime start = shortDay.minusDays(1).atStartOfDay(zone);
    ZonedDateTime dayAfter = shortDay.plusDays(1).atTime(10, 0).atZone(ZoneOffset.UTC);
    Event meeting = createAcceptedMeeting("Meeting A", dayAfter, dayAfter.plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(start, start, true, zone, moverId, attendeeId);
    String item = itemOf(meeting, computedDates(series, start, start.plusDays(2)).get(2));

    assertGone(answered(endAt(series, shortDay, moverId), item), item);
  }

  /**
   * @param series a series
   * @param lastDay its new last day
   * @param userId the user who changes it
   * @return the change, as broadcast
   * @throws Exception when a write fails unexpectedly
   */
  private AgendaEventModification endAt(Event series, LocalDate lastDay, long userId) throws Exception { // NOSONAR
    return save(series, toSave -> toSave.getRecurrence().setUntil(lastDay), userId);
  }

  /**
   * @param series a series
   * @param edit what changes on it
   * @param userId the user who changes it
   * @return the change, as broadcast
   * @throws Exception when a write fails unexpectedly
   */
  private AgendaEventModification save(Event series, Consumer<Event> edit, long userId) throws Exception { // NOSONAR
    Event toSave = agendaEventService.getEventById(series.getId(), null, userId);
    edit.accept(toSave);
    eventUpdateReference.set(null);
    agendaEventService.updateEvent(toSave,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   userId);
    AgendaEventModification ended = eventUpdateReference.get();
    assertNotNull("the change was broadcast", ended);
    return ended;
  }

  /**
   * Checks that a clash on each of three daily dates is kept as it is when the
   * series is checked.
   *
   * @param firstDay the first date
   * @param allDay whether the series is all-day; at 9:00 otherwise
   * @param zone the series' zone
   * @throws Exception when a write fails unexpectedly
   */
  private void assertClashesKept(LocalDate firstDay, boolean allDay, ZoneId zone) throws Exception { // NOSONAR
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime start = allDay ? firstDay.atStartOfDay(zone) : firstDay.atTime(9, 0).atZone(zone);
    Event series = createAcceptedSeries(start, allDay ? start : start.plusHours(1), allDay, zone, creatorId, attendeeId);
    List<Event> dates = computedDates(series, start, start.plusDays(2));
    assertEquals(3, dates.size());
    for (int i = 0; i < 3; i++) {
      // An all-day date is a whole UTC day in the calendar. The meeting is at
      // an hour of it that is another day in the series' zone
      int hour = firstDay.atStartOfDay(zone).getOffset().getTotalSeconds() < 0 ? 2 : 20;
      ZonedDateTime meetingStart = allDay ? firstDay.plusDays(i).atTime(hour, 0).atZone(ZoneOffset.UTC)
                                          : firstDay.plusDays(i).atTime(9, 30).atZone(zone);
      Event meeting = createAcceptedMeeting("Meeting " + i, meetingStart, meetingStart.plusHours(1), creatorId, attendeeId);
      String item = itemOf(meeting, dates.get(i));
      List<Map<String, String>> kept = answered(service -> service.seriesChanged(series.getId(), 0, true, false), item);
      assertEquals(zone + ", all-day " + allDay + ": " + kept, 1, kept.size());
      assertEquals(zone + ", all-day " + allDay, item, kept.get(0).get("refresh"));
      assertNull(kept.get(0).get("former"));
    }
  }

  /** @return tomorrow at 10:00 UTC */
  private static ZonedDateTime tenOClock() {
    return ZonedDateTime.now(ZoneOffset.UTC).plusDays(1).withHour(10).withMinute(0).withSecond(0).withNano(0);
  }

  /**
   * @param meeting a meeting
   * @param date another one
   * @return the item key of their clash
   */
  private static String itemOf(Event meeting, Event date) {
    String first = AgendaEventClashAlertService.eventKey(meeting);
    String second = AgendaEventClashAlertService.eventKey(date);
    return first.compareTo(second) < 0 ? first + "|" + second : second + "|" + first;
  }

  /**
   * Splits a series from one of its dates, as "this and upcoming" does it.
   *
   * @param series the series
   * @param splitFrom the first date that changes
   * @param start that date's new start
   * @param userId the user who changes it
   * @return the series that holds the following dates
   * @throws Exception when a write fails unexpectedly
   */
  private Event split(Event series, ZonedDateTime splitFrom, ZonedDateTime start, long userId) throws Exception { // NOSONAR
    Event edits = agendaEventService.getEventById(series.getId()).clone();
    edits.setStart(start);
    edits.setEnd(start.plusHours(1));
    eventUpdateReference.set(null);
    Event continuation = agendaEventService.splitEvent(series.getId(),
                                                       new EventSplit(edits, null, null, List.of(), new HashSet<>(), null),
                                                       splitFrom,
                                                       false,
                                                       false,
                                                       userId);
    assertNotNull("the shortened series was broadcast", eventUpdateReference.get());
    return continuation;
  }

  /**
   * A person invited to one date of a series only is still in it once "this and
   * upcoming" moves it away: the alert is resolved, not deleted.
   * <p>
   * Mutant: the date looked for in the former series alone.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testSplitKeepsTheResolvedAlertOfWhoIsInOneDateOnly() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event late = createAcceptedMeeting("Late", day.plusDays(2), day.plusDays(2).plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    Event date = computedDates(series, day, day.plusDays(2)).get(2);
    String item = itemOf(late, date);
    without(series, attendeeId, moverId);
    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), date.getOccurrence().getId());
    List<EventAttendee> people = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(row.getId()).getEventAttendees());
    assertTrue(people.stream().noneMatch(attendee -> attendee.getIdentityId() == attendeeId));
    people.add(new EventAttendee(0, row.getId(), attendeeId, null));
    agendaEventService.updateEvent(agendaEventService.getEventById(row.getId(), null, moverId),
                                   people,
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   moverId);
    agendaEventAttendeeService.sendEventResponse(row.getId(), attendeeId, EventAttendeeResponse.ACCEPTED);

    split(series, day.plusDays(1), day.plusDays(1).plusHours(6), moverId);
    assertResolved(answered(eventUpdateReference.get(), item), item);
  }

  /**
   * East of UTC, a series that ends sooner and gives fewer days still goes on
   * after the alert's day when only its last date is left: the alert is
   * resolved, and deleted on a day past that last date. The same holds for a
   * series that ends by a number of dates.
   * <p>
   * Mutants: the last date lost with the end's UTC day; a lower count not read
   * as a sooner end.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testLastDateEastOfUtcIsReadBeforeTheAlertIsGone() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZoneId zone = ZoneId.of("Australia/Brisbane");
    ZonedDateTime day = LocalDate.now().plusDays(3).atTime(8, 0).atZone(zone);
    Event before = createAcceptedMeeting("Before the last", day.plusDays(5), day.plusDays(5).plusHours(1), moverId, attendeeId);
    Event after = createAcceptedMeeting("After the last", day.plusDays(7), day.plusDays(7).plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, zone, moverId, attendeeId);
    save(series, toSave -> toSave.getRecurrence().setUntil(day.plusDays(10).toLocalDate()), moverId);
    String beforeItem = itemOf(before, computedDates(agendaEventService.getEventById(series.getId()), day.plusDays(5), day.plusDays(5)).get(0));
    String afterItem = itemOf(after, computedDates(agendaEventService.getEventById(series.getId()), day.plusDays(7), day.plusDays(7)).get(0));
    // Days 0, 3 and 6
    AgendaEventModification ended = save(series, toSave -> {
      toSave.getRecurrence().setInterval(3);
      toSave.getRecurrence().setCount(0);
      toSave.getRecurrence().setUntil(day.plusDays(6).toLocalDate());
    }, moverId);
    assertTrue(ended.isShortened());
    assertResolved(answered(ended, beforeItem), beforeItem);
    assertGone(answered(ended, afterItem), afterItem);

    Event counted = createAcceptedSeries(day, day.plusHours(1), false, zone, moverId, attendeeId);
    save(counted, toSave -> toSave.getRecurrence().setUntil(day.plusDays(10).toLocalDate()), moverId);
    String countedItem = itemOf(after, computedDates(agendaEventService.getEventById(counted.getId()), day.plusDays(7), day.plusDays(7)).get(0));
    AgendaEventModification nine = save(counted, toSave -> {
      toSave.getRecurrence().setUntil(null);
      toSave.getRecurrence().setCount(9);
    }, moverId);
    assertNotNull(answered(nine, countedItem).get(0).get("refresh"));
    AgendaEventModification three = save(counted, toSave -> toSave.getRecurrence().setCount(3), moverId);
    assertTrue(three.isShortened());
    assertGone(answered(three, countedItem), countedItem);
  }

  /**
   * A date of a series deleted from the page, then restored by "Undo", has its
   * clash told again as a new one to who accepts both, who restored it included:
   * their alert was deleted too.
   * <p>
   * Mutants: the clash only refreshed, though its alert was deleted; the change
   * not read as a restoration; who restored it left out.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testUndoneDeletionTellsTheClashAgain() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime day = tenOClock();
    Event meeting = createAcceptedMeeting("Meeting A", day, day.plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    // the organiser is in both too
    for (Event organised : List.of(meeting, series)) {
      List<EventAttendee> people = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(organised.getId()).getEventAttendees());
      if (people.stream().noneMatch(attendee -> attendee.getIdentityId() == moverId)) {
        people.add(new EventAttendee(0, organised.getId(), moverId, null));
        agendaEventService.updateEvent(agendaEventService.getEventById(organised.getId(), null, moverId),
                                       people,
                                       null,
                                       null,
                                       null,
                                       null,
                                       false,
                                       moverId);
      }
      agendaEventAttendeeService.sendEventResponse(organised.getId(), moverId, EventAttendeeResponse.ACCEPTED);
    }
    Event date = computedDates(series, day, day).get(0);
    String item = itemOf(meeting, date);
    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), date.getOccurrence().getId());

    AgendaEventModification deleted = change(row, Map.of("status", List.of(EventStatus.CANCELLED.name())), moverId);
    assertFalse(deleted.isRestored());
    assertGone(settledAnswered(told(deleted), item), item);

    AgendaEventModification undone = change(row, Map.of("status", List.of(EventStatus.CONFIRMED.name())), moverId);
    List<Map<String, String>> clashes = told(undone).stream().filter(map -> map.get("item") != null).toList();
    assertEquals("one new clash each: " + clashes, 2, clashes.size());
    assertEquals(Set.of(testuser1Identity.getRemoteId(), testuser2Identity.getRemoteId()),
                 clashes.stream().map(map -> map.get("user")).collect(Collectors.toSet()));
    assertTrue(clashes.stream().allMatch(map -> item.equals(map.get("item")) && map.get("state") != null));
  }

  /**
   * An end that moves with its series is no sooner end, whatever the time zone:
   * the series' first day is its own, not the UTC one. One day less is a sooner
   * end though the hour changes too.
   * <p>
   * Mutant: the first day read in UTC.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testAnEndMovedWithItsSeriesIsNoSoonerEndEastOfUtc() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    ZoneId zone = ZoneId.of("Australia/Brisbane");
    ZonedDateTime eight = LocalDate.now().plusDays(9).atTime(8, 0).atZone(zone);
    Event series = createAcceptedSeries(eight, eight.plusHours(1), false, zone, moverId, attendeeId);
    save(series, toSave -> toSave.getRecurrence().setUntil(eight.plusDays(5).toLocalDate()), moverId);

    ZonedDateTime dayBefore = eight.minusDays(1).withHour(11);
    AgendaEventModification moved = save(series, toSave -> {
      toSave.setStart(dayBefore);
      toSave.setEnd(dayBefore.plusHours(1));
      toSave.getRecurrence().setUntil(eight.plusDays(4).toLocalDate());
    }, moverId);
    assertFalse("the end moved with the series", moved.isShortened());

    AgendaEventModification ended = save(series, toSave -> {
      toSave.setStart(dayBefore.withHour(8));
      toSave.setEnd(dayBefore.withHour(9));
      toSave.getRecurrence().setUntil(eight.plusDays(3).toLocalDate());
    }, moverId);
    assertTrue("a day less", ended.isShortened());
  }

  /**
   * A series made monthly on the 31st, a number of times, goes on after the end
   * it stores, since some months have no such day: the alert on a day before
   * its last date is resolved, not deleted.
   * <p>
   * Mutant: the dates read up to the stored end.
   *
   * @throws Exception when a write fails unexpectedly
   */
  @Test
  public void testSeriesThatSkipsMonthsIsReadPastItsStoredEnd() throws Exception { // NOSONAR
    long moverId = Long.parseLong(testuser1Identity.getId());
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    int year = LocalDate.now().getYear() + 1;
    ZonedDateTime day = LocalDate.of(year, 1, 31).atTime(10, 0).atZone(ZoneId.of("UTC"));
    ZonedDateTime september = LocalDate.of(year, 9, 12).atTime(10, 0).atZone(ZoneId.of("UTC"));
    Event meeting = createAcceptedMeeting("Meeting A", september, september.plusHours(1), moverId, attendeeId);
    Event series = createAcceptedSeries(day, day.plusHours(1), false, ZoneId.of("UTC"), moverId, attendeeId);
    save(series, toSave -> toSave.getRecurrence().setUntil(LocalDate.of(year, 12, 1)), moverId);
    String item = itemOf(meeting,
                         computedDates(agendaEventService.getEventById(series.getId()), september, september).get(0));

    AgendaEventModification monthly = save(series, toSave -> {
      EventRecurrence recurrence = toSave.getRecurrence();
      recurrence.setFrequency(EventRecurrenceFrequency.MONTHLY);
      recurrence.setType(EventRecurrenceType.CUSTOM);
      recurrence.setByMonthDay(List.of("31"));
      recurrence.setUntil(null);
      recurrence.setCount(6);
    }, moverId);
    assertTrue(monthly.isShortened());
    assertFalse("it goes on in October", computedDates(agendaEventService.getEventById(series.getId()),
                                                       LocalDate.of(year, 10, 31).atTime(10, 0).atZone(ZoneId.of("UTC")),
                                                       LocalDate.of(year, 10, 31).atTime(10, 0).atZone(ZoneId.of("UTC"))).isEmpty());
    assertResolved(answered(monthly, item), item);
  }

  /**
   * Saves a meeting without one of its attendees, as the form does it.
   *
   * @param event a meeting, a date of a series or a series
   * @param removedId the identity of the attendee taken out
   * @param userId the user who saves it
   * @return the change, as broadcast
   * @throws Exception when the write fails unexpectedly
   */
  private AgendaEventModification without(Event event, long removedId, long userId) throws Exception { // NOSONAR
    List<EventAttendee> others = agendaEventAttendeeService.getEventAttendees(event.getId())
                                                           .getEventAttendees()
                                                           .stream()
                                                           .filter(attendee -> attendee.getIdentityId() != removedId)
                                                           .toList();
    eventUpdateReference.set(null);
    agendaEventService.updateEvent(agendaEventService.getEventById(event.getId(), null, userId),
                                   new ArrayList<>(others),
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   userId);
    AgendaEventModification modification = eventUpdateReference.get();
    assertNotNull("the save was broadcast", modification);
    assertEquals(Set.of(removedId), modification.getRemovedIdentityIds());
    return modification;
  }

  /**
   * @param modification a change of a meeting, as broadcast
   * @return what the listener has the clash service hand over for it
   */
  private List<Map<String, String>> told(AgendaEventModification modification) {
    return handedOver(service -> tell(service, modification));
  }

  /**
   * @param service a clash service
   * @param modification a change its listener tells it of
   */
  private static void tell(AgendaEventClashAlertService service, AgendaEventModification modification) {
    AgendaEventClashAlertListener listener = new AgendaEventClashAlertListener();
    ReflectionTestUtils.setField(listener, "clashAlertService", service);
    listener.onEvent(new org.exoplatform.services.listener.Event<>(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, modification, null));
  }

  /**
   * @param told what a change handed over
   * @return the requests for the attendee's alerts, the resolved ones included
   */
  private List<Map<String, String>> settledRequests(List<Map<String, String>> told) {
    return told.stream()
               .filter(map -> "true".equals(map.get("settled")) && testuser2Identity.getRemoteId().equals(map.get("user")))
               .toList();
  }

  /**
   * Plays EVA's part for a resolved alert.
   *
   * @param told what a change handed over
   * @param item the attendee's only alert, resolved
   * @return what agenda answers for it
   */
  private List<Map<String, String>> settledAnswered(List<Map<String, String>> told, String item) {
    List<Map<String, String>> requests = settledRequests(told);
    assertEquals("one request for the attendee: " + told, 1, requests.size());
    return sentBack(requests.get(0), item);
  }

  /**
   * @param modification a change of a series, as broadcast
   * @param item the attendee's only open alert
   * @return what agenda answers once EVA sent that alert back
   */
  private List<Map<String, String>> answered(AgendaEventModification modification, String item) {
    return answered(service -> tell(service, modification), item);
  }

  /**
   * Plays EVA's part: the request a change makes must name the series of the
   * alert, which is then sent back with the request's fields.
   *
   * @param change what tells the clash service of the change
   * @param item the attendee's only open alert
   * @return what agenda answers for it
   */
  private List<Map<String, String>> answered(Consumer<AgendaEventClashAlertService> change, String item) {
    List<Map<String, String>> requests = handedOver(change).stream()
                                                           .filter(map -> map.get("recheck") != null && map.get("settled") == null)
                                                           .toList();
    assertEquals("one request: " + requests, 1, requests.size());
    return sentBack(requests.get(0), item);
  }

  /**
   * @param request what agenda asks EVA for
   * @param item the attendee's alert, which it must find
   * @return what agenda answers once EVA sent that alert back
   */
  private List<Map<String, String>> sentBack(Map<String, String> request, String item) {
    String part = request.get("recheck");
    assertTrue(request + " finds " + item,
               List.of(item.split("\\|")).stream().anyMatch(key -> key.equals(part) || key.startsWith(part + "@")));
    assertTrue(request.toString(),
               request.get("user") == null || request.get("user").equals(testuser2Identity.getRemoteId()));
    Map<String, String> alert = new HashMap<>(request);
    alert.remove("recheck");
    alert.put("user", testuser2Identity.getRemoteId());
    alert.put("item", item);
    return handedOver(service -> service.checkAlert(alert));
  }

  /**
   * @param answers what agenda answered
   * @param item the alert it must resolve, and nothing else
   */
  private void assertResolved(List<Map<String, String>> answers, String item) {
    assertEquals(List.of(Map.of("user", testuser2Identity.getRemoteId(), "kind", "MEETING_CLASH", "scope", item, "keep", "")),
                 answers);
  }

  /**
   * @param answers what agenda answered
   * @param item the alert it must resolve, for an EVA of before, then delete
   */
  private void assertGone(List<Map<String, String>> answers, String item) {
    assertEquals(List.of(Map.of("user", testuser2Identity.getRemoteId(), "kind", "MEETING_CLASH", "scope", item, "keep", ""),
                         Map.of("user", testuser2Identity.getRemoteId(), "kind", "MEETING_CLASH", "gone", item)),
                 answers);
  }

  /**
   * @param answers what agenda answered
   * @param item the alert that must go on, under the same key
   * @param title the title one of its meetings must have
   */
  private static void assertRenamed(List<Map<String, String>> answers, String item, String title) {
    assertEquals("one answer: " + answers, 1, answers.size());
    assertEquals(item, answers.get(0).get("refresh"));
    assertEquals("false", answers.get(0).get("reopen"));
    assertTrue(answers.toString(), Set.of(answers.get(0).get("title"), answers.get(0).get("otherTitle")).contains(title));
  }

  /**
   * Hands a change to a clash service built with the container's services, as
   * the listener does.
   *
   * @param modification the change, as broadcast
   * @return the maps the service handed over, in order
   */
  private List<Map<String, String>> handedOver(AgendaEventModification modification) {
    boolean moved = modification.hasModifiedDate();
    return handedOver(clashService -> clashService.eventChanged(modification.getEventId(),
                                                                modification.getModifierId(),
                                                                moved ? modification.getFormerStart() : null,
                                                                moved ? modification.getFormerEnd() : null,
                                                                moved ? modification.getFormerAcceptedIdentityIds() : null));
  }

  /**
   * @param call what is asked of a clash service built with the container's
   *          services
   * @return the maps the service handed over, in order
   */
  private List<Map<String, String>> handedOver(Consumer<AgendaEventClashAlertService> call) {
    AgendaEventClashAlertService clashService = new AgendaEventClashAlertService();
    ReflectionTestUtils.setField(clashService, "eventService", agendaEventService);
    ReflectionTestUtils.setField(clashService, "attendeeService", agendaEventAttendeeService);
    ReflectionTestUtils.setField(clashService,
                                 "conflictService",
                                 new AgendaScheduleConflictServiceImpl(agendaEventService, agendaEventAttendeeService));
    ReflectionTestUtils.setField(clashService, "identityManager", identityManager);
    ReflectionTestUtils.setField(clashService, "listenerService", listenerService);

    List<Map<String, String>> candidates = new CopyOnWriteArrayList<>();
    AtomicBoolean collecting = new AtomicBoolean(true);
    listenerService.addListener(AgendaEventClashAlertService.CANDIDATE_EVENT,
                                new Listener<Object, Map<String, String>>() {
                                  @Override
                                  public void onEvent(org.exoplatform.services.listener.Event<Object, Map<String, String>> event) {
                                    if (collecting.get() && event.getData() != null) {
                                      candidates.add(event.getData());
                                    }
                                  }
                                });
    try {
      call.accept(clashService);
    } finally {
      collecting.set(false);
    }
    return candidates;
  }

  /**
   * @param candidates the maps handed over
   * @param scope a meeting's key
   * @return the clashes of that meeting the attendee's list keeps
   */
  private String keptBy(List<Map<String, String>> candidates, String scope) {
    List<String> kept = candidates.stream()
                                  .filter(candidate -> scope.equals(candidate.get("scope")))
                                  .filter(candidate -> testuser2Identity.getRemoteId().equals(candidate.get("user")))
                                  .map(candidate -> candidate.get("keep"))
                                  .toList();
    assertEquals("one list of the date for the attendee: " + candidates, 1, kept.size());
    return kept.get(0);
  }

  /**
   * @param event a meeting
   * @param start its new start
   * @return the fields that move it there, an hour long, as a drag and drop
   *         sends them
   */
  private Map<String, List<String>> datesOf(Event event, ZonedDateTime start) {
    return Map.of("start",
                  List.of(AgendaDateUtils.toRFC3339Date(start, event.getTimeZoneId(), false)),
                  "end",
                  List.of(AgendaDateUtils.toRFC3339Date(start.plusHours(1), event.getTimeZoneId(), false)));
  }

  /**
   * @param event a meeting
   * @param fields what changes
   * @param modifierId the identity of who changes it
   * @return the change, as broadcast
   * @throws Exception when the write fails unexpectedly
   */
  private AgendaEventModification change(Event event, Map<String, List<String>> fields, long modifierId) throws Exception { // NOSONAR
    eventUpdateReference.set(null);
    agendaEventService.updateEventFields(event.getId(), fields, false, false, modifierId);
    AgendaEventModification modification = eventUpdateReference.get();
    assertNotNull("the change was broadcast", modification);
    assertEquals(event.getId(), modification.getEventId());
    return modification;
  }

  /**
   * @param series a series none of whose dates in the period has a row
   * @param from the period's start
   * @param to its last day
   * @return its dates in the period, computed
   */
  private List<Event> computedDates(Event series, ZonedDateTime from, ZonedDateTime to) {
    List<Event> dates = agendaEventService.getEventOccurrencesInPeriod(agendaEventService.getEventById(series.getId()),
                                                                       from.toLocalDate().atStartOfDay(from.getZone()),
                                                                       to.toLocalDate().atTime(23, 0).atZone(to.getZone()),
                                                                       series.getTimeZoneId(),
                                                                       0);
    assertTrue("no date has a row yet", dates.stream().allMatch(date -> date.getId() == 0));
    return dates;
  }

  /**
   * Creates a confirmed daily series of three dates that takes time, and has
   * the attendee accept all of them.
   *
   * @param start its first date's start
   * @param end its first date's end
   * @param allDay whether its dates are all-day
   * @param zone its zone
   * @param creatorId the identity of its creator
   * @param attendeeId the identity of the invited user, who accepts
   * @return the created series
   * @throws Exception when a write fails unexpectedly
   */
  private Event createAcceptedSeries(ZonedDateTime start,
                                     ZonedDateTime end,
                                     boolean allDay,
                                     ZoneId zone,
                                     long creatorId,
                                     long attendeeId) throws Exception { // NOSONAR
    Event event = newEventInstance(start, end, allDay);
    event.setSummary("Series");
    event.setTimeZoneId(zone);
    event.setAvailability(EventAvailability.BUSY);
    event = createEvent(event, creatorId, testuser2Identity);
    agendaEventAttendeeService.sendEventResponse(event.getId(), attendeeId, EventAttendeeResponse.ACCEPTED);
    return event;
  }

  /**
   * Creates a confirmed single meeting that takes time, invites the attendee
   * and has her accept it.
   *
   * @param summary the meeting's title
   * @param start its start
   * @param end its end
   * @param creatorId the identity of its creator
   * @param attendeeId the identity of the invited user, who accepts
   * @return the created meeting
   * @throws Exception when a write fails unexpectedly
   */
  private Event createAcceptedMeeting(String summary,
                                      ZonedDateTime start,
                                      ZonedDateTime end,
                                      long creatorId,
                                      long attendeeId) throws Exception { // NOSONAR
    Event event = newEventInstance(start, end, false);
    event.setSummary(summary);
    event.setRecurrence(null);
    event.setAvailability(EventAvailability.BUSY);
    event = createEvent(event, creatorId, testuser2Identity);
    agendaEventAttendeeService.sendEventResponse(event.getId(), attendeeId, EventAttendeeResponse.ACCEPTED);
    assertEquals(EventAttendeeResponse.ACCEPTED, agendaEventAttendeeService.getEventResponse(event.getId(), null, attendeeId));
    return event;
  }

  /**
   * Registers a listener that keeps the last modification broadcast for an
   * event while it is switched on: the container's listener service has no
   * removal, so the switch is how the test cleans up after itself.
   *
   * @param eventId the event whose updates are kept
   * @param holder where the last modification is kept
   * @param listening the switch, turned off by the test when it is done
   */
  private void listenToUpdates(long eventId, AtomicReference<AgendaEventModification> holder, AtomicBoolean listening) {
    listenerService.addListener(Utils.POST_UPDATE_AGENDA_EVENT_EVENT,
                                new Listener<AgendaEventModification, Object>() {
                                  @Override
                                  public void onEvent(org.exoplatform.services.listener.Event<AgendaEventModification, Object> event) {
                                    if (listening.get() && event.getSource() != null && event.getSource().getEventId() == eventId) {
                                      holder.set(event.getSource());
                                    }
                                  }
                                });
  }

  /**
   * @param link an alert's link to a date of a series
   * @param seriesId the series
   * @return the date it names, as the agenda page reads it
   */
  private static ZonedDateTime dateOfLink(String link, long seriesId) {
    String prefix = "agenda?parentId=" + seriesId + "&occurrenceId=";
    assertTrue(link, link.startsWith("/portal/") && link.contains(prefix));
    return AgendaDateUtils.parseRFC3339ToZonedDateTime(link.substring(link.indexOf(prefix) + prefix.length()), ZoneOffset.UTC);
  }

}
