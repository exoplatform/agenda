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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import org.exoplatform.agenda.constant.EventRecurrenceFrequency;
import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.exception.AgendaExceptionType;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventRecurrence;

/** A recurrence gives at most 5,000 dates. */
class RecurrenceRulesTest {

  private static final ZonedDateTime START = ZonedDateTime.of(2030, 1, 7, 9, 0, 0, 0, ZoneOffset.UTC);

  @Test
  void testFiveThousandDatesByCountAreAcceptedAndOneMoreIsRefused() throws AgendaException {
    RecurrenceRules.check(series(EventRecurrenceFrequency.DAILY, recurrence -> recurrence.setCount(5000)));
    assertTooMany(series(EventRecurrenceFrequency.DAILY, recurrence -> recurrence.setCount(5001)));
  }

  @Test
  void testFiveThousandDatesUpToAnEndAreAcceptedAndOneMoreIsRefused() throws AgendaException {
    RecurrenceRules.check(series(EventRecurrenceFrequency.DAILY,
                                 recurrence -> recurrence.setUntil(START.toLocalDate().plusDays(4999))));
    assertTooMany(series(EventRecurrenceFrequency.DAILY,
                         recurrence -> recurrence.setUntil(START.toLocalDate().plusDays(5000))));
  }

  @Test
  void testAllDayDatesAreCountedTheSameWay() throws AgendaException {
    Event accepted = series(EventRecurrenceFrequency.DAILY, recurrence -> recurrence.setCount(5000));
    accepted.setAllDay(true);
    RecurrenceRules.check(accepted);
    Event refused = series(EventRecurrenceFrequency.DAILY, recurrence -> recurrence.setCount(5001));
    refused.setAllDay(true);
    assertTooMany(refused);
  }

  @Test
  void testACountIsLimitedWhateverTheFrequency() throws AgendaException {
    for (EventRecurrenceFrequency frequency : List.of(EventRecurrenceFrequency.HOURLY,
                                                      EventRecurrenceFrequency.MINUTELY,
                                                      EventRecurrenceFrequency.SECONDLY)) {
      RecurrenceRules.check(series(frequency, recurrence -> recurrence.setCount(5000)));
      assertTooMany(series(frequency, recurrence -> recurrence.setCount(5001)));
    }
    assertTooMany(series(EventRecurrenceFrequency.YEARLY, recurrence -> recurrence.setCount(999_999_999)));
  }

  @Test
  void testACountIsLimitedWhenTheRuleHasAnEndDateToo() {
    assertTooMany(series(EventRecurrenceFrequency.DAILY, recurrence -> {
      recurrence.setCount(1_000_000);
      recurrence.setUntil(START.toLocalDate().plusDays(1));
    }));
  }

  @Test
  void testDatesAreCountedInTheTimeZoneOfTheSeries() throws AgendaException {
    Event accepted = series(EventRecurrenceFrequency.DAILY,
                            recurrence -> recurrence.setUntil(START.toLocalDate().plusDays(4999)));
    accepted.setTimeZoneId(ZoneId.of("Europe/Paris"));
    RecurrenceRules.check(accepted);
    Event refused = series(EventRecurrenceFrequency.DAILY,
                           recurrence -> recurrence.setUntil(START.toLocalDate().plusDays(5000)));
    refused.setTimeZoneId(ZoneId.of("Europe/Paris"));
    assertTooMany(refused);
  }

  @Test
  void testASeriesByTheSecondWithTooManyPeriodsIsRefused() {
    // One date an hour, under 5,000 dates over more than a day of seconds
    assertTooMany(series(EventRecurrenceFrequency.SECONDLY, recurrence -> {
      recurrence.setByMinute(List.of("0"));
      recurrence.setBySecond(List.of("0"));
      recurrence.setUntil(START.toLocalDate().plusDays(1));
    }));
  }

  @Test
  void testASeriesByTheMinuteWithTooManyPeriodsIsRefused() throws AgendaException {
    // Sixty dates a day, under 5,000 of them over two weeks
    RecurrenceRules.check(everyMinuteOfOneHour(13));
    assertTooMany(everyMinuteOfOneHour(14));
  }

  @Test
  void testASeriesByTheDayWalksTwentyThousandPeriodsAtMost() throws AgendaException {
    // The Mondays of some 55 years: under 3,000 dates
    RecurrenceRules.check(everyMonday(20_000));
    assertTooMany(everyMonday(20_001));
  }

  @Test
  void testPositionsBoundThePeriodsTimesTheCandidatesTheyChooseFrom() throws AgendaException {
    // 7 week days x 5 weeks x 24 hours are 840 candidates a month, one kept
    RecurrenceRules.check(firstHourOfTheMonth(119));
    assertTooMany(firstHourOfTheMonth(120));
  }

  @Test
  void testWeekDaysNextToMonthOrYearDaysBoundThePeriodsTimesTheCandidatesTheyFilter() throws AgendaException {
    // 372 month days or 366 year days a year, of which the 53rd Monday keeps one at most
    RecurrenceRules.check(monthDaysOnA53rdMonday(268));
    assertTooMany(monthDaysOnA53rdMonday(269));
    RecurrenceRules.check(yearDaysOnA53rdMonday(273));
    assertTooMany(yearDaysOnA53rdMonday(274));
  }

  @Test
  void testWeekDaysWithAPositionBoundThePeriodsTimesTheCandidatesTheyChooseFrom() throws AgendaException {
    // 53 candidates a year for a week day, 5 a month and 1 a week, each kept at
    // its position only
    RecurrenceRules.check(weekDaysAt(EventRecurrenceFrequency.YEARLY, START.toLocalDate().plusYears(1886), "1MO"));
    assertTooMany(weekDaysAt(EventRecurrenceFrequency.YEARLY, START.toLocalDate().plusYears(1887), "1MO"));
    assertTooMany(weekDaysAt(EventRecurrenceFrequency.MONTHLY, START.toLocalDate().plusMonths(10_001), "6MO", "7MO"));
    assertTooMany(weekDaysAt(EventRecurrenceFrequency.WEEKLY,
                             START.toLocalDate().plusWeeks(14_286),
                             "2MO",
                             "2TU",
                             "2WE",
                             "2TH",
                             "2FR",
                             "2SA",
                             "2SU"));
    // An ordinary rule of that kind
    RecurrenceRules.check(weekDaysAt(EventRecurrenceFrequency.MONTHLY, START.toLocalDate().plusYears(10), "2TU"));
  }

  @Test
  void testWeekDaysNextToAMonthDayBuildNoCandidateOfTheirOwn() throws AgendaException {
    RecurrenceRules.check(series(EventRecurrenceFrequency.YEARLY, recurrence -> {
      recurrence.setByDay(List.of("MO", "TU", "WE", "TH", "FR"));
      recurrence.setByMonthDay(List.of("1"));
    }));
  }

  @Test
  void testAWeekDayListedSeveralTimesNextToAMonthDayIsCountedAsManyTimes() throws AgendaException {
    // 31 month days x 32 = 992 candidates, x 33 = 1,023
    RecurrenceRules.check(everyMonthDayWithMondayListed(32));
    assertRefused(AgendaExceptionType.EVENT_RECURRENCE_NOT_COMPUTABLE, everyMonthDayWithMondayListed(33));
  }

  @Test
  void testEachPositionListedIsCounted() throws AgendaException {
    RecurrenceRules.check(series(EventRecurrenceFrequency.MONTHLY, recurrence -> {
      recurrence.setCount(1);
      recurrence.setBySetPos(Collections.nCopies(1000, "1"));
    }));
    assertRefused(AgendaExceptionType.EVENT_RECURRENCE_NOT_COMPUTABLE, series(EventRecurrenceFrequency.MONTHLY, recurrence -> {
      recurrence.setCount(1);
      recurrence.setBySetPos(Collections.nCopies(1001, "1"));
    }));
  }

  @Test
  void testByTheDayOrTheWeekPositionsAllowAHundredCandidatesAPeriod() throws AgendaException {
    // 2 hours x 50 minutes are 100 candidates a period, x 51 are 102
    for (EventRecurrenceFrequency frequency : List.of(EventRecurrenceFrequency.DAILY, EventRecurrenceFrequency.WEEKLY)) {
      RecurrenceRules.check(series(frequency, recurrence -> {
        recurrence.setCount(10);
        recurrence.setByHour(values(2));
        recurrence.setByMinute(values(50));
        recurrence.setBySetPos(List.of("1"));
      }));
      assertRefused(AgendaExceptionType.EVENT_RECURRENCE_NOT_COMPUTABLE, series(frequency, recurrence -> {
        recurrence.setCount(10);
        recurrence.setByHour(values(2));
        recurrence.setByMinute(values(51));
        recurrence.setBySetPos(List.of("1"));
      }));
      // Without positions, every candidate is a date, which the count of dates covers
      RecurrenceRules.check(series(frequency, recurrence -> {
        recurrence.setCount(10);
        recurrence.setByHour(values(2));
        recurrence.setByMinute(values(51));
      }));
    }
  }

  @Test
  void testAPeriodOfAThousandCandidatesIsAcceptedAndOneMoreIsRefused() throws AgendaException {
    // 10 x 10 x 10 candidates a day
    RecurrenceRules.check(series(EventRecurrenceFrequency.DAILY, recurrence -> {
      recurrence.setCount(1);
      recurrence.setByHour(values(10));
      recurrence.setByMinute(values(10));
      recurrence.setBySecond(values(10));
    }));
    // 7 x 11 x 13 = 1001
    assertRefused(AgendaExceptionType.EVENT_RECURRENCE_NOT_COMPUTABLE, series(EventRecurrenceFrequency.DAILY, recurrence -> {
      recurrence.setCount(1);
      recurrence.setByHour(values(7));
      recurrence.setByMinute(values(11));
      recurrence.setBySecond(values(13));
    }));
  }

  @Test
  void testAYearlyRuleOfEveryDayOfEveryMonthIsAccepted() throws AgendaException {
    RecurrenceRules.check(series(EventRecurrenceFrequency.YEARLY, recurrence -> {
      recurrence.setByMonth(IntStream.rangeClosed(1, 12).mapToObj(String::valueOf).toList());
      recurrence.setByMonthDay(IntStream.rangeClosed(1, 31).mapToObj(String::valueOf).toList());
    }));
  }

  @Test
  void testASeriesWithoutAnEndIsAcceptedByTheDayTheWeekTheMonthAndTheYear() throws AgendaException {
    List<String> everyDay = List.of("MO", "TU", "WE", "TH", "FR", "SA", "SU");
    RecurrenceRules.check(series(EventRecurrenceFrequency.DAILY, recurrence -> {
    }));
    RecurrenceRules.check(series(EventRecurrenceFrequency.WEEKLY, recurrence -> recurrence.setByDay(everyDay)));
    RecurrenceRules.check(series(EventRecurrenceFrequency.MONTHLY, recurrence -> recurrence.setByDay(everyDay)));
    RecurrenceRules.check(series(EventRecurrenceFrequency.YEARLY, recurrence -> recurrence.setByDay(everyDay)));
  }

  @Test
  void testASeriesWithoutAnEndIsAcceptedByTheHourAndRefusedByTheMinute() throws AgendaException {
    // Over the two months computed for a series without an end
    RecurrenceRules.check(series(EventRecurrenceFrequency.HOURLY, recurrence -> {
    }));
    assertTooMany(series(EventRecurrenceFrequency.MINUTELY, recurrence -> {
    }));
  }

  @Test
  void testWorkingHoursByTheHourOverTwoYearsAreAccepted() throws AgendaException {
    // Eight hours a day, Monday to Friday: 4,184 dates
    RecurrenceRules.check(series(EventRecurrenceFrequency.HOURLY, recurrence -> {
      recurrence.setByDay(List.of("MO", "TU", "WE", "TH", "FR"));
      recurrence.setByHour(List.of("9", "10", "11", "12", "13", "14", "15", "16"));
      recurrence.setUntil(START.toLocalDate().plusYears(2));
    }));
  }

  @Test
  void testByTheHourWithAMonthEachHourCountsTheWeekDaysOfTheMonth() {
    // Under a thousand dates, each hour counted with the week days of the month
    assertTooMany(series(EventRecurrenceFrequency.HOURLY, recurrence -> {
      recurrence.setByMonth(List.of("1"));
      recurrence.setByDay(List.of("MO", "TU", "WE", "TH", "FR", "SA", "SU"));
      recurrence.setByHour(List.of("9"));
      recurrence.setUntil(START.toLocalDate().plusYears(2));
    }));
  }

  private static Event everyMinuteOfOneHour(int days) {
    return series(EventRecurrenceFrequency.MINUTELY, recurrence -> {
      recurrence.setByHour(List.of("9"));
      recurrence.setUntil(START.toLocalDate().plusDays(days));
    });
  }

  private static Event everyMonday(int days) {
    return series(EventRecurrenceFrequency.DAILY, recurrence -> {
      recurrence.setByDay(List.of("MO"));
      recurrence.setUntil(START.toLocalDate().plusDays(days));
    });
  }

  private static Event firstHourOfTheMonth(int months) {
    return series(EventRecurrenceFrequency.MONTHLY, recurrence -> {
      recurrence.setByDay(List.of("MO", "TU", "WE", "TH", "FR", "SA", "SU"));
      recurrence.setByHour(values(24));
      recurrence.setBySetPos(List.of("1"));
      recurrence.setUntil(START.toLocalDate().plusMonths(months));
    });
  }

  private static Event monthDaysOnA53rdMonday(int years) {
    return series(EventRecurrenceFrequency.YEARLY, recurrence -> {
      recurrence.setByMonth(IntStream.rangeClosed(1, 12).mapToObj(String::valueOf).toList());
      recurrence.setByMonthDay(IntStream.rangeClosed(1, 31).mapToObj(String::valueOf).toList());
      recurrence.setByDay(List.of("53MO"));
      recurrence.setUntil(START.toLocalDate().plusYears(years));
    });
  }

  private static Event yearDaysOnA53rdMonday(int years) {
    return series(EventRecurrenceFrequency.YEARLY, recurrence -> {
      recurrence.setByYearDay(IntStream.rangeClosed(1, 366).mapToObj(String::valueOf).toList());
      recurrence.setByDay(List.of("53MO"));
      recurrence.setUntil(START.toLocalDate().plusYears(years));
    });
  }

  private static Event everyMonthDayWithMondayListed(int times) {
    return series(EventRecurrenceFrequency.MONTHLY, recurrence -> {
      recurrence.setCount(1);
      recurrence.setByMonthDay(IntStream.rangeClosed(1, 31).mapToObj(String::valueOf).toList());
      recurrence.setByDay(Collections.nCopies(times, "MO"));
    });
  }

  private static Event weekDaysAt(EventRecurrenceFrequency frequency, LocalDate until, String... days) {
    return series(frequency, recurrence -> {
      recurrence.setByDay(List.of(days));
      recurrence.setUntil(until);
    });
  }

  private static List<String> values(int count) {
    return IntStream.range(0, count).mapToObj(String::valueOf).toList();
  }

  private static Event series(EventRecurrenceFrequency frequency, Consumer<EventRecurrence> change) {
    EventRecurrence recurrence = new EventRecurrence();
    recurrence.setFrequency(frequency);
    recurrence.setInterval(1);
    change.accept(recurrence);
    Event event = new Event();
    event.setStart(START);
    event.setEnd(START.plusHours(1));
    event.setTimeZoneId(ZoneOffset.UTC);
    event.setRecurrence(recurrence);
    return event;
  }

  private static void assertTooMany(Event event) {
    assertRefused(AgendaExceptionType.EVENT_RECURRENCE_TOO_MANY_DATES, event);
  }

  private static void assertRefused(AgendaExceptionType type, Event event) {
    AgendaException refusal = assertThrows(AgendaException.class, () -> RecurrenceRules.check(event));
    assertEquals(type, refusal.getAgendaExceptionType());
  }
}
