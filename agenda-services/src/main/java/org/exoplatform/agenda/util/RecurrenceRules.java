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
package org.exoplatform.agenda.util;

import java.text.ParseException;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.fortuna.ical4j.model.Period;
import net.fortuna.ical4j.model.Recur;

import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.exception.AgendaExceptionType;
import org.exoplatform.agenda.exception.UncomputableRecurrenceException;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

/**
 * Tells whether a recurrence can be saved, and reports the stored series a
 * read leaves out because their dates can't be computed.
 */
public final class RecurrenceRules {

  /** The most dates the save of a recurrence computes: up to its end, or over two months when it has none */
  public static final int        MAX_DATES       = 5000;

  /** The most periods of a rule walked to compute those dates */
  private static final long      MAX_PERIODS     = 20_000;

  /**
   * The most candidates built over those periods by a rule by the day or coarser
   * that drops some of them
   */
  private static final long      MAX_DROPPED     = 100_000;

  private static final Log       LOG             = ExoLogger.getLogger(RecurrenceRules.class);

  /** The series already reported as left out of a read: each is reported once */
  private static final Set<Long> REPORTED_SERIES = ConcurrentHashMap.newKeySet();

  private RecurrenceRules() {
  }

  /**
   * Refuses the recurrence of an event about to be saved: a missing frequency
   * or interval, a value out of its range, a week number in a rule that isn't
   * yearly, dates the calendar library can't compute, or too many dates.
   *
   * @param event the event, with its start, end, time zone and recurrence
   * @throws AgendaException when the recurrence is refused
   */
  public static void check(Event event) throws AgendaException {
    EventRecurrence recurrence = event.getRecurrence();
    checkMandatory(recurrence);
    checkComputable(event);
  }

  /**
   * Refuses a recurrence without a frequency or an interval.
   *
   * @param recurrence the recurrence, or null
   * @throws AgendaException when one of them is missing
   */
  public static void checkMandatory(EventRecurrence recurrence) throws AgendaException {
    if (recurrence == null) {
      return;
    }
    if (recurrence.getFrequency() == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_FREQUENCY_MANDATORY);
    }
    if (recurrence.getInterval() <= 0) {
      throw new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_INTERVAL_MANDATORY);
    }
  }

  /**
   * The same refusal for a save that computes the dates of a series whose stored
   * recurrence it doesn't rewrite. A count above {@link #MAX_DATES} is refused
   * before anything is computed. The other dates are counted as the save
   * computes them, up to the end of the series or over two months when it has
   * none, and no further than one past that maximum. The candidates one period
   * builds are bounded as for a subscribed calendar, more tightly by the day or
   * the week with positions, which keep a few of them. Before anything is
   * computed, the periods from the start to the end of what is computed are
   * bounded. So is their number times what each one builds, by the hour, the
   * minute or the second, and by the day or coarser when the rule drops some of
   * the candidates it builds: the count of dates doesn't bound those.
   *
   * @param event the series, with its new dates
   * @throws AgendaException when its dates can't be computed, or are too many
   */
  public static void checkComputable(Event event) throws AgendaException {
    EventRecurrence recurrence = event.getRecurrence();
    if (recurrence == null) {
      return;
    }
    if (recurrence.getCount() > MAX_DATES) {
      throw tooManyDates();
    }
    if (recurrence.getByDay() != null && recurrence.getByDay().stream().anyMatch(Objects::isNull)) {
      throw notComputable(null);
    }
    try {
      ZoneId zoneId = event.getTimeZoneId() == null ? ZoneId.of("UTC") : event.getTimeZoneId();
      Recur recur = Utils.getICalendarRecur(recurrence, zoneId);
      // The values are checked by the parser, not by the builder
      Recur parsed = new Recur(recur.toString());
      if (parsed.getFrequency() != Recur.Frequency.YEARLY && !parsed.getWeekNoList().isEmpty()) {
        throw notComputable(null);
      }
      double candidates = CalendarFeedParser.candidatesPerStep(parsed);
      if (candidates > maxCandidatesPerStep(parsed)) {
        // Fewer occurrences or an end date wouldn't make it computable
        throw notComputable(null);
      }
      ZonedDateTime start = event.getStart();
      ZonedDateTime end = event.getEnd();
      if (event.isAllDay()) {
        start = start.toLocalDate().atStartOfDay(zoneId);
        end = end.toLocalDate().atStartOfDay(zoneId).plusDays(1).minusSeconds(1);
      } else {
        start = start.withZoneSameInstant(zoneId);
        end = end.withZoneSameInstant(zoneId);
      }
      Period window = EntityMapper.writtenWindow(recurrence,
                                                 event.isAllDay(),
                                                 start,
                                                 end,
                                                 zoneId,
                                                 Utils.getICalTimeZone(zoneId));
      long periods = periodUnit(parsed.getFrequency()).between(start, window.getEnd().toInstant().atZone(zoneId))
          / Math.max(recurrence.getInterval(), 1);
      if (periods > MAX_PERIODS || exceedsBuilt(parsed, candidates, periods)) {
        throw tooManyDates();
      }
      int dates = EntityMapper.countWrittenDates(recurrence,
                                                 recur,
                                                 event.isAllDay(),
                                                 start,
                                                 end,
                                                 zoneId,
                                                 Utils.getICalTimeZone(zoneId),
                                                 MAX_DATES + 1);
      if (dates > MAX_DATES) {
        throw tooManyDates();
      }
    } catch (ParseException | IllegalArgumentException | IndexOutOfBoundsException | ArithmeticException | DateTimeException e) {
      throw notComputable(e);
    }
  }

  /**
   * By the day or the week, positions keep a few of the candidates each period
   * builds: fewer candidates a period are allowed, so that {@link #MAX_DATES}
   * periods build no more than 500,000 of them.
   */
  private static long maxCandidatesPerStep(Recur rule) {
    boolean dayOrWeek = rule.getFrequency() == Recur.Frequency.DAILY || rule.getFrequency() == Recur.Frequency.WEEKLY;
    return dayOrWeek && !rule.getSetPosList().isEmpty() ? CalendarFeedParser.MAX_RULE_WORK / MAX_DATES
                                                        : CalendarFeedParser.MAX_CANDIDATES_PER_STEP;
  }

  private static ChronoUnit periodUnit(Recur.Frequency frequency) {
    return switch (frequency) {
    case SECONDLY -> ChronoUnit.SECONDS;
    case MINUTELY -> ChronoUnit.MINUTES;
    case HOURLY -> ChronoUnit.HOURS;
    case DAILY -> ChronoUnit.DAYS;
    case WEEKLY -> ChronoUnit.WEEKS;
    case MONTHLY -> ChronoUnit.MONTHS;
    case YEARLY -> ChronoUnit.YEARS;
    };
  }

  /**
   * Whether the periods of a rule build too much: by the hour or finer, more
   * than 500,000 dates; by the day or coarser, more than 100,000 candidates
   * when it drops some of them, with positions, on its dates or on its week
   * days, or with week days next to month or year days.
   */
  private static boolean exceedsBuilt(Recur rule, double candidates, long periods) {
    return switch (rule.getFrequency()) {
    case SECONDLY, MINUTELY, HOURLY -> periods * datesPerPeriod(rule) > CalendarFeedParser.MAX_RULE_WORK;
    default -> dropsCandidates(rule) && periods * candidates > MAX_DROPPED;
    };
  }

  private static boolean dropsCandidates(Recur rule) {
    boolean weekDaysFilter = !rule.getDayList().isEmpty()
        && (!rule.getMonthDayList().isEmpty() || !rule.getYearDayList().isEmpty());
    // The library builds every week day listed in a period, and keeps one with
    // a position only where it falls, or not at all
    boolean weekDaysPosition = rule.getDayList().stream().anyMatch(day -> day.getOffset() != 0);
    return weekDaysFilter || weekDaysPosition || !rule.getSetPosList().isEmpty();
  }

  /**
   * The dates one period of a rule by the hour or finer builds at most: from
   * the minutes of an hour, the seconds of an hour or a minute, the week days
   * and the positions. Its other parts only filter.
   */
  private static double datesPerPeriod(Recur rule) {
    double dates = 1;
    if (rule.getFrequency() == Recur.Frequency.HOURLY) {
      dates *= Math.max(rule.getMinuteList().size(), 1);
    }
    if (rule.getFrequency() != Recur.Frequency.SECONDLY) {
      dates *= Math.max(rule.getSecondList().size(), 1);
    }
    if (!rule.getDayList().isEmpty()) {
      // With a month and neither a month day nor a year day, each period gives
      // the week days of the whole month
      boolean wholeMonth = !rule.getMonthList().isEmpty() && rule.getMonthDayList().isEmpty()
          && rule.getYearDayList().isEmpty();
      dates *= wholeMonth ? rule.getDayList().size() * 5d : CalendarFeedParser.mostListedWeekDay(rule);
    }
    return Math.max(dates, rule.getSetPosList().size());
  }

  private static AgendaException tooManyDates() {
    return new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_TOO_MANY_DATES);
  }

  private static AgendaException notComputable(Exception cause) {
    return new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_NOT_COMPUTABLE, cause);
  }

  /**
   * Logs, once for each series, that a read left it out.
   *
   * @param e what the read failed on
   */
  public static void reportLeftOut(UncomputableRecurrenceException e) {
    if (REPORTED_SERIES.add(e.getEventId())) {
      LOG.warn("The series " + e.getEventId() + " is left out of the calendar: its recurrence can't be computed", e);
    }
  }

  /**
   * @param failure a failure, or null
   * @return the unreadable recurrence among it and its causes, or null
   */
  public static UncomputableRecurrenceException findUncomputable(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof UncomputableRecurrenceException uncomputable) {
        return uncomputable;
      }
    }
    return null;
  }
}
