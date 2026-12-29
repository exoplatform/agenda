/*
 * Copyright (C) 2026 eXo Platform SAS.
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
package org.exoplatform.agenda.service;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiPredicate;
import java.util.stream.Stream;

import org.exoplatform.agenda.constant.EventRecurrenceFrequency;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.agenda.util.Utils;

/**
 * The dates a series gives around its stored dates, for the save of the series:
 * each day is computed once, however many stored dates it holds, neighbouring
 * days together. A counted series is walked from its first date, so it is
 * computed in one walk over the span of its stored dates.
 */
class SeriesGivenDates {

  /** The most days one computation covers */
  private static final int                                MAX_DAYS          = 92;

  /** ical4j gives up after this many periods in a row that give no date */
  private static final int                                MAX_EMPTY_PERIODS = 1000;

  /** Whether a computed date and a stored date are the same occurrence */
  private final BiPredicate<ZonedDateTime, ZonedDateTime> sameDate;

  /** The computed dates, by their instant */
  private final NavigableMap<Long, ZonedDateTime>         dates             = new TreeMap<>();

  private final Set<LocalDate>                            computedDays      = new HashSet<>();

  /** The first day of the span computed for a counted series, null before */
  private LocalDate                                       spanStart;

  /** The last day of that span */
  private LocalDate                                       spanEnd;

  /** The rule, start and time zone the dates were computed for */
  private String                                          computedFor;

  private boolean                                         keepsEveryDate;

  SeriesGivenDates(BiPredicate<ZonedDateTime, ZonedDateTime> sameDate) {
    this.sameDate = sameDate;
  }

  /**
   * Computes the dates of a series around some of its stored dates, the days
   * held already excepted.
   *
   * @param series the series as it is being saved
   * @param storedDates stored dates of the series
   */
  void cover(Event series, List<Event> storedDates) {
    EventRecurrence recurrence = series.getRecurrence();
    String rule = recurrence == null ? null
                                     : Utils.getICalendarRecur(recurrence, series.getTimeZoneId()) + "|"
                                         + series.getStart().toEpochSecond() + "|" + series.isAllDay() + "|"
                                         + series.getTimeZoneId();
    if (rule == null || !rule.equals(computedFor)) {
      computedFor = rule;
      computedDays.clear();
      dates.clear();
      spanStart = null;
      spanEnd = null;
      keepsEveryDate = recurrence != null && walkMayStopBeforeADate(recurrence);
    }
    if (recurrence == null || keepsEveryDate) {
      return;
    }
    List<LocalDate> days = storedDates.stream()
                                      .map(Event::getOccurrence)
                                      .filter(occurrence -> occurrence != null && occurrence.getId() != null)
                                      .map(occurrence -> occurrence.getId().withZoneSameInstant(ZoneOffset.UTC).toLocalDate())
                                      .flatMap(day -> Stream.of(day.minusDays(1), day, day.plusDays(1)))
                                      .filter(day -> !computedDays.contains(day))
                                      .distinct()
                                      .sorted()
                                      .toList();
    if (recurrence.getCount() > 0) {
      coverSpan(series, days);
      return;
    }
    int maxDays = maxDays(recurrence);
    LocalDate first = null;
    LocalDate last = null;
    for (LocalDate day : days) {
      if (first != null && (!day.equals(last.plusDays(1)) || !day.isBefore(first.plusDays(maxDays)))) {
        compute(series, first, last);
        first = null;
      }
      if (first == null) {
        first = day;
      }
      last = day;
    }
    if (first != null) {
      compute(series, first, last);
    }
  }

  /**
   * Whether the recurrence of the series still produces the date of a stored
   * occurrence. Deleting a row is the consequence of answering no, so the match
   * is the <strong>same predicate</strong> that decides elsewhere whether a row
   * is recognised as the exception of a date — recognising a row and keeping it
   * must never give opposite answers.
   *
   * @param occurrenceId the date of the stored occurrence, one of those
   *          {@link #cover} was given
   * @return false when the computed dates hold none for that occurrence; always
   *         true for a rule by the minute or the second that filters its
   *         periods, whose dates aren't computed
   */
  boolean stillProduces(ZonedDateTime occurrenceId) {
    if (keepsEveryDate) {
      return true;
    }
    long instant = occurrenceId.toEpochSecond();
    // Neither a same day nor the tolerance reaches further than a day
    return dates.subMap(instant - 86400, true, instant + 86400, true)
                .values()
                .stream()
                .anyMatch(date -> sameDate.test(date, occurrenceId));
  }

  /**
   * Computes, in one walk, the span of the days asked and of those computed
   * already, when these don't hold them.
   */
  private void coverSpan(Event series, List<LocalDate> days) {
    if (days.isEmpty()
        || spanStart != null && !days.getFirst().isBefore(spanStart) && !days.getLast().isAfter(spanEnd)) {
      return;
    }
    spanStart = spanStart == null || days.getFirst().isBefore(spanStart) ? days.getFirst() : spanStart;
    spanEnd = spanEnd == null || days.getLast().isAfter(spanEnd) ? days.getLast() : spanEnd;
    add(series, spanStart, spanEnd);
  }

  private void compute(Event series, LocalDate first, LocalDate last) {
    add(series, first, last);
    first.datesUntil(last.plusDays(1)).forEach(computedDays::add);
  }

  private void add(Event series, LocalDate first, LocalDate last) {
    Utils.getOccurrenceIds(series, first, last).forEach(date -> dates.put(date.toEpochSecond(), date));
  }

  /**
   * The most days computed together, for a series without a count: fewer periods
   * than those the library gives up after, since its walk starts at these days.
   */
  private static int maxDays(EventRecurrence recurrence) {
    long periodSeconds = switch (recurrence.getFrequency()) {
    case SECONDLY -> 1;
    case MINUTELY -> 60;
    case HOURLY -> 3600;
    default -> 86400;
    };
    long days = (MAX_EMPTY_PERIODS - 1) * periodSeconds * Math.max(recurrence.getInterval(), 1) / 86400;
    return (int) Math.max(3, Math.min(MAX_DAYS, days));
  }

  /**
   * By the minute or the second, a filtered rule can leave more empty periods
   * than the library walks within a single day: a date it doesn't give can't be
   * told from one it didn't reach, and none is deleted.
   */
  private static boolean walkMayStopBeforeADate(EventRecurrence recurrence) {
    if (recurrence.getFrequency() != EventRecurrenceFrequency.MINUTELY
        && recurrence.getFrequency() != EventRecurrenceFrequency.SECONDLY) {
      return false;
    }
    return Stream.of(recurrence.getByMinute(),
                     recurrence.getByHour(),
                     recurrence.getByDay(),
                     recurrence.getByMonthDay(),
                     recurrence.getByYearDay(),
                     recurrence.getByMonth())
                 .anyMatch(values -> values != null && !values.isEmpty());
  }
}
