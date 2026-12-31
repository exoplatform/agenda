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

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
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
 * the same once the date has a row of its own. A change of a series, of all
 * its dates or of one date and the following ones (EXO-98434), hands over no
 * new clash: reading the calendar of each attendee on each date would hold the
 * thread shared by every asynchronous listener. It asks EVA for the alerts
 * still open on the series' dates, which come back one by one through the
 * {@value #CHECK_EVENT} event, and only those pairs are read. So does a
 * meeting whose title changed. An alert is resolved while its user is still in
 * both meetings; once one of them is deleted, cancelled or no longer theirs, it
 * is gone, a resolved one too (EXO-98629).
 */
@Service
public class AgendaEventClashAlertService {

  /** The event EVA's alerts listen to, with a {@code Map<String, String>} as its data. */
  public static final String       CANDIDATE_EVENT = "ai.alert.candidate";

  /**
   * The event EVA's alerts answer {@code recheck} with, once per alert: a
   * {@code Map<String, String>} with its kind, user and item, and the fields
   * the request carried.
   */
  public static final String       CHECK_EVENT     = "ai.alert.check";

  /** The kind of the alerts this service hands over. */
  static final String              KIND            = "MEETING_CLASH";

  /** What every meeting's key starts with. */
  private static final String      KEY_PREFIX      = "event:";

  private static final Log         LOG             = ExoLogger.getLogger(AgendaEventClashAlertService.class);

  /**
   * The most attendees whose clashes one change reads: each read is a
   * calendar query on the single thread every add-on's asynchronous
   * listeners share.
   */
  static final int                 MAX_ATTENDEES   = 200;

  /** How far a date is looked for after the one an alert names. */
  private static final int         MAX_YEARS_READ  = 10;

  /** The longest meeting read: the conflicts' window is a quarter at most. */
  private static final long        MAX_DAYS        = 92;

  /** The most dates of a series computed around one meeting. */
  private static final int         MAX_DATES       = 500;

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
    return changed(eventId, modifierId, formerStart, formerEnd, formerAcceptedIdentityIds, false);
  }

  /**
   * Hands EVA, as new ones, the clashes of a cancelled meeting confirmed again,
   * such as a date of a series whose deletion is undone (EXO-98629): its alerts
   * were deleted with it. The user who confirms it again is told too: theirs
   * was deleted as the others'.
   *
   * @param eventId the meeting confirmed again
   * @param modifierId the identity of the user who did it
   * @param formerAcceptedIdentityIds when it moved too, the identities that had
   *          accepted it before; null otherwise
   * @return how many clashes were handed over
   */
  public int eventRestored(long eventId, long modifierId, Set<Long> formerAcceptedIdentityIds) {
    return changed(eventId, modifierId, null, null, formerAcceptedIdentityIds, true);
  }

  /**
   * @param eventId the meeting that changed
   * @param modifierId the identity of the user who made the change
   * @param formerStart the start before the change, null when not a move
   * @param formerEnd the end before the change, null when not a move
   * @param formerAcceptedIdentityIds the identities that had accepted the
   *          meeting before a move, null when not read
   * @param restored whether it was cancelled before the change
   * @return how many clashes were handed over
   */
  private int changed(long eventId,
                      long modifierId,
                      ZonedDateTime formerStart,
                      ZonedDateTime formerEnd,
                      Set<Long> formerAcceptedIdentityIds,
                      boolean restored) {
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
      boolean acceptedBefore = (restored || formerStart != null) && formerAcceptedIdentityIds != null
          && formerAcceptedIdentityIds.contains(attendee.getIdentityId());
      clashes += attendeeChanged(event, attendee, modifierId, formerStart, formerEnd, acceptedBefore, restored);
    }
    return clashes;
  }

  /**
   * Asks EVA for the alerts open on the dates of a series that changed, to
   * check each of them ({@link #checkAlert}). A single meeting is not asked
   * for, unless its recurrence changed: it was a series. A series that was a
   * single meeting is asked for by its own key too.
   *
   * @param eventId the meeting that changed
   * @param followingId the series that holds its following dates since the
   *          change, 0 when none does
   * @param recurrenceChanged whether its recurrence changed
   * @param shortened whether the change ended it sooner
   */
  public void seriesChanged(long eventId, long followingId, boolean recurrenceChanged, boolean shortened) {
    if (!recurrenceChanged) {
      Event event = eventService.getEventById(eventId);
      if (event == null || !isSeries(event)) {
        return;
      }
    }
    broadcast(recheck(eventId, followingId, shortened));
  }

  /**
   * Asks EVA for the alerts open on a meeting, a date of a series or a series
   * whose title changed: each gets the present titles, and alerts no one again.
   *
   * @param eventId the meeting whose title changed
   */
  public void titleChanged(long eventId) {
    Event event = eventService.getEventById(eventId);
    if (event != null) {
      broadcast(recheck(eventKey(event), seriesIdOf(event)));
    }
  }

  /**
   * Asks EVA for the alerts of those a meeting is gone for, the resolved ones
   * included: the attendees a change took out of it, and all of them once it is
   * cancelled, or once a series ends sooner. Each alert is then read alone: a
   * person taken out of a series may still be in one of its dates. Past
   * {@value #MAX_ATTENDEES} people, the others' open alerts only are read.
   *
   * @param eventId the meeting that changed
   * @param followingId the series that holds its following dates since the
   *          change, 0 when none does
   * @param shortened whether the change ended the series sooner
   * @param removedIdentityIds the attendees the change took out, null for none
   */
  public void attendeesLeft(long eventId, long followingId, boolean shortened, Set<Long> removedIdentityIds) {
    Event event = eventService.getEventById(eventId);
    if (event == null) {
      return;
    }
    Set<Long> identityIds = new LinkedHashSet<>(removedIdentityIds == null ? Set.of() : removedIdentityIds);
    if (event.getStatus() == EventStatus.CANCELLED || shortened && followingId <= 0) {
      userAttendees(eventId).forEach(attendee -> identityIds.add(attendee.getIdentityId()));
    }
    recheckAll(event, followingId, shortened, identityIds);
  }

  /**
   * Checks one alert on a date of a series that changed. The clash still
   * stands when a date of the series, or of the one that holds its following
   * dates, overlaps the other meeting, and the user declined neither: the
   * alert then gets the current dates and the date's current key, by which a
   * later change finds it, and alerts no one again. It is resolved otherwise.
   * One resolved before is open again when an answer saved for the user on the
   * series, their own or a seat they got, leaves them accepting both. An alert
   * resolved because a meeting is gone for its user is deleted.
   *
   * @param alert the map EVA sends: the alert's kind, user and item, and the
   *          {@code series}, {@code following}, {@code shortened} and
   *          {@code reopen} of the request; the series may be a single meeting
   */
  public void checkAlert(Map<String, String> alert) {
    String userName = alert.get("user");
    String item = StringUtils.defaultString(alert.get("item"));
    String[] keys = StringUtils.split(item, '|');
    long seriesId = NumberUtils.toLong(alert.get("series"));
    if (!KIND.equals(alert.get("kind")) || StringUtils.isBlank(userName) || seriesId <= 0 || keys.length != 2) {
      return;
    }
    boolean firstChanged = isDateOf(keys[0], seriesId);
    if (!firstChanged && !isDateOf(keys[1], seriesId)) {
      return;
    }
    Identity identity = identityManager.getOrCreateUserIdentity(userName);
    if (identity == null) {
      return;
    }
    long identityId = Long.parseLong(identity.getId());
    long followingId = NumberUtils.toLong(alert.get("following"));
    List<Event> changedSeries = readEvents(seriesId, followingId);
    String otherKey = keys[firstChanged ? 1 : 0];
    Event other = isDateOf(otherKey, seriesId) ? dateOfKey(changedSeries, otherKey) : meetingOfKey(otherKey);
    Event changed = canClash(other) && isStillAttended(other, identityId) ? clashingDate(changedSeries,
                                                                                         keys[firstChanged ? 0 : 1],
                                                                                         other,
                                                                                         identityId)
                                                                          : null;
    if (changed == null) {
      broadcast(sync(userName, item, Set.of()));
      boolean shortened = Boolean.parseBoolean(alert.get("shortened"));
      if (Arrays.stream(keys)
                .anyMatch(key -> isDateOf(key, seriesId) ? isGone(key, true, followingId, shortened, identityId)
                                                         : isGone(key, false, 0, false, identityId))) {
        broadcast(gone(userName, item));
      }
      return;
    }
    boolean reopen = Boolean.parseBoolean(alert.get("reopen"))
        && answerOf(changed, identityId) == EventAttendeeResponse.ACCEPTED
        && answerOf(other, identityId) == EventAttendeeResponse.ACCEPTED;
    Map<String, String> refresh = refresh(userName, clash(changed, other), reopen);
    if (!item.equals(refresh.get("refresh"))) {
      refresh.put("former", item);
    }
    broadcast(refresh);
  }

  /**
   * Hands EVA the clashes of a meeting that still stand for an attendee who
   * answered it: a decline retires them all. The attendee, who just saw
   * their calendar, gets no new clash. An answer to a series, on all its
   * dates or from one on, has the attendee's alerts on them checked, each with
   * the answer its date holds. A meeting over for a day is not read:
   * EVA retires its clashes by itself, and an answer to a series is saved on
   * each of its past dates that has a row. The day leaves an all-day meeting
   * the time to end in every time zone.
   *
   * @param eventId the meeting answered
   * @param identityId the identity of the attendee who answered
   */
  public void attendeeAnswered(long eventId, long identityId) {
    Event event = eventService.getEventById(eventId);
    if (event != null && isSeries(event)) {
      String userName = userName(identityId);
      if (userName != null) {
        Map<String, String> recheck = recheck(eventId, 0, false);
        recheck.put("user", userName);
        recheck.put("reopen", "true");
        broadcast(recheck);
      }
      return;
    }
    if (event == null
        || event.getEnd() != null && event.getEnd().plusDays(1).isBefore(ZonedDateTime.now(event.getEnd().getZone()))) {
      return;
    }
    userAttendees(eventId).stream()
                          .filter(attendee -> attendee.getIdentityId() == identityId)
                          .findFirst()
                          .ifPresent(attendee -> attendeeChanged(event, attendee, identityId, null, null, false, false));
  }

  /**
   * Checks the open alerts of an attendee who gave a series the answer it
   * already had on the date it is reported at: the others may have changed.
   * The same answer to a single meeting changes nothing.
   *
   * @param eventId the meeting answered
   * @param identityId the identity of the attendee who answered
   */
  public void sameAnswerGiven(long eventId, long identityId) {
    Event event = eventService.getEventById(eventId);
    if (event != null && isSeries(event)) {
      attendeeAnswered(eventId, identityId);
    }
  }

  /**
   * Retires every clash of a deleted meeting, for each of its attendees, then
   * has them read again, to delete them. The alerts on the dates of a deleted
   * series are found by EVA. A date of a series told as deleted once stored
   * cancelled still has its row, which tells what it was and its attendees.
   *
   * @param eventId the deleted meeting
   * @param formerEvent the meeting as it was before the delete, which tells the
   *          date of a series it was; null when not known
   * @param attendees its attendees, read before the delete
   */
  public void eventDeleted(long eventId, Event formerEvent, EventAttendeeList attendees) {
    if (formerEvent == null && attendees == null) {
      Event cancelled = eventService.getEventById(eventId);
      if (cancelled != null) {
        eventDeleted(eventId, cancelled, attendeeService.getEventAttendees(eventId));
      }
      return;
    }
    if (formerEvent != null && isSeries(formerEvent)) {
      broadcast(recheck(eventId, 0, false));
    }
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
    if (formerEvent != null) {
      recheckAll(formerEvent, 0, false, attendees.getEventAttendees().stream().map(EventAttendee::getIdentityId).toList());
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
   * @param restored whether the meeting was cancelled before the change: each
   *          of its clashes is new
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
                              boolean acceptedBefore,
                              boolean restored) {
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
        if (accepts && (restored || attendee.getIdentityId() != actorId && isNewClash(other, formerStart, formerEnd))) {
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
   * @param userName a user
   * @param item one of their alerts' item
   * @return the map that deletes that alert, open or resolved
   */
  private static Map<String, String> gone(String userName, String item) {
    Map<String, String> gone = new HashMap<>();
    gone.put("user", userName);
    gone.put("kind", KIND);
    gone.put("gone", item);
    return gone;
  }

  /**
   * @param key the key of a meeting or of a date, one of an alert's two
   * @param seriesId the meeting it names, or its series
   * @return the map that asks EVA for the alerts open on it, or, for a series'
   *         own key, on its dates
   */
  private static Map<String, String> recheck(String key, long seriesId) {
    Map<String, String> recheck = new HashMap<>();
    recheck.put("kind", KIND);
    recheck.put("recheck", key);
    recheck.put("series", String.valueOf(seriesId));
    return recheck;
  }

  /**
   * @param seriesId a series
   * @param followingId the series that holds its following dates, 0 for none
   * @param shortened whether a change ended it sooner
   * @return the map that asks EVA for the alerts open on the series' dates
   */
  private static Map<String, String> recheck(long seriesId, long followingId, boolean shortened) {
    Map<String, String> recheck = recheck(rowKey(seriesId), seriesId);
    recheck.put("following", String.valueOf(followingId));
    recheck.put("shortened", String.valueOf(shortened));
    return recheck;
  }

  /**
   * Asks EVA for people's alerts on a meeting, the resolved ones included, which
   * stay so while the meeting is still theirs: one request each, for the first
   * {@value #MAX_ATTENDEES}. Past it, one request more has everybody's open
   * alerts read.
   *
   * @param event a meeting, a date of a series or a series
   * @param followingId the series that holds its following dates, 0 for none
   * @param shortened whether a change ended it sooner
   * @param identityIds the people, those that are no user ignored
   */
  private void recheckAll(Event event, long followingId, boolean shortened, Collection<Long> identityIds) {
    List<String> userNames = identityIds.stream().distinct().map(this::userName).filter(Objects::nonNull).toList();
    if (userNames.size() > MAX_ATTENDEES) {
      LOG.warn("Meeting {} is gone for {} people: the resolved alerts of the first {} only are deleted",
               event.getId(),
               userNames.size(),
               MAX_ATTENDEES);
      broadcast(recheckOf(event, followingId, shortened));
    }
    userNames.stream().limit(MAX_ATTENDEES).forEach(userName -> {
      Map<String, String> recheck = recheckOf(event, followingId, shortened);
      recheck.put("user", userName);
      recheck.put("settled", "true");
      broadcast(recheck);
    });
  }

  /**
   * @param event a meeting, a date of a series or a series
   * @param followingId the series that holds its following dates, 0 for none
   * @param shortened whether a change ended it sooner
   * @return the map that asks EVA for everybody's alerts open on it
   */
  private static Map<String, String> recheckOf(Event event, long followingId, boolean shortened) {
    return isSeries(event) ? recheck(event.getId(), followingId, shortened) : recheck(eventKey(event), seriesIdOf(event));
  }

  /**
   * @param event a meeting, a date of a series or a series
   * @return the series of the date, or the meeting itself
   */
  private static long seriesIdOf(Event event) {
    return event.getParentId() > 0 && event.getOccurrence() != null ? event.getParentId() : event.getId();
  }

  /**
   * Whether a meeting of an alert that no longer stands is gone for its user:
   * deleted, cancelled, or no longer theirs. One they declined, or moved
   * elsewhere, is not.
   *
   * @param key the key the alert has for the meeting
   * @param changed whether it is the meeting that changed. The other one, when
   *          it isn't found, tells nothing: its own delete is told apart, and a
   *          former alert may name a date by a row made again since
   * @param followingId the series that holds its series' following dates since
   *          the change, 0 when none does
   * @param shortened whether the change ended its series sooner
   * @param identityId the alert's user
   * @return true when it is gone
   */
  private boolean isGone(String key, boolean changed, long followingId, boolean shortened, long identityId) {
    long eventId = NumberUtils.toLong(StringUtils.substringBefore(StringUtils.removeStart(key, KEY_PREFIX), "@"));
    Event event = eventId <= 0 ? null : eventService.getEventById(eventId);
    if (event == null) {
      return changed;
    }
    if (event.getStatus() == EventStatus.CANCELLED) {
      return true;
    }
    if (!key.contains("@") || !isSeries(event)) {
      return !isInvited(eventId, identityId);
    }
    // A person invited to one date only has a row there and none on the series,
    // whose stored dates pass to the one that follows
    Event date = dateOfKey(readEvents(eventId, followingId), key);
    if (date != null) {
      return date.getStatus() == EventStatus.CANCELLED || answerOf(date, identityId) == null;
    }
    if (followingId > 0) {
      // Everybody's row on the series ends at the split: the other one tells
      return !isInvited(followingId, identityId);
    }
    return shortened && isPastTheEnd(event, key) || !isInvited(eventId, identityId);
  }

  /**
   * @param eventId a meeting or a series
   * @param identityId a user
   * @return true when they have a row on it, for all its dates or some
   */
  private boolean isInvited(long eventId, long identityId) {
    return userAttendees(eventId).stream().anyMatch(attendee -> attendee.getIdentityId() == identityId);
  }

  /**
   * @param series a series
   * @param key the key of a date it no longer gives
   * @return true when it gives no date from that day on
   */
  private static boolean isPastTheEnd(Event series, String key) {
    LocalDate day = Utils.getSeriesDate(series, occurrenceIdOf(key));
    // Not up to the stored end, too early east of UTC and for a number of dates
    // whose rule skips months: the rule stops by itself
    return Utils.getOccurrences(series, day, day.plusYears(MAX_YEARS_READ), 1).isEmpty();
  }

  /**
   * @param key the key of a date of a series
   * @return the instant the series gives the date
   */
  private static ZonedDateTime occurrenceIdOf(String key) {
    return Instant.ofEpochSecond(NumberUtils.toLong(StringUtils.substringAfter(key, "@"))).atZone(ZoneOffset.UTC);
  }

  /**
   * @param eventIds meetings, 0 for none
   * @return those that still exist, in the same order
   */
  private List<Event> readEvents(long... eventIds) {
    return Arrays.stream(eventIds).filter(id -> id > 0).mapToObj(eventService::getEventById).filter(Objects::nonNull).toList();
  }

  /**
   * @param key a meeting's key
   * @return the meeting it names now, null when it is gone
   */
  private Event meetingOfKey(String key) {
    String[] parts = StringUtils.split(StringUtils.removeStart(key, KEY_PREFIX), '@');
    List<Event> events = readEvents(parts.length == 0 ? 0 : NumberUtils.toLong(parts[0]));
    if (events.isEmpty()) {
      return null;
    }
    return parts.length > 1 ? dateOfKey(events, key) : events.get(0);
  }

  /**
   * @param seriesList series
   * @param key the key of a date
   * @return the date in the first of the series that still gives it, null
   *         when none does, or when the key is a single meeting's
   */
  private Event dateOfKey(List<Event> seriesList, String key) {
    if (!key.contains("@")) {
      return null;
    }
    ZonedDateTime occurrenceId = occurrenceIdOf(key);
    for (Event series : seriesList) {
      if (isSeries(series)) {
        Event date = eventService.getExceptionalOccurrenceEvent(series.getId(), occurrenceId);
        if (date == null) {
          LocalDate day = Utils.getSeriesDate(series, occurrenceId);
          date = computedDates(series, day, day).stream()
                                                .filter(computed -> Utils.isSameSeriesDate(series,
                                                                                           occurrenceId,
                                                                                           computed.getOccurrence().getId()))
                                                .findFirst()
                                                .orElse(null);
        }
        if (date != null) {
          return date;
        }
      }
    }
    return null;
  }

  /**
   * @param changedSeries the series that changed, then the one that holds its
   *          following dates
   * @param key the key the alert has for the date
   * @param other the other meeting of the alert
   * @param identityId the alert's user
   * @return the date that clashes with the other meeting now: the same one if
   *         it still does, or else another one the change put there; null when
   *         none does
   */
  private Event clashingDate(List<Event> changedSeries, String key, Event other, long identityId) {
    Event sameDate = dateOfKey(changedSeries, key);
    if (sameDate != null && clashes(sameDate, other, identityId)) {
      return sameDate;
    }
    return changedSeries.stream()
                        .flatMap(series -> datesOverlapping(series, other).stream())
                        .filter(date -> clashes(date, other, identityId))
                        .findFirst()
                        .orElse(null);
  }

  /**
   * @param date a date of a series that changed
   * @param other the other meeting of an alert, which can clash and which the
   *          user still attends
   * @param identityId the alert's user
   * @return true when both take the user's time at once
   */
  private boolean clashes(Event date, Event other, long identityId) {
    return canClash(date) && !eventKey(date).equals(eventKey(other)) && overlaps(date, other) && isStillAttended(date, identityId);
  }

  /**
   * @param series a series, or the single meeting it became
   * @param other a meeting
   * @return the dates the series puts over that meeting, each as its row holds
   *         it when it has one
   */
  private List<Event> datesOverlapping(Event series, Event other) {
    if (!isSeries(series)) {
      return List.of(series);
    }
    ZoneId zone = series.getTimeZoneId() == null ? ZoneOffset.UTC : series.getTimeZoneId();
    long days = Duration.between(series.getStart(), series.getEnd()).toDays() + 2;
    LocalDate from = other.getStart().withZoneSameInstant(zone).toLocalDate().minusDays(days);
    LocalDate to = other.getEnd().withZoneSameInstant(zone).toLocalDate().plusDays(1);
    List<Event> dates = new ArrayList<>();
    for (Event date : computedDates(series, from, to)) {
      if (overlaps(date, other)) {
        Event row = eventService.getExceptionalOccurrenceEvent(series.getId(), date.getOccurrence().getId());
        dates.add(row == null ? date : row);
      }
    }
    return dates;
  }

  /**
   * @param series a series
   * @param from the first day, in the series' time zone
   * @param to the last day, included
   * @return the dates the series gives in between, whether they have a row or
   *         not; an all-day one from midnight to midnight in UTC, as its row
   *         has it
   */
  private static List<Event> computedDates(Event series, LocalDate from, LocalDate to) {
    List<Event> dates = Utils.getOccurrences(series, from, to, MAX_DATES);
    if (series.isAllDay()) {
      // Whole days counted from the start: the computed end of a day the clock
      // shortens falls on the day after
      long days = ChronoUnit.DAYS.between(series.getStart().toLocalDate(), series.getEnd().toLocalDate()) + 1;
      dates.forEach(date -> {
        ZonedDateTime start = date.getStart().toLocalDate().atStartOfDay(ZoneOffset.UTC);
        date.setStart(start);
        date.setEnd(start.plusDays(days).minusSeconds(1));
      });
    }
    return dates;
  }

  /**
   * @param event a meeting, or a date of a series
   * @param identityId a user
   * @return true when the user accepts it, or is left to answer it: a move
   *         starts the answers over, and the clash is why they must answer
   */
  private boolean isStillAttended(Event event, long identityId) {
    EventAttendeeResponse answer = answerOf(event, identityId);
    return answer == EventAttendeeResponse.ACCEPTED || answer == EventAttendeeResponse.NEEDS_ACTION;
  }

  /**
   * @param event a meeting, or a date of a series
   * @param identityId a user
   * @return the user's answer to it, null when they are not an attendee
   */
  private EventAttendeeResponse answerOf(Event event, long identityId) {
    EventAttendeeList attendees = attendeeService.getEventAttendees(event.getId() > 0 ? event.getId() : event.getParentId());
    ZonedDateTime occurrenceId = event.getOccurrence() == null ? null : event.getOccurrence().getId();
    EventAttendee attendee = attendees == null ? null : attendees.getEventAttendee(identityId, occurrenceId);
    return attendee == null ? null : attendee.getResponse();
  }

  /**
   * @param event a meeting
   * @return true for a series, which is not read as a meeting; one of its
   *         dates is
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
    clash.put("link", eventPath(event));
    clash.put("otherTitle", StringUtils.defaultString(other.getSummary()));
    clash.put("otherStart", other.getStart().toInstant().toString());
    clash.put("otherEnd", other.getEnd().toInstant().toString());
    clash.put("otherLink", eventPath(other));
    return clash;
  }

  /**
   * @param event a meeting, or a date of a series
   * @return its path on the site, with no domain: the alert's card opens it on
   *         the host the user reached it by, and the mail and the digest make
   *         it absolute. A date of a series, with a row of its own or not, is
   *         named by its series and the date, as its key is: the same path
   *         opens it once a row is stored
   */
  static String eventPath(Event event) {
    ZonedDateTime occurrenceId = event.getOccurrence() == null ? null : event.getOccurrence().getId();
    if (event.getParentId() > 0 && occurrenceId != null) {
      return NotificationUtils.getWebEventURL(event, dateOf(event, occurrenceId));
    } else if (event.getId() > 0) {
      return NotificationUtils.getWebEventURL(event, null);
    }
    Event series = new Event();
    series.setId(event.getParentId());
    return NotificationUtils.getWebEventURL(series, null);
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
      return datePrefix(event.getParentId()) + dateOf(event, occurrenceId).toEpochSecond();
    } else if (event.getId() > 0) {
      return rowKey(event.getId());
    }
    return datePrefix(event.getParentId()) + event.getStart().toEpochSecond();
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
    return KEY_PREFIX + eventId;
  }

  /**
   * @param seriesId a series
   * @return what the keys of its dates start with
   */
  private static String datePrefix(long seriesId) {
    return rowKey(seriesId) + "@";
  }

  /**
   * @param key a meeting's key
   * @param seriesId a series
   * @return true when it is the key of one of the series' dates, or the one it
   *         had as a single meeting
   */
  private static boolean isDateOf(String key, long seriesId) {
    return key.equals(rowKey(seriesId)) || key.startsWith(datePrefix(seriesId));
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
