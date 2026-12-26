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

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventAvailability;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventAttendeeList;
import org.exoplatform.agenda.model.ScheduleConflict;
import org.exoplatform.agenda.model.ScheduleConflictEvent;
import org.exoplatform.agenda.model.ScheduleConflicts;
import org.exoplatform.agenda.util.NotificationUtils;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.services.listener.ListenerService;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.manager.IdentityManager;

/**
 * Tells EVA's alerts (EXO-97365) which attendees a moved meeting now clashes
 * for: each user who accepted it and accepted another meeting at the same
 * time. Rules only, no model. The alerts belong to the AI add-on, which this
 * one does not depend on: each clash is handed over through the
 * {@value #CANDIDATE_EVENT} event as a plain map, then one map per attendee
 * lists the clashes of the meeting that still stand, so that EVA retires the
 * ones a move, a cancellation, a decline or a delete resolved: EVA checks
 * only that a clash is still to come before it sends it. A clash is handed
 * over as a new one only when a move made it. A pair that already overlapped
 * and still does is handed over with its current dates, for the alert its
 * user may already have, and alerts no one again. So is a clash made by the
 * user's own move, as they just saw their own calendar, or by their own
 * answer: an alert they already had on it is open again. One date of a series
 * that changed alone is read as a single meeting is, under a key that stays
 * the same once the date has a row of its own. A series itself is not read: a
 * change of all its dates, or of one date and the following ones, hands over
 * nothing. An answer to several dates is read on those with a row, where
 * agenda saves it too, not on the others.
 */
@Service
public class AgendaEventClashAlertService {

  /** The event EVA's alerts listen to, with a {@code Map<String, String>} as its data. */
  public static final String       CANDIDATE_EVENT = "ai.alert.candidate";

  /** The kind of the alerts this service hands over. */
  static final String              KIND            = "MEETING_CLASH";

  private static final Log         LOG             = ExoLogger.getLogger(AgendaEventClashAlertService.class);

  /**
   * The most attendees whose clashes one change reads: each read is a
   * calendar query on the single thread every add-on's asynchronous
   * listeners share.
   */
  static final int                 MAX_ATTENDEES   = 200;

  /** The longest meeting read: the conflicts' window is a quarter at most. */
  private static final long        MAX_DAYS        = 92;

  @Autowired
  private AgendaEventService            eventService;

  @Autowired
  private AgendaEventAttendeeService    attendeeService;

  @Autowired
  private AgendaScheduleConflictService conflictService;

  @Autowired
  private IdentityManager               identityManager;

  @Autowired
  private ListenerService               listenerService;

  /**
   * Hands EVA the clashes a meeting's move makes for its attendees, and to
   * each of them the clashes of that meeting that still stand, which retires
   * the others: a move, a cancellation, a meeting over. A clash is new only
   * when the other meeting did not overlap the meeting's former dates: a
   * pair that already overlapped, or a change of status, alerts no one, but
   * an alert already kept on it gets the current dates. The user who changed
   * it gets no new clash.
   *
   * @param eventId the meeting that changed
   * @param modifierId the identity of the user who changed it
   * @param formerStart the start before the change, null when not a move
   * @param formerEnd the end before the change, null when not a move
   * @return how many clashes were handed over
   */
  public int eventChanged(long eventId, long modifierId, ZonedDateTime formerStart, ZonedDateTime formerEnd) {
    return eventChanged(eventId, modifierId, formerStart, formerEnd, null);
  }

  /**
   * Hands EVA the clashes of a meeting that changed, as
   * {@link #eventChanged(long, long, ZonedDateTime, ZonedDateTime)} does, for
   * a move that started the answers over: an attendee who had accepted the
   * meeting before the move still counts as accepting it, since the move, not
   * the attendee, took the answer back, and the clash is why they must answer
   * again.
   *
   * @param eventId the meeting that changed
   * @param modifierId the identity of the user who changed it
   * @param formerStart the start before the change, null when not a move
   * @param formerEnd the end before the change, null when not a move
   * @param formerAcceptedIdentityIds the identities that had accepted the
   *          meeting before the change, null when not read
   * @return how many clashes were handed over
   */
  public int eventChanged(long eventId,
                          long modifierId,
                          ZonedDateTime formerStart,
                          ZonedDateTime formerEnd,
                          Set<Long> formerAcceptedIdentityIds) {
    Event event = eventService.getEventById(eventId);
    if (event == null || isSeries(event)) {
      return 0;
    }
    List<EventAttendee> attendees = userAttendees(eventId);
    if (attendees.size() > MAX_ATTENDEES) {
      LOG.warn("Meeting {} has {} attendees: the clashes of the first {} only are handed to EVA's alerts",
               eventId,
               attendees.size(),
               MAX_ATTENDEES);
      attendees = attendees.subList(0, MAX_ATTENDEES);
    }
    int clashes = 0;
    for (EventAttendee attendee : attendees) {
      boolean acceptedBefore = formerStart != null && formerAcceptedIdentityIds != null
          && formerAcceptedIdentityIds.contains(attendee.getIdentityId());
      clashes += attendeeChanged(event, attendee, modifierId, formerStart, formerEnd, acceptedBefore);
    }
    return clashes;
  }

  /**
   * Hands EVA the clashes of a meeting that still stand for an attendee who
   * answered it: a decline retires them all. The attendee, who just saw
   * their calendar, gets no new clash. A meeting over for a day is not read:
   * EVA retires its clashes by itself, and an answer to a series is saved on
   * each of its past dates that has a row. The day leaves an all-day meeting
   * the time to end in every time zone.
   *
   * @param eventId the meeting answered
   * @param identityId the identity of the attendee who answered
   */
  public void attendeeAnswered(long eventId, long identityId) {
    Event event = eventService.getEventById(eventId);
    if (event == null || isSeries(event)
        || event.getEnd() != null && event.getEnd().plusDays(1).isBefore(ZonedDateTime.now(event.getEnd().getZone()))) {
      return;
    }
    userAttendees(eventId).stream()
                          .filter(attendee -> attendee.getIdentityId() == identityId)
                          .findFirst()
                          .ifPresent(attendee -> attendeeChanged(event, attendee, identityId, null, null, false));
  }

  /**
   * Retires every clash of a deleted meeting, for each of its attendees.
   *
   * @param eventId the deleted meeting
   * @param formerEvent the meeting as it was before the delete, which tells the
   *          date of a series it was; null when not known
   * @param attendees its attendees, read before the delete
   */
  public void eventDeleted(long eventId, Event formerEvent, EventAttendeeList attendees) {
    if (attendees == null) {
      return;
    }
    Set<String> scopes = new LinkedHashSet<>();
    if (formerEvent != null) {
      scopes.add(eventKey(formerEvent));
    }
    scopes.add(rowKey(eventId));
    for (EventAttendee attendee : attendees.getEventAttendees()) {
      String userName = userName(attendee.getIdentityId());
      if (userName != null) {
        scopes.forEach(scope -> broadcast(sync(userName, scope, Set.of())));
      }
    }
  }

  /**
   * @param event a meeting that changed
   * @param attendee one of its attendees
   * @param actorId the identity of the user who made the change
   * @param formerStart the start before the change, null when not a move
   * @param formerEnd the end before the change, null when not a move
   * @param acceptedBefore whether the attendee had accepted the meeting before
   *          a move that started the answers over
   * @return how many clashes were handed over for the attendee; an attendee
   *         a move left to answer, who had not accepted before it, keeps the
   *         clashes that still stand and gets no new one: a second move
   *         before the answer finds the answer started over by the first
   */
  private int attendeeChanged(Event event,
                              EventAttendee attendee,
                              long actorId,
                              ZonedDateTime formerStart,
                              ZonedDateTime formerEnd,
                              boolean acceptedBefore) {
    String userName = userName(attendee.getIdentityId());
    if (userName == null) {
      return 0;
    }
    Set<String> kept = new LinkedHashSet<>();
    int clashes = 0;
    boolean accepts = acceptedBefore || attendee.getResponse() == EventAttendeeResponse.ACCEPTED;
    boolean leftToAnswer = formerStart != null && attendee.getResponse() == EventAttendeeResponse.NEEDS_ACTION;
    if ((accepts || leftToAnswer) && canClash(event)) {
      for (Event other : clashingMeetings(event, attendee.getIdentityId())) {
        Map<String, String> clash = clash(event, other);
        kept.add(clash.get("item"));
        if (accepts && attendee.getIdentityId() != actorId && isNewClash(other, formerStart, formerEnd)) {
          clash.put("user", userName);
          broadcast(clash);
          clashes++;
        } else {
          broadcast(refresh(userName, clash, accepts));
        }
      }
    }
    String key = eventKey(event);
    broadcast(sync(userName, key, kept));
    String rowKey = rowKey(event.getId());
    if (!rowKey.equals(key)) {
      // An alert kept on a date of a series under its row's id: no clash is
      // handed over under that key, so nothing else would retire it
      broadcast(sync(userName, rowKey, Set.of()));
    }
    return clashes;
  }

  /**
   * @param userName a user
   * @param clash a clash that still stands and is not new for the user
   * @param accepts whether the user accepts the meeting: a clash they settled
   *          by declining it is open again only then
   * @return the map that gives the user's alert on it, if any, the meetings'
   *         current dates, without alerting again
   */
  private static Map<String, String> refresh(String userName, Map<String, String> clash, boolean accepts) {
    Map<String, String> refresh = new HashMap<>(clash);
    refresh.put("user", userName);
    refresh.put("refresh", refresh.remove("item"));
    refresh.put("reopen", String.valueOf(accepts));
    return refresh;
  }

  /**
   * @param other a meeting the moved one now overlaps
   * @param formerStart the moved meeting's start before the move, null when
   *          not a move
   * @param formerEnd its end before the move, null when not a move
   * @return true when the move made the clash: the other meeting did not
   *         overlap the former dates
   */
  static boolean isNewClash(Event other, ZonedDateTime formerStart, ZonedDateTime formerEnd) {
    return formerStart != null && formerEnd != null
        && !(formerStart.isBefore(other.getEnd()) && other.getStart().isBefore(formerEnd));
  }

  /**
   * @param userName a user
   * @param scope the meeting's key
   * @param kept the clashes of the meeting that still stand for the user
   * @return the map that retires the user's other clashes of the meeting
   */
  private static Map<String, String> sync(String userName, String scope, Set<String> kept) {
    Map<String, String> sync = new HashMap<>();
    sync.put("user", userName);
    sync.put("kind", KIND);
    sync.put("scope", scope);
    sync.put("keep", String.join(",", kept));
    return sync;
  }

  /**
   * @param event a meeting
   * @return true for a series, which is not read; one of its dates is
   */
  private static boolean isSeries(Event event) {
    return event.getRecurrence() != null;
  }

  /**
   * @param event a meeting
   * @return true when it is a single meeting or one date of a series, not
   *         cancelled, that takes time, not over yet and no longer than a
   *         quarter
   */
  static boolean canClash(Event event) {
    return event != null && !isSeries(event)
        && event.getStatus() != EventStatus.CANCELLED && event.getAvailability() != EventAvailability.FREE
        && event.getStart() != null && event.getEnd() != null && event.getStart().isBefore(event.getEnd())
        && event.getEnd().isAfter(ZonedDateTime.now(event.getEnd().getZone()))
        && event.getStart().plusDays(MAX_DAYS).isAfter(event.getEnd());
  }

  /**
   * @param event a meeting the user accepted
   * @param identityId the user's identity
   * @return the other meetings the user accepted that overlap it
   */
  List<Event> clashingMeetings(Event event, long identityId) {
    ScheduleConflicts conflicts;
    try {
      conflicts = conflictService.getScheduleConflicts(event.getStart(), event.getEnd(), identityId);
    } catch (IllegalAccessException | RuntimeException e) {
      LOG.debug("The clashes of meeting {} for identity {} can't be read", event.getId(), identityId, e);
      return List.of();
    }
    List<Event> others = new ArrayList<>();
    if (conflicts == null || conflicts.getConflicts() == null) {
      return others;
    }
    for (ScheduleConflict conflict : conflicts.getConflicts()) {
      conflict.getEvents()
              .stream()
              .filter(other -> other.getResponse() == EventAttendeeResponse.ACCEPTED)
              .map(ScheduleConflictEvent::getEvent)
              .filter(other -> !eventKey(other).equals(eventKey(event)))
              .filter(other -> overlaps(event, other))
              .forEach(others::add);
    }
    return others;
  }

  /**
   * @param event the moved meeting
   * @param other the meeting it now clashes with
   * @return the clash, without its user
   */
  private static Map<String, String> clash(Event event, Event other) {
    String first = eventKey(event);
    String second = eventKey(other);
    Map<String, String> clash = new HashMap<>();
    clash.put("kind", KIND);
    clash.put("item", first.compareTo(second) < 0 ? first + "|" + second : second + "|" + first);
    clash.put("state", String.join("|",
                                   first,
                                   event.getStart().toInstant().toString(),
                                   event.getEnd().toInstant().toString(),
                                   second,
                                   other.getStart().toInstant().toString(),
                                   other.getEnd().toInstant().toString()));
    clash.put("title", StringUtils.defaultString(event.getSummary()));
    clash.put("start", event.getStart().toInstant().toString());
    clash.put("end", event.getEnd().toInstant().toString());
    clash.put("link", eventPath(event.getId()));
    clash.put("otherTitle", StringUtils.defaultString(other.getSummary()));
    clash.put("otherStart", other.getStart().toInstant().toString());
    clash.put("otherEnd", other.getEnd().toInstant().toString());
    clash.put("otherLink", eventPath(other.getId() > 0 ? other.getId() : other.getParentId()));
    return clash;
  }

  /**
   * @param eventId a meeting
   * @return its path on the site, with no domain: the alert's card opens it on
   *         the host the user reached it by, and the mail and the digest make
   *         it absolute
   */
  private static String eventPath(long eventId) {
    Event event = new Event();
    event.setId(eventId);
    return NotificationUtils.getWebEventURL(event, null);
  }

  /**
   * @param event a meeting, or a date of a series
   * @return its key: its id, or, for a date of a series, its series' id and the
   *         instant the series gives the date, whether the date has a row of
   *         its own or not: agenda stores one on the date's first change or
   *         answer, and ahead of its reminders, and a move keeps the instant
   */
  static String eventKey(Event event) {
    ZonedDateTime occurrenceId = event.getOccurrence() == null ? null : event.getOccurrence().getId();
    if (event.getParentId() > 0 && occurrenceId != null) {
      return rowKey(event.getParentId()) + "@" + dateOf(event, occurrenceId).toEpochSecond();
    } else if (event.getId() > 0) {
      return rowKey(event.getId());
    }
    return rowKey(event.getParentId()) + "@" + event.getStart().toEpochSecond();
  }

  /**
   * @param event a date of a series
   * @param occurrenceId its occurrence id
   * @return the id as the date's row holds it. Only a date with no row needs
   *         it, on an all-day series: its id is past midnight on a day whose
   *         midnight a change of offset skipped, and the row's is midnight. A
   *         row's own all-day flag is not read: the date may have been made
   *         all-day, or timed, alone
   */
  private static ZonedDateTime dateOf(Event event, ZonedDateTime occurrenceId) {
    if (event.getId() > 0 || !event.isAllDay()) {
      return occurrenceId;
    }
    return Utils.getOccurrenceId(true, occurrenceId, event.getTimeZoneId() == null ? ZoneOffset.UTC : event.getTimeZoneId());
  }

  /**
   * @param eventId the id of an event's row
   * @return the key of that row
   */
  private static String rowKey(long eventId) {
    return "event:" + eventId;
  }

  /**
   * The strict overlap rule of the schedule conflicts: back to back is no
   * clash.
   *
   * @param event a meeting
   * @param other another one
   * @return true when they share at least one instant
   */
  static boolean overlaps(Event event, Event other) {
    return event.getStart().isBefore(other.getEnd()) && other.getStart().isBefore(event.getEnd());
  }

  /**
   * @param eventId a meeting
   * @return every attendee row of it, each user once with their own
   *         response; a space's row, which stands for its members, is not read
   */
  private List<EventAttendee> userAttendees(long eventId) {
    EventAttendeeList attendees = attendeeService.getEventAttendees(eventId);
    return attendees == null ? List.of() : attendees.getEventAttendees();
  }

  /**
   * @param identityId an identity
   * @return the user's name, null for a space, a deleted or a disabled user
   */
  private String userName(long identityId) {
    Identity identity = identityManager.getIdentity(String.valueOf(identityId));
    if (identity == null || !identity.isUser() || identity.isDeleted() || !identity.isEnable()) {
      return null;
    }
    return identity.getRemoteId();
  }

  /**
   * @param data the map EVA's alerts read
   */
  private void broadcast(Map<String, String> data) {
    try {
      listenerService.broadcast(CANDIDATE_EVENT, null, data);
    } catch (Exception e) { // NOSONAR the listener service declares Exception, and a failure never fails the move
      LOG.warn("A meeting clash couldn't be handed to EVA's alerts", e);
    }
  }

}
