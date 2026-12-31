/**
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.exoplatform.agenda.mcp;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAccessor;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.List;
import java.util.Objects;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.agenda.util.AgendaDateUtils;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

import io.meeds.mcp.server.constant.Origin;
import io.meeds.mcp.server.constant.PrincipalKind;
import io.meeds.mcp.server.model.ActingIdentity;
import io.meeds.mcp.server.util.McpToolUtils;
import io.meeds.social.timezone.service.UserTimeZoneService;

/**
 * The time zone of the meetings the assistant writes: the one of the person
 * asking, as when they save a meeting on the agenda page. A repeated meeting
 * stored in UTC would change hour for them each time their clocks change
 * (EXO-98648).
 * <p>
 * A meeting a digital worker writes by itself stays in UTC: the zone of the
 * person who asked it isn't known here.
 */
@Service
@Profile("mcp-server")
public class AgendaMeetingZone {

  private static final Log               LOG              = ExoLogger.getLogger(AgendaMeetingZone.class);

  /** How long after a meeting an offset of its zone is still looked for. */
  private static final Duration          SEASONS          = Duration.ofDays(366);

  private static final DateTimeFormatter WRITTEN          = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx");

  private static final DateTimeFormatter HOUR             = DateTimeFormatter.ofPattern("HH:mm");

  static final String                    MSG_NO_ZONE      =
                                                     "Nothing was saved: the user's time zone isn't known, and a repeated meeting would change hour when their clocks change. Ask the user which city they are in, save its time zone with set_my_timezone, then call again. If you don't have that tool, ask them to open eXo once in their browser, then call again";

  static final String                    MSG_ZONE_REFUSED =
                                                          "Nothing was saved: the calendars can't write the user's time zone, so a repeated meeting could change hour when their clocks change. Don't ask for their city again. Tell the user, and propose to create the dates one by one";

  static final String                    MSG_OFFSETS      =
                                                     "Nothing was saved, and the user wasn't asked anything: these times don't carry the UTC offset the user has on that day. Correct them yourself, then call again:";

  private final UserTimeZoneService      userTimeZoneService;

  /**
   * @param userTimeZoneService reads the zone the user's browser lives in
   */
  @Autowired
  public AgendaMeetingZone(UserTimeZoneService userTimeZoneService) {
    this.userTimeZoneService = userTimeZoneService;
  }

  /**
   * @param username the user the call runs as
   * @return the zone to store with a meeting they write, UTC when theirs isn't
   *         known, can't be written in a calendar, or when a digital worker
   *         writes the meeting by itself
   */
  public ZoneId getZoneToStore(String username) {
    ZoneId zone = isWorker() ? null : findZone(username);
    return zone != null && Utils.isCalendarTimeZone(zone) ? zone : ZoneOffset.UTC;
  }

  /**
   * Refuses a repeated meeting when the zone of the person asking can't be
   * stored with it. A digital worker's own meeting and an approved proposal,
   * which nobody would try again, are let through and saved in UTC.
   *
   * @param username the user the call runs as
   * @throws IllegalArgumentException when the zone isn't known, or when the
   *           calendars can't write it
   */
  public void checkZoneForSeries(String username) {
    ZoneId zone = findZone(username);
    if (zone != null && Utils.isCalendarTimeZone(zone)) {
      return;
    }
    if (isLetThrough()) {
      LOG.info("A repeated meeting is written in UTC: the time zone of the person asking isn't known for this call");
      return;
    }
    throw new IllegalArgumentException(zone == null ? MSG_NO_ZONE : MSG_ZONE_REFUSED);
  }

  /**
   * Refuses the times written with the offset the user has in another season,
   * 10:00+01:00 for a day of April in Paris for example, and those written
   * without any. An offset the user's zone never has, an hour given for another
   * city, is accepted. The message gives the values to write instead, so that
   * the assistant corrects itself before anybody sees a card.
   *
   * @param username the user the call runs as
   * @param times the times of the call, null or unreadable ones being left to
   *          the tool
   * @throws IllegalArgumentException when a time has to be written again
   */
  public void checkOffsets(String username, List<String> times) {
    ZoneId zone = findZone(username);
    if (zone == null) {
      return;
    }
    List<String> corrections = times.stream().map(time -> getCorrection(time, zone)).filter(Objects::nonNull).distinct().toList();
    if (corrections.isEmpty()) {
      return;
    }
    boolean letThrough = isLetThrough();
    // Counted from the log: how often the assistant takes the wrong offset
    LOG.info("Times of a meeting without the offset of their day: {}, {}",
             corrections.size(),
             letThrough ? "let through" : "given back to the assistant");
    if (!letThrough) {
      throw new IllegalArgumentException(MSG_OFFSETS + " " + String.join("; ", corrections));
    }
  }

  /**
   * @param event an event as stored
   * @param recurrence the repetition a change gives it, null for none
   * @return true when the change makes a single meeting stored in UTC a
   *         repeated one, which then takes the zone of the person asking. A
   *         series, one of its dates and an all-day event keep theirs
   */
  static boolean isMadeRepeated(Event event, EventRecurrence recurrence) {
    return recurrence != null && isSingleInUtc(event);
  }

  /**
   * @param event an event as stored
   * @return true for a single meeting with hours, stored in UTC
   */
  static boolean isSingleInUtc(Event event) {
    return event.getRecurrence() == null
        && event.getParentId() <= 0
        && !event.isAllDay()
        && (event.getTimeZoneId() == null || ZoneOffset.UTC.equals(event.getTimeZoneId().normalized()));
  }

  /**
   * @param username a user
   * @return their zone, null when it isn't known
   */
  private ZoneId findZone(String username) {
    String zoneId = userTimeZoneService.getUserTimeZone(username);
    try {
      return StringUtils.isBlank(zoneId) ? null : ZoneId.of(zoneId);
    } catch (DateTimeException e) {
      return null;
    }
  }

  /**
   * @param text a time of the call
   * @param zone the user's zone
   * @return what to write instead, null when the time is right or can't be read
   */
  private String getCorrection(String text, ZoneId zone) {
    TemporalAccessor time;
    try {
      time = StringUtils.isBlank(text) ? null
                                       : AgendaDateUtils.RFC_3339_FORMATTER.parseBest(text.trim(),
                                                                                      OffsetDateTime::from,
                                                                                      LocalDateTime::from);
    } catch (DateTimeException e) {
      return null;
    }
    if (time instanceof LocalDateTime local) {
      return "'%s' has no offset, write %s if %s is the user's local hour".formatted(text,
                                                                                    WRITTEN.format(local.atZone(zone)),
                                                                                    HOUR.format(local));
    } else if (time instanceof OffsetDateTime moment && isOffsetOfAnotherSeason(moment, zone)) {
      ZonedDateTime sameHour = moment.toLocalDateTime().atZone(zone);
      ZonedDateTime sameMoment = moment.atZoneSameInstant(zone);
      if (sameHour.isEqual(sameMoment)) {
        // An hour the clocks skip has one reading only
        return "'%s': write %s".formatted(text, WRITTEN.format(sameMoment));
      }
      return "'%s': write %s if %s is the user's local hour, or %s to keep that exact moment, for example an hour given for another city".formatted(text,
                                                                                                                                                   WRITTEN.format(sameHour),
                                                                                                                                                   HOUR.format(moment),
                                                                                                                                                   WRITTEN.format(sameMoment));
    } else {
      return null;
    }
  }

  /**
   * @param moment a time and its offset
   * @param zone the user's zone
   * @return true when the zone doesn't have that offset at that moment, but has
   *         it at another one, from today to a year after the meeting
   */
  private boolean isOffsetOfAnotherSeason(OffsetDateTime moment, ZoneId zone) {
    ZoneRules rules = zone.getRules();
    Instant instant = moment.toInstant();
    if (rules.getOffset(instant).equals(moment.getOffset())) {
      return false;
    }
    Instant now = Instant.now();
    Instant from = now.isBefore(instant) ? now : instant;
    Instant to = (now.isBefore(instant) ? instant : now).plus(SEASONS);
    if (rules.getOffset(from).equals(moment.getOffset())) {
      return true;
    }
    ZoneOffsetTransition change = rules.nextTransition(from);
    while (change != null && !change.getInstant().isAfter(to)) {
      if (change.getOffsetAfter().equals(moment.getOffset())) {
        return true;
      }
      change = rules.nextTransition(change.getInstant());
    }
    return false;
  }

  /**
   * @return true when nobody would try the call again after a refusal: a digital
   *         worker's own write, or a proposal somebody approved
   */
  private boolean isLetThrough() {
    ActingIdentity identity = getActingIdentity();
    return isWorker() || (identity != null && identity.origin() == Origin.PROPOSAL);
  }

  /**
   * @return true when a digital worker acts as itself
   */
  private boolean isWorker() {
    ActingIdentity identity = getActingIdentity();
    return identity != null && identity.actor() != null && identity.actor().kind() == PrincipalKind.AGENT;
  }

  /**
   * @return who the call acts for, null when it can't be read: the call is then
   *         taken for a person's, and the server refuses it by itself
   */
  private ActingIdentity getActingIdentity() {
    try {
      return McpToolUtils.getCurrentActingIdentity();
    } catch (IllegalStateException e) {
      return null;
    }
  }

}
