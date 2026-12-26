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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventAvailability;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.job.DailyReminderComputingJob;
import org.exoplatform.agenda.model.AgendaEventModification;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.util.AgendaDateUtils;
import org.exoplatform.agenda.util.Utils;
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
   * One date of a series that has no row yet, saved at other dates as the form
   * does it: the clash is named by the key the date had before.
   * <p>
   * Mutants: as for the date the reminder job stored.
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
}
