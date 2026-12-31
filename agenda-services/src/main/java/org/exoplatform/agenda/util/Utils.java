/*
 * Copyright (C) 2020 eXo Platform SAS.
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation; either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, see<http://www.gnu.org/licenses/>.
*/
package org.exoplatform.agenda.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.text.MessageFormat;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.Date;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import net.fortuna.ical4j.data.CalendarOutputter;
import net.fortuna.ical4j.model.Month;
import net.fortuna.ical4j.model.parameter.Cn;
import net.fortuna.ical4j.model.property.*;
import net.fortuna.ical4j.util.RandomUidGenerator;
import net.fortuna.ical4j.util.UidGenerator;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;

import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.constant.EventAccess;
import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventAvailability;
import org.exoplatform.agenda.constant.EventRecurrenceFrequency;
import org.exoplatform.agenda.constant.EventRecurrenceType;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.constant.EventVisibility;
import org.exoplatform.agenda.model.*;
import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.plugin.AgendaGuestUserIdentityProvider;
import org.exoplatform.commons.utils.CommonsUtils;
import org.exoplatform.commons.utils.ListAccess;
import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.portal.branding.BrandingService;
import org.exoplatform.portal.localization.LocaleContextInfoUtils;
import org.exoplatform.services.listener.ListenerService;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.services.resources.LocaleContextInfo;
import org.exoplatform.services.resources.LocalePolicy;
import org.exoplatform.services.resources.ResourceBundleService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.model.Profile;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.identity.provider.SpaceIdentityProvider;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.core.space.model.Space;
import org.exoplatform.social.core.space.spi.SpaceService;

import net.fortuna.ical4j.model.*;
import net.fortuna.ical4j.model.Period;
import net.fortuna.ical4j.model.Recur.Frequency;
import net.fortuna.ical4j.model.TimeZone;
import net.fortuna.ical4j.model.component.VEvent;
import org.exoplatform.social.metadata.model.MetadataKey;
import org.exoplatform.social.metadata.model.MetadataType;

public class Utils {

  private static final int MAX_IDS_PER_QUERY = 1000;

  /**
   * Message code of the refusal of a web conference link
   * {@link #isScriptUrl(String)} recognises, answered as the body of a 400 by
   * the REST endpoints that save an event.
   */
  public static final String            CONFERENCE_URL_NOT_ALLOWED     = "agenda.conferenceUrlNotAllowed";

  private static final Log              LOG                            = ExoLogger.getLogger(Utils.class);

  private static final String           GUEST_RESPONSE_TITLE_LABEL     = "agenda.guestResponse.title";

  private static final String           GUEST_RESPONSE_RECORDED_LABEL  = "agenda.guestResponse.recorded";

  private static final String           GUEST_RESPONSE_HINT_LABEL      = "agenda.guestResponse.change";

  /** Browser title of the page shown for an invitation link that has lapsed. */
  private static final String           INVITATION_EXPIRED_TITLE_LABEL   = "agenda.invitationExpired.title";

  /** Headline telling the reader the invitation can no longer be answered. */
  private static final String           INVITATION_EXPIRED_MESSAGE_LABEL = "agenda.invitationExpired.message";

  /** Secondary line explaining that the meeting is over. */
  private static final String           INVITATION_EXPIRED_HINT_LABEL    = "agenda.invitationExpired.hint";

  /** Wording of the anchor offering a way into eXo. */
  private static final String           INVITATION_EXPIRED_LINK_LABEL    = "agenda.invitationExpired.link";

  /**
   * How long a tokenised invitation link outlives the meeting it answers.
   *
   * <p>
   * A constant rather than a configuration property, deliberately. The value
   * ends up inside the token of every invitation mail <b>and</b> inside the
   * DESCRIPTION of every calendar copy, where a byte of difference is a
   * rewrite; a per deployment - or worse, per node - setting would be one more
   * way for two renders of the same event to disagree, for a tuning nobody has
   * asked for. See {@link #invitationTokenExpiry(Event)} for why a day.
   */
  private static final int              INVITATION_TOKEN_GRACE_HOURS     = 24;

  /**
   * Characters a browser ignores, or that cannot belong to a scheme, when it
   * reads the scheme of a link: control characters, the space and DEL.
   */
  private static final Pattern          SCRIPT_URL_IGNORED_CHARACTERS    = Pattern.compile("[\\x00-\\x20\\x7F]");

  /**
   * Schemes a browser runs as a script, or opens as a document of its own, in
   * the page of whoever follows the link.
   */
  private static final List<String>     SCRIPT_URL_SCHEMES               = List.of("javascript:", "vbscript:", "data:");

  private static class ICal4jTimeZoneRegistryHolder {
    private static final TimeZoneRegistry INSTANCE = TimeZoneRegistryFactory.getInstance().createRegistry();
  }

  public static final String EVENT_METADATA_NAME                       = "agendaEvent";

  public static final MetadataType EVENT_METADATA_TYPE                 = new MetadataType(1100, EVENT_METADATA_NAME);

  public static final MetadataKey EVENT_METADATA_KEY                   = new MetadataKey(EVENT_METADATA_TYPE.getName(), EVENT_METADATA_NAME, 0);

  public static final String EVENT_ID                                  = "eventId";

  /**
   * Refusal of a write that adds a person from outside the platform to an
   * open event, or keeps one there
   */
  public static final String EXTERNAL_GUEST_NOT_ALLOWED                = "agenda.openEvent.externalGuestNotAllowed";

  /** Refusal of a write that opens an event a person from outside the platform is invited to */
  public static final String EXTERNAL_GUESTS_INVITED                   = "agenda.openEvent.externalGuestsInvited";

  public static final String CONTENT_ID                                = "contentId";

  public static final String            POST_CREATE_AGENDA_EVENT_EVENT = "exo.agenda.event.created";

  public static final String            POST_UPDATE_AGENDA_EVENT_EVENT = "exo.agenda.event.updated";

  public static final String            POST_DELETE_AGENDA_EVENT_EVENT = "exo.agenda.event.deleted";

  public static final String            POST_MOVE_AGENDA_EVENT_EVENT   = "exo.agenda.event.moved";

  public static final String            POST_EVENT_RESPONSE_SENT       = "exo.agenda.event.responseSent";

  public static final String            POST_EVENT_RESPONSE_SAVED      = "exo.agenda.event.responseSaved";

  /**
   * A waiting attendee got a seat: source, the attendee row before; data, the
   * row after, reported on a series from the first date it got a seat for.
   * Never a {@link #POST_EVENT_RESPONSE_SENT}: nobody answered.
   */
  public static final String            POST_EVENT_ATTENDEE_PROMOTED   = "exo.agenda.event.attendee.promoted";

  /**
   * An answer stored as a Yes filled the seats of a date while their pool was
   * not marked as having reached its capacity: the answer filling the last
   * seat, or, after a reset that cleared the mark while the answers it kept
   * still fill the pool, a Yes given again by an attendee holding one of
   * those seats. Source, the identifier of the event row whose mark reports
   * the pool: the pool's own row, or the series' row for the stored row of a
   * confirmed date holding the series' limit and not over, which the series
   * reports once with the dates it carries (D21); data, the occurrence id of
   * the date filled, null on an event of no series.
   */
  public static final String            POST_EVENT_CAPACITY_REACHED    = "exo.agenda.event.capacity.reached";

  public static final String            POST_CREATE_AGENDA_EVENT_POLL  = "exo.agenda.event.poll.created";

  public static final String            POST_VOTES_AGENDA_EVENT_POLL   = "exo.agenda.event.poll.voted.all";

  public static final String            POST_VOTE_AGENDA_EVENT_POLL    = "exo.agenda.event.poll.voted";

  public static final String            POST_DISMISS_AGENDA_EVENT_POLL = "exo.agenda.event.poll.dismissed";

  private Utils() {
  }

  public static List<Long> getCalendarOwnersOfUser(SpaceService spaceService,
                                                   IdentityManager identityManager,
                                                   Identity userIdentity) {
    List<Long> calendarOwners = new ArrayList<>();
    String userIdentityId = userIdentity.getId();
    calendarOwners.add(Long.parseLong(userIdentityId));
    try {
      Utils.addUserSpacesIdentities(spaceService, identityManager, userIdentity.getRemoteId(), calendarOwners);
    } catch (Exception e) {
      throw new IllegalStateException("Error while retrieving spaces of user with id: " + userIdentityId, e);
    }
    return calendarOwners;
  }

  public static void addUserSpacesIdentities(SpaceService spaceService,
                                             IdentityManager identityManager,
                                             String username,
                                             List<Long> identityIds) throws Exception {
    ListAccess<Space> userSpaces = spaceService.getMemberSpaces(username);
    int spacesSize = userSpaces.getSize();
    int offsetToFetch = 0;
    int limitToFetch = spacesSize > 20 ? 20 : spacesSize;
    while (limitToFetch > 0) {
      Space[] spaces = userSpaces.load(offsetToFetch, limitToFetch);
      Arrays.stream(spaces).forEach(space -> {
        Identity spaceIdentity = identityManager.getOrCreateIdentity(SpaceIdentityProvider.NAME, space.getPrettyName());
        identityIds.add(Long.parseLong(spaceIdentity.getId()));
      });
      offsetToFetch += limitToFetch;
      limitToFetch = (spacesSize - offsetToFetch) > 20 ? 20 : (spacesSize - offsetToFetch);
    }
  }

  public static List<Event> getOccurrences(Event event, LocalDate from, LocalDate to, int limit) {
    ZoneId timeZone = event.getTimeZoneId();

    TimeZone ical4jTimezone = getICalTimeZone(timeZone);
    boolean allDay = event.isAllDay();
    ZonedDateTime startTime = allDay ? event.getStart().toLocalDate().atStartOfDay(timeZone)
                                     : event.getStart();
    ZonedDateTime endTime = allDay ? event.getEnd()
                                          .toLocalDate()
                                          .atStartOfDay(timeZone)
                                          .plusDays(1)
                                          .minusSeconds(1)
                                   : event.getEnd();

    DateTime startDateTime = new DateTime(Date.from(startTime.toInstant()));
    startDateTime.setTimeZone(ical4jTimezone);
    DateTime endDateTime = new DateTime(Date.from(endTime.toInstant()));
    endDateTime.setTimeZone(ical4jTimezone);

    VEvent vevent = new VEvent(startDateTime, endDateTime, event.getSummary());
    EventRecurrence recurrence = event.getRecurrence();
    Recur recur = getICalendarRecur(recurrence, timeZone);
    vevent.getProperties().add(new RRule(recur));

    ZonedDateTime fromTime = from.atStartOfDay(timeZone);
    if (to == null) {
      ZonedDateTime overallEnd = recurrence.getOverallEnd();
      if (overallEnd == null) {
        to = from.plusYears(5);
      } else {
        to = overallEnd.withZoneSameInstant(ZoneOffset.UTC).toLocalDate();
      }
    }
    ZonedDateTime toTime = to.atStartOfDay(timeZone).plusDays(1).minusSeconds(1);
    DateTime ical4jFrom = new DateTime(Date.from(fromTime.toInstant()));
    ical4jFrom.setTimeZone(ical4jTimezone);
    DateTime ical4jTo = new DateTime(Date.from(toTime.toInstant()));
    ical4jTo.setTimeZone(ical4jTimezone);
    DateList dates = limit > 0 ? recur.getDates(startDateTime, ical4jFrom, ical4jTo, null, limit)
                               : recur.getDates(startDateTime, ical4jFrom, ical4jTo, null);
    if (dates == null || dates.isEmpty()) {
      return Collections.emptyList();
    }
    @SuppressWarnings("all")
    List<LocalDate> occurrencesIds = (List<LocalDate>) dates.stream()
                                                            .map(date -> getOccurrenceId(allDay,
                                                                                         ((DateTime) date),
                                                                                         timeZone).toLocalDate())
                                                            .collect(Collectors.toList());

    if (limit > 0 && dates.size() >= limit) {
      // Limit period of dates to retrieve of this recurrence to date where we
      // have at maximum 'limit' occurrences that will be retrieved
      ical4jTo = (DateTime) dates.get(limit - 1);
      long duration = (endTime.toEpochSecond() - startTime.toEpochSecond()) * 1000;

      ical4jTo = new DateTime(ical4jTo.getTime() + duration + 1000);
      ical4jTo.setTimeZone(ical4jTimezone);
    }
    Period period = new Period(ical4jFrom, ical4jTo);
    period.setTimeZone(ical4jTimezone);
    PeriodList list = vevent.calculateRecurrenceSet(period);

    List<Event> occurrences = new ArrayList<>();

    Iterator<?> periods = list.iterator();
    while (periods.hasNext()) {
      Period occurrencePeriod = (Period) periods.next();
      ZonedDateTime occurrenceId = null;
      DateTime eventStartDate = occurrencePeriod.getStart();
      occurrenceId = getOccurrenceId(allDay, eventStartDate, timeZone);
      if (!occurrencesIds.contains(occurrenceId.toLocalDate())) {
        continue;
      }
      Event occurrence = event.clone();
      occurrence.setId(0);
      occurrence.setStart(eventStartDate.toInstant().atZone(timeZone));
      occurrence.setEnd(occurrencePeriod.getEnd().toInstant().atZone(timeZone));
      occurrence.setOccurrence(new EventOccurrence(occurrenceId, false, false));
      occurrence.setParentId(event.getId());
      occurrence.setRecurrence(null);
      occurrences.add(occurrence);
    }
    return occurrences;
  }

  public static ZonedDateTime getOccurrenceId(boolean allDay, DateTime eventStartDate, ZoneId eventStartDateTimeZone) {
    if (allDay) {
      return eventStartDate.toInstant()
                           .atZone(eventStartDateTimeZone)
                           .withZoneSameLocal(ZoneOffset.UTC);
    } else {
      return eventStartDate.toInstant()
                           .atZone(eventStartDateTimeZone)
                           .withZoneSameInstant(ZoneOffset.UTC);
    }
  }

  public static ZonedDateTime getOccurrenceId(boolean allDay, ZonedDateTime eventStartDate, ZoneId eventStartDateTimeZone) {
    if (allDay) {
      // An all-day id names a date in one of three forms: a UTC midnight; the
      // local start of the date the recurrence computes, carried as UTC, which
      // is past midnight once a change of offset skipped one; or, before
      // TASK-39591, the instant of that local start. West of UTC the date of
      // the first two is their UTC date, the instant read in the zone falling
      // on the day before; east of it the date of the last one is its date in
      // the zone, its UTC date being the day before. The later of both dates is
      // the date in every case
      LocalDate utcDate = eventStartDate.withZoneSameInstant(ZoneOffset.UTC).toLocalDate();
      LocalDate zoneDate = eventStartDate.withZoneSameInstant(eventStartDateTimeZone).toLocalDate();
      return (zoneDate.isAfter(utcDate) ? zoneDate : utcDate).atStartOfDay(ZoneOffset.UTC);
    } else {
      return eventStartDate.withZoneSameInstant(eventStartDateTimeZone)
                           .withZoneSameInstant(ZoneOffset.UTC);
    }
  }

  /**
   * The date of a series an occurrence id designates. An all-day id is read as
   * {@link #getOccurrenceId(boolean, ZonedDateTime, ZoneId)} normalises it, the
   * later of its UTC date and its date in the series' zone: a UTC midnight, the
   * local start of a date carried as UTC, also past midnight once a change of
   * offset skipped one, and the instant of that local start, as all-day ids
   * were before TASK-39591, each name their date. A timed id is read in the
   * series' zone.
   *
   * @param series the series
   * @param occurrenceId an occurrence id of the series, normalised or not
   * @return the date of the series it designates
   */
  public static LocalDate getSeriesDate(Event series, ZonedDateTime occurrenceId) {
    ZoneId zone = series.getTimeZoneId() == null ? ZoneOffset.UTC : series.getTimeZoneId();
    if (series.isAllDay()) {
      return getOccurrenceId(true, occurrenceId, zone).toLocalDate();
    }
    return occurrenceId.withZoneSameInstant(zone).toLocalDate();
  }

  /**
   * The rule of a series whose first date is moved without a new repetition.
   * The agenda page stores the day the dates fall on, « every week on Monday »,
   * which would keep the later dates on the former day.
   *
   * @param series the series as stored
   * @param newStart the first date given to it, null when not given
   * @return its rule naming the new day; null when the rule stays as it is: it
   *         names no day to move, or names the new day already
   */
  public static EventRecurrence getRecurrenceMovedTo(Event series, ZonedDateTime newStart) {
    EventRecurrence stored = series.getRecurrence();
    if (stored == null || newStart == null) {
      return null;
    }
    EventRecurrence moved = stored.clone();
    movePatternDay(moved, getSeriesDate(series, series.getStart()), getSeriesDate(series, newStart), true);
    boolean sameDays = Objects.equals(stored.getByDay(), moved.getByDay())
        && Objects.equals(stored.getByMonthDay(), moved.getByMonthDay())
        && Objects.equals(stored.getByMonth(), moved.getByMonth());
    // Fewer days: the new one was named already, among others that stay
    boolean namedAlready = CollectionUtils.size(moved.getByDay()) < CollectionUtils.size(stored.getByDay())
        || CollectionUtils.size(moved.getByMonthDay()) < CollectionUtils.size(stored.getByMonthDay());
    if (sameDays || namedAlready) {
      return null;
    }
    if (moved.getType() == EventRecurrenceType.WEEK_DAYS) {
      // Its days are no longer Monday to Friday, which the page reads the type as
      moved.setType(EventRecurrenceType.CUSTOM);
    }
    return moved;
  }

  /**
   * The rule of a series given its own frequency again: what isn't given stays
   * as it is stored, its end, its interval and the days it names, the first
   * date's day moving with it.
   *
   * @param series the series as stored
   * @param newStart the first date given to it, null when not given
   * @param frequency the frequency given
   * @param interval the interval given, 0 or less when not given
   * @param until the last day given, null when not given
   * @param count the number of dates given, 0 when not given, less than 0 for a
   *          series without an end unless a last day is given; a number wins
   *          over a last day
   * @return the whole rule to save; null when the event isn't a series or has
   *         another frequency, whose rule is then only what is given
   */
  public static EventRecurrence getRecurrenceGivenAgain(Event series,
                                                        ZonedDateTime newStart,
                                                        EventRecurrenceFrequency frequency,
                                                        int interval,
                                                        LocalDate until,
                                                        int count) {
    EventRecurrence stored = series.getRecurrence();
    if (stored == null || stored.getFrequency() != frequency) {
      return null;
    }
    EventRecurrence moved = getRecurrenceMovedTo(series, newStart);
    EventRecurrence recurrence = moved == null ? stored.clone() : moved;
    recurrence.setInterval(interval > 0 ? interval : Math.max(1, stored.getInterval()));
    if (recurrence.getInterval() > 1 && recurrence.getType() == EventRecurrenceType.WEEK_DAYS) {
      // The page reads this type as every week
      recurrence.setType(EventRecurrenceType.CUSTOM);
    }
    if (count != 0 || until != null) {
      recurrence.setCount(Math.max(0, count));
      recurrence.setUntil(count > 0 ? null : until);
    }
    // The text the save compares the rules with
    recurrence.setRrule(getICalendarRecur(recurrence, series.getTimeZoneId()).toString());
    return recurrence;
  }

  /**
   * Moves a day a rule names from the day its first date falls on to
   * another: a weekday of a weekly rule or, in a rule naming no weekday and
   * counting its days from the first of the month, a day of the month a
   * monthly rule names or the one day of a yearly rule; any other rule is
   * left as it is. In the series' own rule the first date stands for the
   * day of the split date, which moves among the others the rule names. In a
   * rule the change gives, only a rule naming that single day moves: which
   * of several days it stands for is not the server's to guess, and a list
   * as it is stored names them in the series' zone already. A rule with an
   * interval of 2 or more counts it from the period of its frequency the
   * first date falls in, such as its week or its month.
   *
   * @param recurrence the rule, changed in place
   * @param from the day the first date falls on, as the rule names it
   * @param to the day the rule must name instead
   * @param amongOthers whether the day moves among others the rule names
   */
  public static void movePatternDay(EventRecurrence recurrence, LocalDate from, LocalDate to, boolean amongOthers) {
    if (from.equals(to)) {
      return;
    }
    if (recurrence.getFrequency() == EventRecurrenceFrequency.WEEKLY) {
      recurrence.setByDay(moveDay(recurrence.getByDay(),
                                  weekdayOf(from.getDayOfWeek()),
                                  weekdayOf(to.getDayOfWeek()),
                                  amongOthers));
    } else if (recurrence.getFrequency() == EventRecurrenceFrequency.MONTHLY
        && CollectionUtils.isEmpty(recurrence.getByDay())) {
      recurrence.setByMonthDay(moveDay(recurrence.getByMonthDay(),
                                       String.valueOf(from.getDayOfMonth()),
                                       String.valueOf(to.getDayOfMonth()),
                                       amongOthers));
    } else if (recurrence.getFrequency() == EventRecurrenceFrequency.YEARLY && CollectionUtils.isEmpty(recurrence.getByDay())
        && List.of(String.valueOf(from.getDayOfMonth())).equals(recurrence.getByMonthDay())) {
      recurrence.setByMonthDay(new ArrayList<>(List.of(String.valueOf(to.getDayOfMonth()))));
      if (List.of(String.valueOf(from.getMonthValue())).equals(recurrence.getByMonth())) {
        recurrence.setByMonth(new ArrayList<>(List.of(String.valueOf(to.getMonthValue()))));
      }
    }
  }

  /**
   * @return the days with the one moved, in their order; the days as they
   *         are when they do not name it, or when it may not move among
   *         others they name
   */
  private static List<String> moveDay(List<String> days, String from, String to, boolean amongOthers) {
    if (days == null || !days.contains(from) || (!amongOthers && days.size() > 1)) {
      return days;
    }
    Set<String> moved = new LinkedHashSet<>();
    days.forEach(day -> moved.add(day.equals(from) ? to : day));
    return new ArrayList<>(moved);
  }

  /**
   * @param day a day of the week
   * @return it as a rule names it, « MO »
   */
  private static String weekdayOf(DayOfWeek day) {
    return day.name().substring(0, 2);
  }

  /**
   * Whether two occurrence ids designate the same date of a series: the same
   * {@link #getSeriesDate}, or, on a series with several dates a day, an
   * hourly or finer rule or one listing several hours, minutes or seconds, the
   * same instant.
   *
   * @param series the series
   * @param occurrenceId an occurrence id of the series
   * @param otherOccurrenceId another occurrence id of the series
   * @return whether both designate the same date
   */
  public static boolean isSameSeriesDate(Event series, ZonedDateTime occurrenceId, ZonedDateTime otherOccurrenceId) {
    if (hasSeveralDatesADay(series.getRecurrence())) {
      return occurrenceId.toEpochSecond() == otherOccurrenceId.toEpochSecond();
    }
    return getSeriesDate(series, occurrenceId).isEqual(getSeriesDate(series, otherOccurrenceId));
  }

  /**
   * Whether a recurrence puts several dates on one day: an hourly or finer
   * rule, or one listing several hours, minutes or seconds.
   *
   * @param recurrence the recurrence, or null
   * @return whether its dates share a day
   */
  public static boolean hasSeveralDatesADay(EventRecurrence recurrence) {
    if (recurrence == null) {
      return false;
    }
    EventRecurrenceFrequency frequency = recurrence.getFrequency();
    return frequency == EventRecurrenceFrequency.HOURLY || frequency == EventRecurrenceFrequency.MINUTELY
        || frequency == EventRecurrenceFrequency.SECONDLY || hasSeveralValues(recurrence.getByHour())
        || hasSeveralValues(recurrence.getByMinute()) || hasSeveralValues(recurrence.getBySecond());
  }

  private static boolean hasSeveralValues(List<String> values) {
    return values != null && values.size() > 1;
  }

  public static Recur getICalendarRecur(EventRecurrence recurrence, ZoneId zoneId) {
    Recur.Builder recurBuilder = new Recur.Builder();
    recurBuilder.frequency(Frequency.valueOf(recurrence.getFrequency().name()));
    recurBuilder.interval(recurrence.getInterval());
    if (recurrence.getCount() > 0) {
      recurBuilder.count(recurrence.getCount() > 0 ? recurrence.getCount() : 0);
    } else if (recurrence.getUntil() != null) {
      ZoneId effectiveZoneId = zoneId != null ? zoneId : ZoneOffset.UTC;
      DateTime dateTime = new DateTime(AgendaDateUtils.toDate(recurrence.getUntil()
        .atStartOfDay(effectiveZoneId)
        .plusDays(1)
        .minusSeconds(1)));
      dateTime.setUtc(true);
      recurBuilder.until(dateTime);
    } else {
      recurBuilder.count(recurrence.getCount() > 0 ? recurrence.getCount() : 0);
    }
    if (recurrence.getBySecond() != null && !recurrence.getBySecond().isEmpty()) {
      NumberList list = new NumberList();
      recurrence.getBySecond().forEach(second -> list.add(Integer.parseInt(second)));
      recurBuilder.secondList(list);
    }
    if (recurrence.getByMinute() != null && !recurrence.getByMinute().isEmpty()) {
      NumberList list = new NumberList();
      recurrence.getByMinute().forEach(minute -> list.add(Integer.parseInt(minute)));
      recurBuilder.minuteList(list);
    }
    if (recurrence.getByHour() != null && !recurrence.getByHour().isEmpty()) {
      NumberList list = new NumberList();
      recurrence.getByHour().forEach(hour -> list.add(Integer.parseInt(hour)));
      recurBuilder.hourList(list);
    }
    if (recurrence.getByDay() != null && !recurrence.getByDay().isEmpty()) {
      WeekDayList list = new WeekDayList();
      recurrence.getByDay().forEach(day -> list.add(new WeekDay(day.toUpperCase())));
      recurBuilder.dayList(list);
    }
    if (recurrence.getByMonthDay() != null && !recurrence.getByMonthDay().isEmpty()) {
      NumberList list = new NumberList();
      recurrence.getByMonthDay().forEach(monthDay -> list.add(Integer.parseInt(monthDay)));
      recurBuilder.monthDayList(list);
    }
    if (recurrence.getByYearDay() != null && !recurrence.getByYearDay().isEmpty()) {
      NumberList list = new NumberList();
      recurrence.getByYearDay().forEach(yearDay -> list.add(Integer.parseInt(yearDay)));
      recurBuilder.yearDayList(list);
    }
    if (recurrence.getByWeekNo() != null && !recurrence.getByWeekNo().isEmpty()) {
      NumberList list = new NumberList();
      recurrence.getByWeekNo().forEach(weekNo -> list.add(Integer.parseInt(weekNo)));
      recurBuilder.weekNoList(list);
    }
    if (recurrence.getByMonth() != null && !recurrence.getByMonth().isEmpty()) {
      MonthList list = new MonthList();
      recurrence.getByMonth().forEach(month -> list.add(new Month(Integer.parseInt(month))));
      recurBuilder.monthList(list);
    }
    if (recurrence.getBySetPos() != null && !recurrence.getBySetPos().isEmpty()) {
      NumberList list = new NumberList();
      recurrence.getBySetPos().forEach(setPos -> list.add(Integer.parseInt(setPos)));
      recurBuilder.setPosList(list);
    }
    return recurBuilder.build();
  }

  /**
   * @param identityManager {@link IdentityManager} service instance
   * @param spaceService {@link SpaceService} service instance
   * @param ownerId calendar owner {@link Identity} technical identifier
   * @param username name of user accessing calendar data
   * @throws IllegalAccessException when the user ACL fails
   */
  public static void checkAclByCalendarOwner(IdentityManager identityManager,
                                             SpaceService spaceService,
                                             long ownerId,
                                             String username) throws IllegalAccessException {
    Identity requestedOwner = identityManager.getIdentity(String.valueOf(ownerId));
    if (requestedOwner == null) {
      throw new IllegalStateException("Calendar owner with id " + ownerId + " wasn't found");
    } else if (requestedOwner.isUser()) {
      if (!StringUtils.equals(requestedOwner.getRemoteId(), username)) {
        throw new IllegalAccessException("User " + username + " is not allowed to retrieve calendar data of user " +
            requestedOwner.getRemoteId());
      }
    } else if (requestedOwner.isSpace()) {
      Space space = spaceService.getSpaceByPrettyName(requestedOwner.getRemoteId());
      if (!spaceService.canManageSpace(space, username)) {
        throw new IllegalAccessException("User " + username + " is not allowed to write calendar data of space " +
            space.getDisplayName());
      }
    } else {
      throw new IllegalStateException("Identity with provider type '" + requestedOwner.getProviderId() +
          "' is not managed in calendar owner field");
    }
  }

  /**
   * @param identityManager {@link IdentityManager} service instance
   * @param spaceService {@link SpaceService} service instance
   * @param ownerId calendar owner {@link Identity} technical identifier
   * @param userIdentityId {@link Identity} identifier of user accessing
   *          calendar data
   * @return true if user can create event in a calendar, else return false
   */
  public static boolean canCreateEvent(IdentityManager identityManager,
                                       SpaceService spaceService,
                                       long ownerId,
                                       long userIdentityId) {
    Identity requestedOwner = identityManager.getIdentity(String.valueOf(ownerId));
    if (requestedOwner == null) {
      return false;
    }
    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null) {
      throw new IllegalStateException("User with id " + userIdentity + " wasn't found");
    } else if (requestedOwner.isUser()) {
      return userIdentityId == Long.parseLong(requestedOwner.getId());
    } else if (requestedOwner.isSpace()) {
      Space space = spaceService.getSpaceByPrettyName(requestedOwner.getRemoteId());
      return spaceService.canRedactOnSpace(space, userIdentity.getRemoteId());
    } else {
      return false;
    }
  }

  /**
   * @param identityManager {@link IdentityManager} service instance
   * @param spaceService {@link SpaceService} service instance
   * @param ownerId calendar owner {@link Identity} technical identifier
   * @return true if owner is a space and has at least one redactor, else return
   *         false
   */
  public static boolean canInviteeEdit(IdentityManager identityManager,
                                       SpaceService spaceService,
                                       long ownerId) {
    Identity requestedOwner = identityManager.getIdentity(String.valueOf(ownerId));
    if (requestedOwner == null) {
      return false;
    }

    if (requestedOwner.isUser()) {
      return false;
    } else if (requestedOwner.isSpace()) {
      Space space = spaceService.getSpaceByPrettyName(requestedOwner.getRemoteId());
      return space != null && (space.getRedactors() == null || space.getRedactors().length == 0);
    } else {
      return false;
    }
  }

  /**
   * @param identityManager {@link IdentityManager} service instance
   * @param spaceService {@link SpaceService} service instance
   * @param ownerId calendar owner {@link Identity} technical identifier
   * @param userIdentityId {@link Identity} identifier of user accessing
   *          calendar data
   * @return true if user can modify calendar or its events, else return false
   */
  public static boolean canEditCalendar(IdentityManager identityManager,
                                        SpaceService spaceService,
                                        long ownerId,
                                        long userIdentityId) {
    Identity requestedOwner = identityManager.getIdentity(String.valueOf(ownerId));
    if (requestedOwner == null) {
      return false;
    }
    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null) {
      throw new IllegalStateException("User with id " + userIdentity + " wasn't found");
    }

    if (requestedOwner.isUser()) {
      return userIdentityId == Long.parseLong(requestedOwner.getId());
    } else if (requestedOwner.isSpace()) {
      Space space = spaceService.getSpaceByPrettyName(requestedOwner.getRemoteId());
      return spaceService.canManageSpace(space, userIdentity.getRemoteId());
    } else {
      return false;
    }
  }

  /**
   * Whether a user may publish a calendar as a private link, and so read, create,
   * reset or delete that link (EXO-90252).
   * <p>
   * A personal calendar: its owner. A space calendar: a <b>real manager</b> of
   * the space — a member holding the manager role, social's
   * {@code isMember(space, user) && isManager(space, user)}. Deliberately not
   * {@link #canEditCalendar}, whose {@code SpaceService.canManageSpace} also
   * admits super-managers (platform administrators, holders of the space
   * template's admin permission) who are not managers of that space: a link
   * anyone can read from outside eXo is published by the people who run the
   * space, and only while they do.
   *
   * @param identityManager {@link IdentityManager} service instance
   * @param spaceService {@link SpaceService} service instance
   * @param ownerId calendar owner {@link Identity} technical identifier
   * @param userIdentityId {@link Identity} identifier of the user
   * @return true when the user may publish the calendar
   */
  public static boolean canPublishCalendar(IdentityManager identityManager,
                                           SpaceService spaceService,
                                           long ownerId,
                                           long userIdentityId) {
    Identity requestedOwner = identityManager.getIdentity(String.valueOf(ownerId));
    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (requestedOwner == null || userIdentity == null) {
      return false;
    } else if (requestedOwner.isUser()) {
      return userIdentityId == Long.parseLong(requestedOwner.getId());
    } else if (requestedOwner.isSpace()) {
      Space space = spaceService.getSpaceByPrettyName(requestedOwner.getRemoteId());
      String username = userIdentity.getRemoteId();
      return space != null && spaceService.isMember(space, username) && spaceService.isManager(space, username);
    }
    return false;
  }

  /**
   * @param identityManager {@link IdentityManager} service instance
   * @param spaceService {@link SpaceService} service instance
   * @param ownerId calendar owner {@link Identity} technical identifier
   * @param userIdentityId {@link Identity} identifier of user accessing
   *          calendar data
   * @return true if user can access calendar or its events, else return false
   */
  public static boolean canAccessCalendar(IdentityManager identityManager,
                                          SpaceService spaceService,
                                          long ownerId,
                                          long userIdentityId) {
    Identity requestedOwner = identityManager.getIdentity(String.valueOf(ownerId));
    if (requestedOwner == null) {
      return false;
    }

    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null) {
      throw new IllegalStateException("User with id " + userIdentity + " wasn't found");
    } else if (requestedOwner.isUser()) {
      return userIdentityId == Long.parseLong(requestedOwner.getId());
    } else if (requestedOwner.isSpace()) {
      Space space = spaceService.getSpaceByPrettyName(requestedOwner.getRemoteId());
      return spaceService.canViewSpace(space, userIdentity.getRemoteId());
    } else {
      return false;
    }
  }

  /**
   * The non-attendee half of the event visibility rule, shared by
   * {@code AgendaEventService#canAccessEvent} and
   * {@code AgendaEventAttendeeService#canRespondToEvent} so that both apply one
   * rule: the calendar exists and isn't deleted, the identity is a user (a
   * space acting as principal, or a guest identity, reaches an event only as
   * an attendee) and the user can access the calendar owner: themselves, or a
   * space they can view.
   *
   * @param identityManager {@link IdentityManager} service instance
   * @param spaceService {@link SpaceService} service instance
   * @param calendar {@link Calendar} of the event, as stored
   * @param userIdentityId {@link Identity} identifier of the user
   * @return true if the user can access the events of the calendar through
   *         its owner, else false
   */
  public static boolean canAccessEventCalendar(IdentityManager identityManager,
                                               SpaceService spaceService,
                                               Calendar calendar,
                                               long userIdentityId) {
    if (calendar == null || calendar.isDeleted()) {
      return false;
    }
    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null || !StringUtils.equals(OrganizationIdentityProvider.NAME, userIdentity.getProviderId())) {
      return false;
    }
    return canAccessCalendar(identityManager, spaceService, calendar.getOwnerId(), userIdentityId);
  }

  /**
   * Broadcasts an event, or, while a decide step runs on the thread, queues it
   * for after that step's transaction has committed: a listener that reads the
   * state back must see it committed.
   *
   * @param listenerService the listener service
   * @param eventName the event name
   * @param source the event source
   * @param data the event data
   */
  public static void broadcastEvent(ListenerService listenerService, String eventName, Object source, Object data) {
    if (DecideContext.queue(() -> broadcastEvent(listenerService, eventName, source, data))) {
      return;
    }
    try {
      listenerService.broadcast(eventName, source, data);
    } catch (Exception e) {
      LOG.warn("Error broadcasting event '" + eventName + "' using source '" + source + "' and data " + data, e);
    }
  }

  public static Identity getIdentityById(IdentityManager identityManager, long identityId) {
    return getIdentityById(identityManager, String.valueOf(identityId));
  }

  public static Identity getIdentityById(IdentityManager identityManager, String identityId) {
    return identityManager.getIdentity(identityId);
  }

  /**
   * @param identityManager the identities, read by id
   * @param attendees the rows of an event
   * @return whether one of them is a person from outside the platform: a guest
   *         invited by e-mail address, who has no account. An open event never
   *         holds one
   */
  public static boolean holdsExternalGuest(IdentityManager identityManager, Collection<EventAttendee> attendees) {
    return attendees != null
        && attendees.stream().anyMatch(attendee -> isExternalGuest(getIdentityById(identityManager, attendee.getIdentityId())));
  }

  /**
   * @param identity an attendee's identity, null when it no longer exists
   * @return whether it is a guest invited by e-mail address, with no account
   */
  public static boolean isExternalGuest(Identity identity) {
    return identity != null && AgendaGuestUserIdentityProvider.NAME.equals(identity.getProviderId());
  }

  public static long getIdentityIdByUsername(IdentityManager identityManager, String username) {
    Identity identity = identityManager.getOrCreateIdentity(OrganizationIdentityProvider.NAME, username);
    if (identity == null) {
      return 0;
    } else {
      return Long.parseLong(identity.getId());
    }
  }

  public static List<String> getSpaceMembersBySpaceName(String spaceName, SpaceService spaceService) {
    String[] members = spaceService.getSpaceByPrettyName(spaceName).getMembers();
    return Arrays.asList(members);
  }

  /**
   * Reads the rows of many identifiers by slices of
   * {@value #MAX_IDS_PER_QUERY}, since a database driver bounds the parameters
   * of a statement.
   *
   * @param <T> row type
   * @param ids identifiers, none of them read for an empty collection
   * @param read the read of one slice
   * @return the rows of all the slices
   */
  public static <T> List<T> readBySlices(Collection<Long> ids, Function<List<Long>, List<T>> read) {
    List<Long> distinctIds = ids.stream().distinct().toList();
    List<T> rows = new ArrayList<>();
    for (int from = 0; from < distinctIds.size(); from += MAX_IDS_PER_QUERY) {
      rows.addAll(read.apply(distinctIds.subList(from, Math.min(from + MAX_IDS_PER_QUERY, distinctIds.size()))));
    }
    return rows;
  }

  /**
   * The identifiers the attendees and the conferences of the events of a list
   * are stored under: the series' for a computed occurrence, the event's
   * otherwise. A masked event shows neither, so it is left out.
   *
   * @param events events already filtered by the reader's rights
   * @return each identifier once
   */
  public static List<Long> getShownContentEventIds(Collection<? extends Event> events) {
    return events.stream()
                 .filter(event -> !event.isMasked())
                 .map(event -> event.getId() > 0 ? event.getId() : event.getParentId())
                 .distinct()
                 .toList();
  }

  public static boolean isEventAttendee(IdentityManager identityManager,
                                        SpaceService spaceService,
                                        long identityId,
                                        EventAttendeeList eventAttendeeList) {
    return isEventAttendee(identityManager, spaceService, identityId, eventAttendeeList.getEventAttendees());
  }

  public static boolean isEventAttendee(IdentityManager identityManager,
                                        SpaceService spaceService,
                                        long identityId,
                                        List<EventAttendee> eventAttendees) {
    Identity userIdentity = identityManager.getIdentity(String.valueOf(identityId));
    if (userIdentity == null) {
      return false;
    } else {
      return eventAttendees != null
             && eventAttendees.stream()
                              .anyMatch(eventAttendee -> {
                                if (identityId == eventAttendee.getIdentityId()) {
                                  return true;
                                } else if (userIdentity.isUser()) {
                                  Identity identity = identityManager.getIdentity(String.valueOf(eventAttendee.getIdentityId()));
                                  if (identity.isSpace()) {
                                    Space space = spaceService.getSpaceByPrettyName(identity.getRemoteId());
                                    return spaceService.canViewSpace(space, userIdentity.getRemoteId());
                                  }
                                }
                                return false;
                              });
    }
  }

  public static net.fortuna.ical4j.model.TimeZone getICalTimeZone(ZoneId zoneId) {
    return ICal4jTimeZoneRegistryHolder.INSTANCE.getTimeZone(zoneId.getId());
  }

  /**
   * @param zoneId a time zone
   * @return true when the calendar library can write it: it doesn't know a plain
   *         offset, and a zone added to Java after its table comes back empty
   */
  public static boolean isCalendarTimeZone(ZoneId zoneId) {
    net.fortuna.ical4j.model.TimeZone timeZone = getICalTimeZone(zoneId);
    return timeZone != null && !timeZone.getVTimeZone().getObservances().isEmpty();
  }

  public static ZonedDateTime toDateTime(String dateTimeString, ZoneId userTimeZone) {
    long dateTimeMS = Long.parseLong(dateTimeString);
    ZonedDateTime dateTime = AgendaDateUtils.fromDate(new Date(dateTimeMS));
    return dateTime.withZoneSameLocal(ZoneOffset.UTC).withZoneSameInstant(userTimeZone);
  }

  public static void detectEventModifiedFields(Event newEvent, Event oldEvent, AgendaEventModification eventModification) {
    eventModification.setFormerStart(oldEvent.getStart());
    eventModification.setFormerEnd(oldEvent.getEnd());
    if (!StringUtils.equals(newEvent.getSummary(), oldEvent.getSummary())) {
      eventModification.addModificationType(AgendaEventModificationType.SUMMARY_UPDATED);
    }
    if (!StringUtils.equals(newEvent.getDescription(), oldEvent.getDescription())) {
      eventModification.addModificationType(AgendaEventModificationType.DESCRIPTION_UPDATED);
    }
    if (!StringUtils.equals(newEvent.getLocation(), oldEvent.getLocation())) {
      eventModification.addModificationType(AgendaEventModificationType.LOCATION_UPDATED);
    }
    if (!StringUtils.equals(newEvent.getColor(), oldEvent.getColor())) {
      eventModification.addModificationType(AgendaEventModificationType.COLOR_UPDATED);
    }
    if (newEvent.isAllDay()) {
      if (!newEvent.getStart()
                   .toLocalDate()
                   .equals(oldEvent.getStart().toLocalDate())) {
        eventModification.addModificationType(AgendaEventModificationType.START_DATE_UPDATED);
      }
      if (!newEvent.getEnd()
                   .toLocalDate()
                   .equals(oldEvent.getEnd().toLocalDate())) {
        eventModification.addModificationType(AgendaEventModificationType.END_DATE_UPDATED);
      }
    } else {
      if (!newEvent.getStart()
                   .withZoneSameInstant(ZoneOffset.UTC)
                   .equals(oldEvent.getStart().withZoneSameInstant(ZoneOffset.UTC))) {
        eventModification.addModificationType(AgendaEventModificationType.START_DATE_UPDATED);
      }
      if (!newEvent.getEnd()
                   .withZoneSameInstant(ZoneOffset.UTC)
                   .equals(oldEvent.getEnd().withZoneSameInstant(ZoneOffset.UTC))) {
        eventModification.addModificationType(AgendaEventModificationType.END_DATE_UPDATED);
      }
    }
    if (newEvent.isAllDay() != oldEvent.isAllDay()) {
      eventModification.addModificationType(AgendaEventModificationType.START_DATE_UPDATED);
      eventModification.addModificationType(AgendaEventModificationType.END_DATE_UPDATED);
    }
    if (newEvent.isAllowAttendeeToUpdate() != oldEvent.isAllowAttendeeToUpdate()) {
      eventModification.addModificationType(AgendaEventModificationType.ALLOW_MODIFY_UPDATED);
    }
    if (newEvent.isAllowAttendeeToInvite() != oldEvent.isAllowAttendeeToInvite()) {
      eventModification.addModificationType(AgendaEventModificationType.ALLOW_INVITE_UPDATED);
    }
    if (!Objects.equals(newEvent.getOpen(), oldEvent.getOpen())) {
      eventModification.addModificationType(AgendaEventModificationType.OPEN_UPDATED);
    }
    // A limit not stated is no limit, as the column stores it
    if (!Objects.equals(Objects.requireNonNullElse(newEvent.getCapacity(), 0),
                        Objects.requireNonNullElse(oldEvent.getCapacity(), 0))) {
      eventModification.addModificationType(AgendaEventModificationType.CAPACITY_UPDATED);
    }
    if (newEvent.getCalendarId() != oldEvent.getCalendarId()) {
      eventModification.addModificationType(AgendaEventModificationType.OWNER_UPDATED);
    }
    if (newEvent.getAvailability() != oldEvent.getAvailability()) {
      eventModification.addModificationType(AgendaEventModificationType.AVAILABILITY_UPDATED);
    }
    if (newEvent.getVisibility() != oldEvent.getVisibility()) {
      eventModification.addModificationType(AgendaEventModificationType.VISIBILITY_UPDATED);
    }
    eventModification.setRestored(newEvent.getStatus() == EventStatus.CONFIRMED && oldEvent.getStatus() == EventStatus.CANCELLED);
    if (newEvent.getStatus() != oldEvent.getStatus()) {
      eventModification.addModificationType(AgendaEventModificationType.STATUS_UPDATED);
      if (EventStatus.CONFIRMED.equals(newEvent.getStatus()) && EventStatus.TENTATIVE.equals(oldEvent.getStatus())) {
        eventModification.addModificationType(AgendaEventModificationType.SWITCHED_DATE_POLL_TO_EVENT);
      } else if (EventStatus.TENTATIVE.equals(newEvent.getStatus()) && EventStatus.CONFIRMED.equals(oldEvent.getStatus())) {
        eventModification.addModificationType(AgendaEventModificationType.SWITCHED_EVENT_TO_DATE_POLL);
      }
    }
    if (!newEvent.getTimeZoneId().equals(oldEvent.getTimeZoneId())) {
      eventModification.addModificationType(AgendaEventModificationType.TIMEZONE_UPDATED);
    }
    if (!Objects.equals(newEvent.getRecurrence(), oldEvent.getRecurrence())) {
      eventModification.addModificationType(AgendaEventModificationType.RECURRENCE_UPDATED);
      eventModification.setShortened(isShortened(newEvent, oldEvent));
    }
  }

  /**
   * @param newEvent an event as saved
   * @param oldEvent the event as it was
   * @return true when both are series and the new one ends sooner: fewer times,
   *         an earlier end, or an end where there was none. An end moved
   *         earlier as many days as the start is no shortening
   */
  private static boolean isShortened(Event newEvent, Event oldEvent) {
    EventRecurrence recurrence = newEvent.getRecurrence();
    EventRecurrence former = oldEvent.getRecurrence();
    if (recurrence == null || former == null) {
      return false;
    }
    if (recurrence.getCount() > 0) {
      return former.getCount() <= 0 || recurrence.getCount() < former.getCount();
    }
    if (recurrence.getUntil() == null) {
      return false;
    }
    if (former.getCount() > 0 || former.getUntil() == null) {
      return true;
    }
    return recurrence.getUntil().isBefore(former.getUntil())
        && ChronoUnit.DAYS.between(getFirstDay(newEvent), recurrence.getUntil()) < ChronoUnit.DAYS.between(getFirstDay(oldEvent),
                                                                                                          former.getUntil());
  }

  /**
   * @param series a series
   * @return its first day, in its own time zone as the day it ends
   */
  private static LocalDate getFirstDay(Event series) {
    return series.isAllDay() || series.getTimeZoneId() == null ? series.getStart().toLocalDate()
                                                               : series.getStart()
                                                                       .withZoneSameInstant(series.getTimeZoneId())
                                                                       .toLocalDate();
  }

  public static String getResourceBundleLabel(Locale locale, String label) {
    ResourceBundleService resourceBundleService = ExoContainerContext.getService(ResourceBundleService.class);
    try {
      return resourceBundleService.getResourceBundle(ArrayUtils.addAll(resourceBundleService.getSharedResourceBundleNames(),
                                                                       "locale.portlet.Agenda"),
                                                     locale)
                                  .getString(label);
    } catch (MissingResourceException mre) {
      return label;
    }
  }

  /**
   * Tells whether following a link runs a script or opens a document in the
   * page of whoever follows it: its scheme is <code>javascript:</code>,
   * <code>vbscript:</code> or <code>data:</code>. The scheme is compared
   * without case, and after removing every control character and space, so a
   * value a browser reads as one of these schemes once it has trimmed it and
   * dropped its tabs and line breaks is recognised too.
   *
   * @param url a link, may be null
   * @return true when the link uses one of these schemes
   */
  public static boolean isScriptUrl(String url) {
    if (url == null) {
      return false;
    }
    String normalizedUrl = SCRIPT_URL_IGNORED_CHARACTERS.matcher(url).replaceAll("").toLowerCase(Locale.ROOT);
    return SCRIPT_URL_SCHEMES.stream().anyMatch(normalizedUrl::startsWith);
  }

  /**
   * Refuses web conferences whose link uses a scheme
   * {@link #isScriptUrl(String)} recognises.
   *
   * @param conferences conferences to check, may be null
   * @throws IllegalArgumentException with the message code
   *           {@link #CONFERENCE_URL_NOT_ALLOWED} when one of them has such a
   *           link
   */
  public static void checkConferenceUrls(Collection<EventConference> conferences) {
    if (conferences != null
        && conferences.stream().anyMatch(conference -> conference != null && isScriptUrl(conference.getUrl()))) {
      throw new IllegalArgumentException(CONFERENCE_URL_NOT_ALLOWED);
    }
  }

  /**
   * Escapes a string for insertion into an HTML text node.
   *
   * <p>Deliberately not {@code HTMLEntityEncoder}: that encoder escapes ordinary
   * punctuation as well as markup, so a label reading "Your answer has been
   * recorded: Accepted" reached the guest as "recorded&#38;#x3a; Accepted". The five
   * characters below are the ones that can change how a browser parses a text
   * node; everything else is left as the translator wrote it.</p>
   *
   * <p>Escaping is kept rather than dropped even though every value on this page
   * comes from eXo's own resource bundles: those bundles are translated through
   * Crowdin, so their content is only as trusted as the translation pipeline.</p>
   *
   * <p>Package-private rather than private so the escaping can be pinned directly:
   * the page itself renders resource-bundle keys under a bare unit test, which
   * leaves no punctuation in it to assert on.</p>
   *
   * @param text the text to escape, may be null
   * @return the escaped text, or an empty string when the input is null
   */
  static String escapeHtmlText(String text) {
    if (text == null) {
      return "";
    }
    return text.replace("&", "&amp;")
               .replace("<", "&lt;")
               .replace(">", "&gt;")
               .replace("\"", "&quot;")
               .replace("'", "&#39;");
  }

  /**
   * Builds the minimal HTML page acknowledging an answer given through a
   * tokenised invitation link, naming the answer that was recorded.
   *
   * <p>
   * It was introduced for an external attendee - a guest invited by mail
   * address, having no account on the platform - who cannot be redirected to
   * the event page of the portal, which would only display a login form to
   * them (EXO-89705). Since EXO-89753 it serves a second reader with the same
   * problem for a different reason: somebody answering from the description of
   * their calendar copy, on a client which renders no RSVP control of its own.
   * That reader gets no feedback whatsoever from the client they clicked in, so
   * <b>the page has to say what was recorded, not merely that something was</b>
   * - which is why the answer is named in the sentence rather than implied by
   * the page having loaded at all.
   *
   * @param response the {@link EventAttendeeResponse} that has just been
   *          recorded for the attendee
   * @param locale {@link Locale} used to translate the labels of the page, the
   *          default {@link Locale} of the server is used when null
   * @return the HTML content of the confirmation page
   */
  public static String buildGuestResponseConfirmationPage(EventAttendeeResponse response, Locale locale) {
    Locale pageLocale = locale == null ? Locale.getDefault() : locale;
    String responseLabel = getResourceBundleLabel(pageLocale, getResponseLabelKey(response));
    String recorded =
                    escapeHtmlText(MessageFormat.format(getResourceBundleLabel(pageLocale, GUEST_RESPONSE_RECORDED_LABEL),
                                                            responseLabel));
    String hint = escapeHtmlText(getResourceBundleLabel(pageLocale, GUEST_RESPONSE_HINT_LABEL));
    return buildStandaloneAnswerPage(pageLocale, GUEST_RESPONSE_TITLE_LABEL, recorded, hint, null);
  }

  /**
   * Builds the page shown to somebody who follows an invitation link whose
   * meeting is over.
   *
   * <p>
   * The alternative was to let the refusal fall through as a bare 401, which
   * tells its reader nothing at all: they clicked an Accept button in an
   * invitation and got a blank error, with no way to tell whether they had
   * answered, whether the link was broken, or whether they were looking at a
   * fault of their own. This is the same self contained surface the
   * confirmation above uses, saying instead that the invitation can no longer
   * be answered here - and carrying a way into eXo, where the meeting can
   * still be looked at and, if it has not happened yet, still be answered.
   *
   * <p>
   * The link is offered rather than followed. Redirecting a guest, who has no
   * account, would land them on a login form - the exact outcome EXO-89705
   * built this page to avoid.
   *
   * @param locale {@link Locale} used to translate the labels of the page, the
   *          default {@link Locale} of the server is used when null
   * @param eventUrl absolute address of the event inside eXo, blank when the
   *          portal cannot be asked for one, in which case the page simply
   *          carries no link
   * @return the HTML content of the expired invitation page
   */
  public static String buildInvitationExpiredPage(Locale locale, String eventUrl) {
    Locale pageLocale = locale == null ? Locale.getDefault() : locale;
    String message = escapeHtmlText(getResourceBundleLabel(pageLocale, INVITATION_EXPIRED_MESSAGE_LABEL));
    String hint = escapeHtmlText(getResourceBundleLabel(pageLocale, INVITATION_EXPIRED_HINT_LABEL));
    String linkLabel = escapeHtmlText(getResourceBundleLabel(pageLocale, INVITATION_EXPIRED_LINK_LABEL));
    String link = null;
    if (StringUtils.isNotBlank(eventUrl)) {
      link = "<a href=\"" + escapeHtmlText(eventUrl) + "\" style=\"color:#476a9c;\">" + linkLabel + "</a>";
    }
    return buildStandaloneAnswerPage(pageLocale, INVITATION_EXPIRED_TITLE_LABEL, message, hint, link);
  }

  /**
   * The one page shell every standalone invitation outcome is rendered in.
   *
   * <p>
   * Written once so the confirmation and the expiry read as the same page to
   * the same person: they are two endings of one journey, reached from the same
   * button, and a reader who sees both should not be able to tell that two
   * pieces of code drew them.
   *
   * @param pageLocale {@link Locale} to render in, already resolved to a non
   *          null value by the caller
   * @param titleLabelKey resource bundle key of the browser title
   * @param headline the prominent sentence, <b>already HTML escaped</b> by the
   *          caller, since only the caller knows whether it was built by
   *          formatting a message
   * @param hint the secondary sentence, already HTML escaped
   * @param linkHtml a ready made anchor element, or null for a page with no
   *          link; the only argument allowed to carry markup
   * @return the complete HTML document
   */
  private static String buildStandaloneAnswerPage(Locale pageLocale,
                                                  String titleLabelKey,
                                                  String headline,
                                                  String hint,
                                                  String linkHtml) {
    String title = escapeHtmlText(getResourceBundleLabel(pageLocale, titleLabelKey));
    return "<!DOCTYPE html><html lang=\"" + escapeHtmlText(pageLocale.getLanguage()) + "\">"
        + "<head><meta charset=\"utf-8\"/><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>"
        + "<title>" + title + "</title></head>"
        + "<body style=\"margin:0;padding:40px 20px;background-color:#f5f5f5;"
        + "font-family:HelveticaNeue,Helvetica,Arial,sans-serif;color:#333333;text-align:center;\">"
        + "<p style=\"margin:0 0 12px;font-size:18px;font-weight:bold;\">" + headline + "</p>"
        + "<p style=\"margin:0;font-size:13px;color:#999999;\">" + hint + "</p>"
        + (linkHtml == null ? "" : "<p style=\"margin:16px 0 0;font-size:13px;\">" + linkHtml + "</p>")
        + "</body></html>";
  }

  /**
   * The instant past which a tokenised invitation link for this event stops
   * being honoured.
   *
   * <p>
   * <b>The bound is the meeting itself.</b> A link exists to answer an
   * invitation, and once the meeting is over there is no answer left to give,
   * so nothing legitimate is lost by refusing it - while a link that outlives
   * its meeting stays a usable "answer as this person" credential for anyone
   * the mail was ever forwarded to (EXO-89752).
   *
   * <p>
   * <b>Which end.</b> For a recurring event {@link Event#getEnd()} is the end of
   * the <i>first occurrence</i>, not of the series - the two are stored in
   * different rows and swapped apart in
   * {@link EntityMapper#fromEntity(org.exoplatform.agenda.entity.EventEntity)} -
   * so bounding a series by it would kill the link after its first meeting,
   * while an answer legitimately applies to every occurrence still to come. The
   * series end, {@link EventRecurrence#getOverallEnd()}, is used instead.
   *
   * <p>
   * <b>A series that never ends is already answered, and not here.</b>
   * {@link EntityMapper} stores <code>overallStart.plusYears(10)</code> as the
   * end of an endless recurrence, and reads it back into
   * <code>getOverallEnd()</code>. That is a persisted property of the event
   * rather than a horizon invented in this method, so an endless standup gets
   * ten years of answerable link and this code gains no second opinion about
   * what "no end" means.
   *
   * <p>
   * <b>Why there is a grace period at all.</b> Expiring at the exact end would
   * kill the link in the hand of somebody answering during the meeting's last
   * minute, and would kill it outright for an invitation whose meeting was
   * lengthened after the mail went out. A day covers both, plus any clock skew
   * between the node that minted the token and the node that reads it, and is
   * short enough that a leaked link is not a lasting credential.
   *
   * <p>
   * <b>It is a pure function of the event, and must stay one.</b> The same value
   * has to come out on every render, because the calendar copy writes these
   * links into its DESCRIPTION and the mirror rewrites any copy whose
   * description changed (EXO-89753, EXO-89716). Deriving the bound from "now" -
   * a sliding window from the moment of minting - would make every sweep mint a
   * different token and put every copy into permanent churn. Nothing in this
   * method may read the clock.
   *
   * @param event the {@link Event} the invitation answers, null tolerated
   * @return the expiry as a number of seconds since the epoch, or 0 when the
   *         event carries no date to bound it by - which the caller must treat
   *         as "cannot be answered" rather than as "never expires"
   */
  public static long invitationTokenExpiry(Event event) {
    if (event == null) {
      return 0;
    }
    EventRecurrence recurrence = event.getRecurrence();
    ZonedDateTime reach = recurrence == null ? event.getEnd() : recurrence.getOverallEnd();
    if (reach == null) {
      // A non recurring event with no end, or a recurrence whose overall end
      // was never computed. Fall back to the start rather than to no bound at
      // all: an event is answerable, at the latest, around the time it happens.
      reach = event.getStart();
    }
    if (reach == null) {
      return 0;
    }
    if (event.isAllDay()) {
      // An all day event's end is stored at the start of a day, so honouring it
      // literally would retire the link before the day it belongs to is over.
      // The same widening AgendaDateUtils and getOccurrences already apply.
      ZoneId zoneId = event.getTimeZoneId() == null ? ZoneOffset.UTC : event.getTimeZoneId();
      reach = reach.withZoneSameInstant(zoneId).toLocalDate().atStartOfDay(zoneId).plusDays(1).minusSeconds(1);
    }
    return reach.plusHours(INVITATION_TOKEN_GRACE_HOURS).toEpochSecond();
  }

  /**
   * Gives the resource bundle key holding the human readable label of an
   * invitation answer.
   *
   * @param response the {@link EventAttendeeResponse} to label
   * @return the key of the label inside the <code>locale.portlet.Agenda</code>
   *         resource bundle
   */
  private static String getResponseLabelKey(EventAttendeeResponse response) {
    if (response == EventAttendeeResponse.ACCEPTED) {
      return "agenda.accepted";
    } else if (response == EventAttendeeResponse.DECLINED) {
      return "agenda.declined";
    } else if (response == EventAttendeeResponse.WAITING) {
      return "agenda.waiting";
    } else {
      return "agenda.tentative";
    }
  }

  /**
   * Gets platform language of user. In case of any errors return null.
   *
   * @param userId user Id
   * @return the platform language
   */
  public static String getUserLanguage(String userId) {
    LocaleContextInfo localeCtx = LocaleContextInfoUtils.buildLocaleContextInfo(userId);
    LocalePolicy localePolicy = ExoContainerContext.getCurrentContainer().getComponentInstanceOfType(LocalePolicy.class);
    String lang = Locale.getDefault().getLanguage();
    if(localePolicy != null) {
      Locale locale = localePolicy.determineLocale(localeCtx);
      lang = locale.toString();
    }
    return lang;
  }

  public static boolean isExternal(String userId) {
    IdentityManager identityManager = CommonsUtils.getService(IdentityManager.class);
    org.exoplatform.social.core.identity.model.Identity userIdentity =  identityManager.getOrCreateIdentity(
            OrganizationIdentityProvider.NAME, userId);
    return userIdentity.getProfile() != null && userIdentity.getProfile().getProperty(Profile.EXTERNAL) != null && userIdentity.getProfile().getProperty(Profile.EXTERNAL).equals("true");
  }

  /**
   * The iCalendar identifier of an event, stable across every mail that
   * describes it and identical for every recipient.
   *
   * <p>
   * A random identifier was minted on each call, so no calendar client could
   * tell that two mails were about the same meeting: an update added a second
   * entry beside the first instead of replacing it, a cancellation matched
   * nothing to cancel, and two attendees held the same meeting under
   * different identifiers. RFC 5545 gives UID exactly this job — naming the
   * event itself — so it is derived from the event rather than invented.
   *
   * <p>
   * The deployment's domain is part of it because the event id alone is only
   * unique within one platform, and two of them would otherwise mint the same
   * identifier for their own event 42 — which the recipient of both would see
   * as one meeting.
   *
   * <p>
   * Note this is deliberately NOT the identifier a user's CalDAV copy carries:
   * that one is per user (each copy is their own object on their own account),
   * while an invitation names the meeting and must read the same to everyone.
   *
   * @param eventId technical identifier of the event, blank when the caller
   *          has none
   * @return the UID to write, falling back to a random one when the event
   *         cannot be named
   */
  private static String icsUid(String eventId) {
    if (StringUtils.isBlank(eventId)) {
      // Nothing to be stable about. A random identifier is still a valid one,
      // and better than an identifier shared by every unnamed event.
      return new RandomUidGenerator().generateUid().getValue();
    }
    return "agenda-event-" + eventId + "@" + icsUidHost();
  }

  /**
   * The host this deployment writes into the UID of its own events
   * ({@code agenda-event-<id>@<host>}): the configured domain without scheme,
   * port or path, {@code exo} when none is configured. One derivation, read by
   * whoever must recognise one of this deployment's own events from its UID.
   *
   * @return the host
   */
  public static String icsUidHost() {
    String domain = CommonsUtils.getCurrentDomain();
    return StringUtils.isBlank(domain) ? "exo" : domain.replaceFirst("^https?://", "").replaceAll("[/:].*$", "");
  }

  /**
   * Builds the iCalendar document eXo attaches to the mail that announces an
   * event.
   *
   * <p>
   * The document is a <code>PUBLISH</code> one, not a <code>REQUEST</code>:
   * answering an invitation is handled by the tokenised links carried in the
   * mail body, not by iMIP. {@link Method#PUBLISH} is written into the body so
   * it says the same thing as the <code>method=PUBLISH</code> parameter the
   * MIME part already declares, as RFC 6047 asks.
   *
   * @param eventId identifier of the event, used to derive a UID that is stable
   *          across every mail describing this meeting (EXO-89680)
   * @param ownerId identifier of the identity owning the event's calendar,
   *          used to name the space the invitation comes from
   * @param eventSummary event title, written as <code>SUMMARY</code>
   * @param eventDescription event description, HTML as the editor stored it
   * @param startDateRFC3339 event start, RFC 3339
   * @param endDateRFC3339 event end, RFC 3339
   * @param eventConference conference URL, blank when the event has none
   * @param eventModifierId identifier of the identity to write as
   *          <code>ORGANIZER</code>
   * @param eventCreatorFullName display name of whoever sent the invitation
   * @param location event location, blank when the event has none
   * @param eventUrl link back to the event in eXo, written as
   *          <code>URL</code> and named in the description. <b>Blank for a
   *          recipient with no eXo account</b>: the link resolves to a login
   *          screen for a guest, so the caller — which is the only party that
   *          knows who the mail is going to — leaves it out for one
   *          (EXO-89751)
   * @param availability whether the event takes the recipient's time, written
   *          as <code>TRANSP</code>. {@code FREE} is transparent, everything
   *          else — including {@code DEFAULT} and a null — is opaque, the same
   *          reading {@code CalendarFeedIcsWriter} and the CalDAV writer use.
   *          It must be written rather than left out: RFC 5545 §3.8.2.7 makes
   *          an absent <code>TRANSP</code> default to <code>OPAQUE</code>, so
   *          saying nothing is saying "busy" (EXO-90327)
   * @param userLocale locale of the recipient, the one the labels are read in
   * @param timeZone time zone the dates are written in. One the calendar
   *          library cannot write, as {@link ZoneOffset#UTC}, an offset or a
   *          zone newer than its table, gives a document in UTC, at the same
   *          moment
   * @return the iCalendar document, UTF-8 encoded
   */
  public static byte[] generateIcsFile(String eventId,
                                       String ownerId,                                       String eventSummary,
                                       String eventDescription,
                                       String startDateRFC3339,
                                       String endDateRFC3339,
                                       String eventConference,
                                       String eventModifierId,
                                       String eventCreatorFullName,
                                       String location,
                                       String eventUrl,
                                       EventAvailability availability,
                                       Locale userLocale,
                                       ZoneId timeZone) {
    IdentityManager identityManager = ExoContainerContext.getService(IdentityManager.class);
    BrandingService brandingService = ExoContainerContext.getService(BrandingService.class);
    SpaceService spaceService = ExoContainerContext.getService(SpaceService.class);

    Identity identity = identityManager.getIdentity(ownerId);
    Space space = identity!=null ? spaceService.getSpaceByPrettyName(identity.getRemoteId()) : null;
    String spaceName = space == null ? null : space.getDisplayName();

    Uid uid = new Uid(icsUid(eventId));
    ZonedDateTime startDate = ZonedDateTime.parse(startDateRFC3339).withZoneSameInstant(timeZone);
    ZonedDateTime endDate = ZonedDateTime.parse(endDateRFC3339).withZoneSameInstant(timeZone);
    net.fortuna.ical4j.model.TimeZone ical4jTimezone = getICalTimeZone(timeZone);
    if (!isCalendarTimeZone(timeZone)) {
      // A zone added to Java after the library's table comes back empty, and a
      // document that carries an empty zone is refused
      ical4jTimezone = getICalTimeZone(ZoneId.of("UTC"));
    }
    DateTime startDateTime = new DateTime(Date.from(startDate.toInstant()), ical4jTimezone);
    DateTime endDateTime = new DateTime(Date.from(endDate.toInstant()), ical4jTimezone);
    VEvent vEvent = new VEvent(startDateTime, endDateTime, eventSummary);
    vEvent.getProperties().add(uid);
    vEvent.getProperties().add(availability == EventAvailability.FREE ? Transp.TRANSPARENT : Transp.OPAQUE);
    /* Create calendar */
    net.fortuna.ical4j.model.Calendar calendar = new net.fortuna.ical4j.model.Calendar();
    // ProdId writes the property name itself: the argument is the value alone,
    // otherwise the wire carries PRODID:PRODID:-//...
    calendar.getProperties().add(new ProdId("-//" + brandingService.getSiteName() + "//" + brandingService.getCompanyName() + "//EN"));
    calendar.getProperties().add(Version.VERSION_2_0);
    calendar.getProperties().add(CalScale.GREGORIAN);
    calendar.getProperties().add(Method.PUBLISH);
    // Explicitly add VTIMEZONE component
    calendar.getComponents().add(ical4jTimezone.getVTimeZone());

    Identity eventOrganizerIdentity = identityManager.getIdentity(eventModifierId);
    if (eventOrganizerIdentity != null) {
      String organizerEmail = eventOrganizerIdentity.getProfile() == null ? null
                                                                         : eventOrganizerIdentity.getProfile().getEmail();
      if (StringUtils.isNotBlank(organizerEmail)) {
        Organizer organizer = new Organizer(EventIcsBuilder.calendarUserAddress(organizerEmail));
        organizer.getParameters().add(new Cn(eventOrganizerIdentity.getProfile().getFullName()));
        vEvent.getProperties().add(organizer);
      }
    }
    if(StringUtils.isNotBlank(location)) {
      vEvent.getProperties().add(new Location(location));
    }
    // URL is "where this event lives" (RFC 5545 §3.8.4.6), so it names the
    // event in eXo. It used to be set from the conference link, which is a
    // different thing entirely and already has its own property — and which
    // left the event's own address out of the document altogether (EXO-89751).
    if (StringUtils.isNotBlank(eventUrl)) {
      try {
        vEvent.getProperties().add(new Url(new URI(eventUrl)));
      } catch (URISyntaxException use) {
        // A link that cannot be parsed is not written; the document is still
        // a valid one without it.
        LOG.debug("Event link {} is not a usable URI; the mailed document carries no URL", eventUrl, use);
      }
    }
    // DESCRIPTION is plain text by definition; the HTML flavour belongs to
    // X-ALT-DESC alone. Both come from EventIcsBuilder, which is also what the
    // CalDAV copy writes, so the two channels attribute the meeting to its
    // space in the very same words (EXO-89732).
    // No answer links in this document, deliberately (EXO-89753). They belong
    // to the calendar copy, whose client may offer no RSVP control of its own;
    // a mail already carries its Accept and Decline buttons in the body. And
    // this method serves the ICS download endpoint as well as the mail, so it
    // has no single recipient a per-person token could be minted for - writing
    // one here would risk handing one attendee the ability to answer as
    // another.
    vEvent.getProperties().add(new Description(EventIcsBuilder.description(userLocale,
                                                                          eventCreatorFullName,
                                                                          spaceName,
                                                                          eventConference,
                                                                          eventUrl,
                                                                          null,
                                                                          eventDescription)));
    String htmlContent = EventIcsBuilder.htmlDescription(userLocale,
                                                         eventCreatorFullName,
                                                         spaceName,
                                                         eventConference,
                                                         eventUrl,
                                                         eventDescription);
    ParameterList parameters = new ParameterList();
    parameters.add(new net.fortuna.ical4j.model.parameter.XParameter("FMTTYPE", "text/html"));
    XProperty xProperty = new XProperty("X-ALT-DESC", parameters, htmlContent);
    vEvent.getProperties().add(xProperty);

    /* Add event to calendar */
    calendar.getComponents().add(vEvent);
    CalendarOutputter outputter = new CalendarOutputter();
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    try {
      outputter.output(calendar, output);
      return output.toByteArray();
    } catch (IOException e) {
      throw new IllegalStateException("Unable to convert event '" + eventSummary + "' to iCal format", e);
    }
  }

  /**
   * Replaces every non-ASCII character by its HTML numeric entity, so an
   * emoji survives a mail body that is not read as UTF-8.
   *
   * @param text text to escape
   * @return the text with every codepoint above 127 written as an entity
   */
  public static String escapeEmoticons(String text) {
    return text.codePoints()
            .mapToObj(codePoint -> codePoint > 127 ? "&#x" + Integer.toHexString(codePoint) + ";"
                    : new String(Character.toChars(codePoint)))
            .collect(Collectors.joining());
  }

  /**
   * Renders an event for the access its reader has (EXO-90357): the access is
   * stamped on the event, and a {@link EventVisibility#PRIVATE} event read
   * through a <b>view</b> share alone becomes busy time — summary, description, location
   * and parameters cleared, marked {@code masked} so that every render path
   * leaves out what it would otherwise read again by identifier (attendees,
   * conferences, reminders, date options). Everything else is returned as it
   * is. The one helper every read path goes through, the service for the
   * event it reads and the REST builder for the series it renders from an
   * occurrence.
   *
   * @param event the event, a copy of the cached one; may be null
   * @param access how the reader may read it; null leaves the event as it is
   * @return the same event, masked when it must be
   */
  public static Event maskForAccess(Event event, EventAccess access) {
    if (event == null || access == null) {
      return event;
    }
    event.setAccess(access);
    if (access != EventAccess.SHARED || event.getVisibility() != EventVisibility.PRIVATE) {
      return event;
    }
    event.setSummary(null);
    event.setDescription(null);
    event.setLocation(null);
    event.setParameters(null);
    event.setMasked(true);
    return event;
  }

}
