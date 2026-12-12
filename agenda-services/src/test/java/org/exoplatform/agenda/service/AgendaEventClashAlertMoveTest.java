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

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventAvailability;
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
      clashService.eventChanged(meetingB.getId(),
                                moverId,
                                modification.getFormerStart(),
                                modification.getFormerEnd(),
                                modification.getFormerAcceptedIdentityIds());
    } finally {
      collecting.set(false);
    }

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
