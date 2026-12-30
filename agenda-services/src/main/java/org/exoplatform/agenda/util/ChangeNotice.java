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
package org.exoplatform.agenda.util;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import org.exoplatform.agenda.constant.EventRecurrenceFrequency;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventRecurrence;

/**
 * Whether the people invited to an event are told of what the assistant does to
 * it. It is public so that whatever announces such a message before it is sent
 * reads the rule the tool applies (EXO-98649).
 */
public final class ChangeNotice {

  /** Length of a day written alone, « 2027-03-01 ». */
  private static final int       DAY_LENGTH  = 10;

  /** How far a repetition is looked at, in years. */
  private static final int       MAX_YEARS   = 1000;

  private static final LocalTime LAST_MINUTE = LocalTime.of(23, 59);

  private ChangeNotice() {
  }

  /** Reads the dates a series stores on their own. */
  @FunctionalInterface
  public interface StoredDates {

    /**
     * @return the dates, cancelled ones included
     * @throws IllegalAccessException when the user can't read the series
     */
    List<Event> read() throws IllegalAccessException;

  }

  /**
   * Whether the people invited to an event are told of a change of its fields.
   * They are when it changes when or where the event takes place, unless the
   * event is over before and after it, or nobody else is invited.
   *
   * @param stored the event as stored, its dates in UTC
   * @param attendees its attendees, spaces and guests included
   * @param modifierId identity of the person who changes it
   * @param location new place, null when not given
   * @param start new start, null when not given
   * @param end new end, null when not given
   * @param recurrence new repetition, null when not given
   * @param storedDates reads the dates a series stores on their own; called for
   *          a series whose rule is over only
   * @return true when they are told
   * @throws IllegalAccessException when its stored dates can't be read
   * @throws java.time.DateTimeException when a date given can't be read
   */
  public static boolean isChangeTold(Event stored, // NOSONAR the fields of one change
                                     List<EventAttendee> attendees,
                                     long modifierId,
                                     String location,
                                     String start,
                                     String end,
                                     EventRecurrence recurrence,
                                     StoredDates storedDates) throws IllegalAccessException {
    // A stored date of a series doesn't repeat: the service drops a repetition
    // given for it
    EventRecurrence saved = stored.getOccurrence() == null ? recurrence : null;
    if (!isAnyoneElseInvited(attendees, modifierId) || !isTimeOrPlaceChanged(stored, location, start, end, saved)) {
      return false;
    }
    ZonedDateTime newStart = start == null ? stored.getStart() : toEventDate(start, stored.isAllDay(), false);
    ZonedDateTime newEnd = end == null ? stored.getEnd() : toEventDate(end, stored.isAllDay(), true);
    // A blank date is the service's to refuse
    return newStart == null || newEnd == null || !isOverBeforeAndAfter(stored, newStart, newEnd, saved, storedDates);
  }

  /**
   * Whether the people invited to one date of a series are told that it is
   * cancelled: not when it already is, nor when it is over.
   *
   * @param date the date, before it is cancelled
   * @param attendees its attendees, spaces and guests included
   * @param modifierId identity of the person who cancels it
   * @return true when they are told
   */
  public static boolean isCancellationTold(Event date, List<EventAttendee> attendees, long modifierId) {
    return isToCome(date) && isAnyoneElseInvited(attendees, modifierId);
  }

  /**
   * Whether somebody would read a message about the event besides the person
   * who changes it.
   *
   * @param attendees attendees of the event, spaces and guests included
   * @param userIdentityId identity of the person who changes the event
   * @return true when anyone else is invited
   */
  public static boolean isAnyoneElseInvited(List<EventAttendee> attendees, long userIdentityId) {
    return attendees.stream().anyMatch(attendee -> attendee.getIdentityId() != userIdentityId);
  }

  /**
   * @param stored the date as stored
   * @param given the date given, null when not given
   * @param allDay whether only the day counts
   * @return true when the date given is another one; a blank one, which the
   *         service refuses, isn't
   */
  public static boolean isDateChanged(ZonedDateTime stored, String given, boolean allDay) {
    if (StringUtils.isBlank(given)) {
      return false;
    }
    return allDay ? !toAllDayDate(given).equals(stored.toLocalDate())
                  : !toEventDate(given, false, false).toInstant().equals(stored.toInstant());
  }

  /**
   * Reads the day given for an all-day event. The tools return its bounds,
   * stored as the first and the last minute of a UTC day, in the user's own
   * offset, which may write another day: given back, they are read in UTC. Any
   * other time, such as the user's own midnight, names the day it is written
   * with.
   *
   * @param given a day, or a date and time
   * @return the day it names
   */
  private static LocalDate toAllDayDate(String given) {
    if (given.length() <= DAY_LENGTH) {
      return LocalDate.parse(given);
    }
    ZonedDateTime moment = AgendaDateUtils.parseRFC3339ToZonedDateTime(given, ZoneOffset.UTC);
    LocalTime time = moment.toLocalTime().truncatedTo(ChronoUnit.MINUTES);
    boolean storedBound = time.equals(LocalTime.MIDNIGHT) || time.equals(LAST_MINUTE);
    return storedBound ? moment.toLocalDate() : LocalDate.parse(given.substring(0, DAY_LENGTH));
  }

  /**
   * Reads a start or an end given for an event as the service stores it.
   *
   * @param given the date given
   * @param allDay whether the event lasts whole days
   * @param end whether it is its end, the last second of its day when all-day
   * @return the date, null when blank
   */
  public static ZonedDateTime toEventDate(String given, boolean allDay, boolean end) {
    if (StringUtils.isBlank(given) || !allDay) {
      return AgendaDateUtils.parseRFC3339ToZonedDateTime(given, ZoneOffset.UTC);
    }
    ZonedDateTime day = toAllDayDate(given).atStartOfDay(ZoneOffset.UTC);
    return end ? day.plusDays(1).minusSeconds(1) : day;
  }

  /**
   * Whether a change concerns when or where the event takes place, the only
   * changes the invited people are told of. A value given again as it is
   * stored changes nothing.
   *
   * @param stored the event as stored
   * @param location new place, null when not given
   * @param start new start, null when not given
   * @param end new end, null when not given
   * @param recurrence new repetition, null when not given
   * @return true when the time, the repetition or the place differs
   */
  private static boolean isTimeOrPlaceChanged(Event stored, String location, String start, String end, EventRecurrence recurrence) {
    return (location != null && !StringUtils.equals(location, StringUtils.defaultString(stored.getLocation())))
        || isDateChanged(stored.getStart(), start, stored.isAllDay())
        || isDateChanged(stored.getEnd(), end, stored.isAllDay())
        || (recurrence != null && !isSameRecurrence(stored, recurrence));
  }

  /**
   * Whether an event is over both as stored and as changed, in which case
   * nobody is told of the change. A series is over after its last date, one
   * stored on its own and postponed included; one without an end is stored as
   * ending ten years after its start.
   *
   * @param stored the event as stored
   * @param newStart its start once changed
   * @param newEnd its end once changed
   * @param recurrence new repetition, null when not given
   * @param storedDates reads the dates a series stores on their own
   * @return true when the event is over before and after the change
   * @throws IllegalAccessException when its stored dates can't be read
   */
  private static boolean isOverBeforeAndAfter(Event stored,
                                              ZonedDateTime newStart,
                                              ZonedDateTime newEnd,
                                              EventRecurrence recurrence,
                                              StoredDates storedDates) throws IllegalAccessException {
    EventRecurrence storedRecurrence = stored.getRecurrence();
    boolean sameRule = recurrence == null || isSameRecurrence(stored, recurrence);
    if (storedRecurrence == null) {
      return isPast(stored.getEnd())
          && (sameRule ? isPast(newEnd) : !hasDateToCome(stored, newStart, newEnd, recurrence));
    }
    // The end stored for a count of hours or less can be too early: its first date's on
    // a series saved before EXO-98660, and still when the repetition has a filter
    boolean unknownEnd = storedRecurrence.getCount() > 0 && Utils.hasSeveralDatesADay(storedRecurrence);
    ZonedDateTime lastEnd = storedRecurrence.getOverallEnd();
    boolean overBefore = unknownEnd ? !hasDateToCome(stored, stored.getStart(), stored.getEnd(), storedRecurrence) : isPast(lastEnd);
    if (!overBefore || storedDates.read().stream().anyMatch(ChangeNotice::isToCome)) {
      return false;
    }
    boolean sameStart = newStart.toInstant().equals(stored.getStart().toInstant());
    boolean endless = storedRecurrence.getUntil() == null && storedRecurrence.getCount() <= 0;
    if (sameRule && (sameStart || endless) && !unknownEnd) {
      return isPast(lastEnd.plus(Duration.between(stored.getEnd(), newEnd)));
    }
    // Another first date can leave room for one more before the last day of the
    // series. The rule looked at is the one the save writes
    EventRecurrence saved = recurrence;
    if (sameRule) {
      EventRecurrence moved = Utils.getRecurrenceMovedTo(stored, newStart);
      saved = moved == null ? storedRecurrence : moved;
    }
    return !hasDateToCome(stored, newStart, newEnd, saved);
  }

  /**
   * @param date a date a series stores on its own
   * @return true when it takes place and isn't over
   */
  private static boolean isToCome(Event date) {
    return date.getStatus() != EventStatus.CANCELLED && !isPast(date.getEnd());
  }

  /**
   * Whether an event has a date that isn't over, given a repetition.
   *
   * @param stored the event as stored
   * @param start its start
   * @param end its end
   * @param recurrence its repetition
   * @return true when one of its dates ends later than now, or when it has no
   *         last date
   */
  private static boolean hasDateToCome(Event stored, ZonedDateTime start, ZonedDateTime end, EventRecurrence recurrence) {
    // An end before the start is the service's to refuse
    if (end.isBefore(start) || !isPast(end) || (recurrence.getUntil() == null && recurrence.getCount() <= 0)) {
      return true;
    }
    Event changed = stored.clone();
    changed.setStart(start);
    changed.setEnd(end);
    EventRecurrence rule = recurrence.clone();
    rule.setOverallEnd(null);
    changed.setRecurrence(rule);
    if (changed.getTimeZoneId() == null) {
      changed.setTimeZoneId(ZoneOffset.UTC);
    }
    // From early enough to find a date begun before today and not over yet
    LocalDate from = LocalDate.now(ZoneOffset.UTC).minusDays(Duration.between(start, end).toDays() + 2);
    // The next five years first, then as far as the repetition can go: only a
    // rare one has no date before
    return hasDateToCome(changed, from, null) || hasDateToCome(changed, from, getHorizon(start, recurrence));
  }

  /**
   * @param series an event with its repetition
   * @param from the first day to look at
   * @param to the last one, null for five years later
   * @return true when one of its dates there isn't over
   */
  private static boolean hasDateToCome(Event series, LocalDate from, LocalDate to) {
    return Utils.getOccurrences(series, from, to, 0).stream().anyMatch(date -> !isPast(date.getEnd()));
  }

  /**
   * @param start the start of a series
   * @param recurrence its repetition, which ends
   * @return a day no date of it comes after: its last day, or for a number of
   *         dates eight times their years, since a 29 February is skipped for up
   *         to eight years
   */
  private static LocalDate getHorizon(ZonedDateTime start, EventRecurrence recurrence) {
    if (recurrence.getCount() <= 0) {
      return recurrence.getUntil();
    }
    long years = 8L * recurrence.getCount() * Math.max(1, recurrence.getInterval());
    return start.toLocalDate().plusYears(Math.min(years, MAX_YEARS));
  }

  /**
   * @param end when an event ends, null when it never does
   * @return true when it is over
   */
  private static boolean isPast(ZonedDateTime end) {
    return end != null && end.isBefore(ZonedDateTime.now(ZoneOffset.UTC));
  }

  /**
   * Compares the stored repetition with the one the tool builds: the stored one
   * completed, or a new one, which gives no day of the week, of the month or
   * the like. The event then repeats on its start's own day. The page stores
   * that day, which is the same repetition; any other stored day is lost, and
   * the dates change.
   *
   * @param event the event as stored
   * @param given the repetition given
   * @return true when both give the same dates for the stored start
   */
  private static boolean isSameRecurrence(Event event, EventRecurrence given) {
    EventRecurrence stored = event.getRecurrence();
    if (stored == null) {
      return false;
    }
    ZonedDateTime start = event.isAllDay() || event.getTimeZoneId() == null ? event.getStart()
                                                                          : event.getStart().withZoneSameInstant(event.getTimeZoneId());
    boolean weekly = stored.getFrequency() == EventRecurrenceFrequency.WEEKLY;
    boolean yearly = stored.getFrequency() == EventRecurrenceFrequency.YEARLY;
    boolean monthly = stored.getFrequency() == EventRecurrenceFrequency.MONTHLY;
    return stored.getFrequency() == given.getFrequency()
        && Math.max(1, stored.getInterval()) == Math.max(1, given.getInterval())
        && stored.getCount() == given.getCount()
        && Objects.equals(stored.getUntil(), given.getUntil())
        && isSameDays(stored.getByDay(), given.getByDay(), weekly ? start.getDayOfWeek().name().substring(0, 2) : null)
        && isSameDays(stored.getByMonthDay(), given.getByMonthDay(), monthly || yearly ? String.valueOf(start.getDayOfMonth()) : null)
        && isSameDays(stored.getByMonth(), given.getByMonth(), yearly ? String.valueOf(start.getMonthValue()) : null)
        && isSameDays(stored.getByYearDay(), given.getByYearDay(), null)
        && isSameDays(stored.getByWeekNo(), given.getByWeekNo(), null)
        && isSameDays(stored.getBySetPos(), given.getBySetPos(), null)
        && isSameDays(stored.getByHour(), given.getByHour(), null)
        && isSameDays(stored.getByMinute(), given.getByMinute(), null)
        && isSameDays(stored.getBySecond(), given.getBySecond(), null);
  }

  /**
   * @param stored values of the stored repetition
   * @param given the same values of the one given
   * @param own the value the start gives, null for none
   * @return true when they are the same, or when none is given and nothing but
   *         the start's own value is stored
   */
  private static boolean isSameDays(List<String> stored, List<String> given, String own) {
    return CollectionUtils.isEmpty(given) ? isNoneOrOnly(stored, own) : given.equals(stored);
  }

  /**
   * @param values stored values of a repetition
   * @param only the value the start gives, null for none
   * @return true when nothing is stored, or that value alone
   */
  private static boolean isNoneOrOnly(List<String> values, String only) {
    return CollectionUtils.isEmpty(values) || (values.size() == 1 && values.get(0).equalsIgnoreCase(only));
  }

}
