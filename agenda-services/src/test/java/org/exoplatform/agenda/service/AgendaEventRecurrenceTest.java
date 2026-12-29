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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.time.LocalDate;
import java.time.Year;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.junit.Test;
import org.mockito.MockedStatic;

import org.exoplatform.agenda.constant.EventRecurrenceFrequency;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.dao.EventRecurrenceDAO;
import org.exoplatform.agenda.entity.EventRecurrenceEntity;
import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.exception.AgendaExceptionType;
import org.exoplatform.agenda.job.DailyReminderComputingJob;
import org.exoplatform.agenda.model.AgendaEventSearchFilter;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventDateOption;
import org.exoplatform.agenda.model.EventFilter;
import org.exoplatform.agenda.model.EventOccurrence;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.agenda.model.EventSearchResult;
import org.exoplatform.agenda.model.EventSplit;
import org.exoplatform.agenda.search.AgendaSearchConnector;
import org.exoplatform.agenda.storage.cached.CachedAgendaEventStorage;
import org.exoplatform.agenda.util.AgendaDateUtils;
import org.exoplatform.agenda.util.EntityMapper;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.commons.api.notification.service.WebNotificationService;

/**
 * A recurrence that can't be computed is refused at its save, and a series
 * that can't be read is left out of the calendar. A recurrence gives at most
 * 5,000 dates.
 */
public class AgendaEventRecurrenceTest extends BaseAgendaEventTest {

  @Test
  public void testARecurrenceThatCantBeComputedIsRefusedAtItsSave() throws Exception {
    assertRefused(recurrence -> recurrence.setByHour(List.of("25")));
    assertRefused(recurrence -> recurrence.setByMonth(List.of("13")));
    assertRefused(recurrence -> recurrence.setByDay(List.of("XX")));
    assertRefused(recurrence -> recurrence.setByDay(Arrays.asList((String) null)));
    assertRefused(recurrence -> {
      recurrence.setFrequency(EventRecurrenceFrequency.MONTHLY);
      recurrence.setByWeekNo(List.of("2"));
    });
    assertRefused(recurrence -> {
      recurrence.setUntil(null);
      recurrence.setInterval(1_000_000_000);
      recurrence.setCount(1000);
    });
  }

  @Test
  public void testARecurrenceThatCanBeComputedIsAccepted() throws Exception {
    assertNotNull(createSeries(recurrence -> recurrence.setByHour(List.of("9"))));
    // Week numbers belong to a yearly rule
    assertNotNull(createSeries(recurrence -> {
      recurrence.setFrequency(EventRecurrenceFrequency.YEARLY);
      recurrence.setByWeekNo(List.of("20"));
      recurrence.setByDay(List.of("MO"));
    }));
  }

  @Test
  public void testAnUpdateWithARecurrenceThatCantBeComputedIsRefused() throws Exception {
    Event series = createSeries(recurrence -> {
    });
    String rule = agendaEventService.getEventById(series.getId()).getRecurrence().getRrule();

    Event update = agendaEventService.getEventById(series.getId()).clone();
    update.getRecurrence().setByHour(List.of("25"));
    assertNotComputable(() -> update(update));
    restartTransaction();
    assertEquals(rule, agendaEventService.getEventById(series.getId()).getRecurrence().getRrule());

    Event accepted = agendaEventService.getEventById(series.getId()).clone();
    accepted.getRecurrence().setByHour(List.of("9"));
    update(accepted);
    assertTrue(agendaEventService.getEventById(series.getId()).getRecurrence().getRrule().contains("BYHOUR=9"));
  }

  @Test
  public void testASplitWithARecurrenceThatCantBeComputedIsRefused() throws Exception {
    Event series = createSeries(recurrence -> {
      recurrence.setUntil(null);
      recurrence.setCount(5);
    });
    String rule = agendaEventService.getEventById(series.getId()).getRecurrence().getRrule();
    ZonedDateTime splitFrom = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                             getDate(),
                                                                             getDate().plusDays(10),
                                                                             ZoneOffset.UTC,
                                                                             0)
                                                .get(2)
                                                .getOccurrence()
                                                .getId();
    Event edits = agendaEventService.getEventById(series.getId()).clone();
    edits.setStart(splitFrom);
    edits.setEnd(splitFrom.plusHours(1));
    edits.getRecurrence().setByHour(List.of("25"));

    assertNotComputable(() -> agendaEventService.splitEvent(series.getId(),
                                                            new EventSplit(edits,
                                                                           null,
                                                                           null,
                                                                           Collections.emptyList(),
                                                                           new HashSet<>(),
                                                                           null),
                                                            splitFrom,
                                                            false,
                                                            false,
                                                            userId()));
    restartTransaction();
    assertEquals(rule, agendaEventService.getEventById(series.getId()).getRecurrence().getRrule());
  }

  @Test
  public void testAChangeOfDatesOfASeriesThatCantBeComputedIsRefused() throws Exception {
    Event series = createSeries(recurrence -> {
      recurrence.setFrequency(EventRecurrenceFrequency.MONTHLY);
    });
    // A stored rule the library can't compute
    int otherMonth = getDate().plusMonths(6).getMonthValue();
    storeRule(series.getId(), "FREQ=MONTHLY;BYMONTH=" + otherMonth + ";BYWEEKNO=2");
    ZonedDateTime overallEnd = agendaEventService.getEventById(series.getId()).getRecurrence().getOverallEnd();

    String start = anHourBeforeTheStart(series);
    assertNotComputable(() -> agendaEventService.updateEventFields(series.getId(),
                                                                   getFields("start", start),
                                                                   false,
                                                                   false,
                                                                   userId()));
    // Another change of it is not refused
    agendaEventService.updateEventFields(series.getId(), getFields("summary", "renamed"), false, false, userId());
    restartTransaction();
    Event renamed = agendaEventService.getEventById(series.getId());
    assertEquals("renamed", renamed.getSummary());
    assertEquals(overallEnd, renamed.getRecurrence().getOverallEnd());
  }

  @Test
  public void testAFullSaveThatChangesOnlyTheTitleOfASeriesThatCantBeComputedIsAccepted() throws Exception {
    Event series = createSeries(recurrence -> {
      recurrence.setFrequency(EventRecurrenceFrequency.MONTHLY);
    });
    // A stored rule the library can't compute
    int otherMonth = getDate().plusMonths(6).getMonthValue();
    storeRule(series.getId(), "FREQ=MONTHLY;INTERVAL=1;BYMONTH=" + otherMonth + ";BYWEEKNO=2");
    EventRecurrence stored = agendaEventService.getEventById(series.getId()).getRecurrence();
    ZonedDateTime overallStart = stored.getOverallStart();
    ZonedDateTime overallEnd = stored.getOverallEnd();
    assertNotNull(overallStart);
    assertNotNull(overallEnd);

    Event renamed = agendaEventService.getEventById(series.getId()).clone();
    renamed.setSummary("renamed");
    update(renamed);
    restartTransaction();

    Event saved = agendaEventService.getEventById(series.getId());
    assertEquals("renamed", saved.getSummary());
    assertEquals(overallStart, saved.getRecurrence().getOverallStart());
    assertEquals(overallEnd, saved.getRecurrence().getOverallEnd());
  }

  @Test
  public void testASeriesThatCantBeReadIsLeftOutOfTheListing() throws Exception {
    Event unparsable = createSeries(recurrence -> {
    });
    Event outOfRange = createSeries(recurrence -> {
    });
    Event uncomputable = createSeries(recurrence -> {
    });
    Event healthy = createSeries(recurrence -> {
    });
    Event storedDate = agendaEventService.saveEventExceptionalOccurrence(unparsable.getId(),
                                                                         occurrenceIds(unparsable).get(1));
    breakRules(unparsable.getId(), outOfRange.getId(), uncomputable.getId());

    List<Event> events = agendaEventService.getEvents(new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                                                      null,
                                                                      null,
                                                                      getDate().minusDays(1),
                                                                      getDate().plusDays(3),
                                                                      0),
                                                      ZoneOffset.UTC,
                                                      Long.parseLong(testuser2Identity.getId()));

    assertFalse(events.isEmpty());
    assertTrue(events.stream().allMatch(event -> event.getParentId() == healthy.getId()));
    assertFalse(events.stream().anyMatch(event -> event.getId() == storedDate.getId()));
  }

  @Test
  public void testASeriesThatCantBeReadIsLeftOutOfTheSearch() throws Exception {
    Event unparsable = createSeries(recurrence -> {
    });
    Event uncomputable = createSeries(recurrence -> {
    });
    Event healthy = createSeries(recurrence -> {
    });
    breakRules(unparsable.getId(), 0, uncomputable.getId());

    AgendaSearchConnector connector = mock(AgendaSearchConnector.class);
    when(connector.search(any())).thenAnswer(invocation -> List.of(hit(unparsable), hit(uncomputable), hit(healthy)));
    List<EventSearchResult> found = searchWith(connector);

    assertEquals(List.of(healthy.getId()), found.stream().map(EventSearchResult::getId).collect(Collectors.toList()));
  }

  @Test
  public void testTheReminderJobLeavesOutASeriesThatCantBeRead() throws Exception {
    Event unparsable = createSeries(recurrence -> {
    });
    Event uncomputable = createSeries(recurrence -> {
    });
    Event healthy = createSeries(recurrence -> {
    });
    breakRules(unparsable.getId(), 0, uncomputable.getId());

    new DailyReminderComputingJob().execute(null);
    restartTransaction();

    assertFalse(agendaEventStorage.getExceptionalOccurenceIds(healthy.getId()).isEmpty());
  }

  @Test
  public void testTheReminderOfAStoredDateOfASeriesThatCantBeReadIsNotSent() throws Exception {
    ZonedDateTime start = startOfAnEventRemindedNow();
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.getRecurrence().setUntil(start.toLocalDate().plusDays(5));
    series = createEvent(series, userId(), testuser2Identity);
    // The first date saved apart has its own row and its own reminders
    agendaEventService.saveEventExceptionalOccurrence(series.getId(), series.getStart());
    restartTransaction();
    Event single = newEventInstance(start, start.plusHours(1), false);
    single.setRecurrence(null);
    createEvent(single, userId(), testuser2Identity);
    storeRule(series.getId(), "NOT A RULE");
    WebNotificationService notifications = container.getComponentInstanceOfType(WebNotificationService.class);
    notifications.resetNumberOnBadge(testuser1Identity.getRemoteId());

    container.getComponentInstanceOfType(AgendaEventReminderService.class).sendReminders();
    restartTransaction();

    // The reminder of the single event only
    assertEquals(1, notifications.getNumberOnBadge(testuser1Identity.getRemoteId()));
  }

  @Test
  public void testASeriesThatCantBeReadDoesNotStopTheRemindersOfItsMinute() throws Exception {
    ZonedDateTime start = startOfAnEventRemindedNow();
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.getRecurrence().setUntil(start.toLocalDate().plusDays(5));
    series = createEvent(series, userId(), testuser2Identity);
    Event single = newEventInstance(start, start.plusHours(1), false);
    single.setRecurrence(null);
    createEvent(single, userId(), testuser2Identity);
    storeRule(series.getId(), "NOT A RULE");
    WebNotificationService notifications = container.getComponentInstanceOfType(WebNotificationService.class);
    notifications.resetNumberOnBadge(testuser1Identity.getRemoteId());

    container.getComponentInstanceOfType(AgendaEventReminderService.class).sendReminders();
    restartTransaction();

    assertEquals(1, notifications.getNumberOnBadge(testuser1Identity.getRemoteId()));
  }

  @Test
  public void testARecurrenceOfTooManyDatesIsRefusedAtItsSave() throws Exception {
    Event event = newSeries(recurrence -> countOf(recurrence, 5001));
    assertTooMany(() -> createEvent(event, userId(), testuser2Identity));
    restartTransaction();
    assertTrue(agendaEventStorage.getParentRecurrentEventIds(getDate().minusDays(1), getDate().plusDays(30)).isEmpty());

    Event series = createSeries(recurrence -> countOf(recurrence, 5));
    String rule = agendaEventService.getEventById(series.getId()).getRecurrence().getRrule();
    Event update = agendaEventService.getEventById(series.getId()).clone();
    update.getRecurrence().setCount(5001);
    assertTooMany(() -> update(update));
    restartTransaction();

    ZonedDateTime splitFrom = occurrenceIds(series).get(2);
    Event edits = agendaEventService.getEventById(series.getId()).clone();
    edits.setStart(splitFrom);
    edits.setEnd(splitFrom.plusHours(1));
    edits.getRecurrence().setCount(5001);
    assertTooMany(() -> agendaEventService.splitEvent(series.getId(),
                                                      new EventSplit(edits,
                                                                     null,
                                                                     null,
                                                                     Collections.emptyList(),
                                                                     new HashSet<>(),
                                                                     null),
                                                      splitFrom,
                                                      false,
                                                      false,
                                                      userId()));
    restartTransaction();
    assertEquals(rule, agendaEventService.getEventById(series.getId()).getRecurrence().getRrule());
  }

  @Test
  public void testASeriesStoredAboveTheLimitIsStillReadAndIsEditedOnceUnderIt() throws Exception {
    Event series = createSeries(recurrence -> {
    });
    // A stored rule above the limit
    storeRule(series.getId(), "FREQ=DAILY;INTERVAL=1;COUNT=6000");
    assertFalse(occurrenceIds(series).isEmpty());

    // A full save that rewrites neither the rule nor its dates is not refused
    Event sameRule = agendaEventService.getEventById(series.getId()).clone();
    sameRule.setSummary("saved again");
    update(sameRule);
    restartTransaction();
    assertEquals("saved again", agendaEventService.getEventById(series.getId()).getSummary());
    Event rewritten = agendaEventService.getEventById(series.getId()).clone();
    rewritten.getRecurrence().setCount(5500);
    assertTooMany(() -> update(rewritten));
    restartTransaction();
    String start = anHourBeforeTheStart(series);
    assertTooMany(() -> agendaEventService.updateEventFields(series.getId(),
                                                             getFields("start", start),
                                                             false,
                                                             false,
                                                             userId()));
    restartTransaction();
    // A change that moves no date is not refused
    agendaEventService.updateEventFields(series.getId(), getFields("summary", "renamed"), false, false, userId());

    Event under = agendaEventService.getEventById(series.getId()).clone();
    under.getRecurrence().setCount(10);
    update(under);
    assertEquals(10, agendaEventService.getEventById(series.getId()).getRecurrence().getCount());
  }

  @Test
  public void testATitleChangeOfASeriesStoredAboveTheLimitComputesNoDate() throws Exception {
    Event series = createSeries(recurrence -> {
    });
    storeRule(series.getId(), "FREQ=HOURLY;INTERVAL=1;COUNT=200000");
    ZonedDateTime overallEnd = agendaEventStorage.getEventById(series.getId()).getRecurrence().getOverallEnd();

    try (MockedStatic<EntityMapper> mapper = noDateComputed()) {
      agendaEventService.updateEventFields(series.getId(), getFields("summary", "renamed"), false, false, userId());
    }
    restartTransaction();

    Event stored = agendaEventStorage.getEventById(series.getId());
    assertEquals("renamed", stored.getSummary());
    assertEquals(overallEnd, stored.getRecurrence().getOverallEnd());
  }

  @Test
  public void testATitleChangeOfASeriesAboveTheLimitByItsEndDateComputesNoDate() throws Exception {
    Event series = createSeries(recurrence -> {
    });
    storeRule(series.getId(), "FREQ=HOURLY;INTERVAL=1;UNTIL=20400101T000000Z");
    ZonedDateTime overallEnd = agendaEventStorage.getEventById(series.getId()).getRecurrence().getOverallEnd();

    try (MockedStatic<EntityMapper> mapper = noDateComputed()) {
      agendaEventService.updateEventFields(series.getId(), getFields("summary", "patched"), false, false, userId());
      restartTransaction();
      Event update = agendaEventService.getEventById(series.getId()).clone();
      update.setSummary("saved");
      update(update);
    }
    restartTransaction();

    Event stored = agendaEventStorage.getEventById(series.getId());
    assertEquals("saved", stored.getSummary());
    assertEquals(overallEnd, stored.getRecurrence().getOverallEnd());
  }

  @Test
  public void testTheConfirmationOfASeriesAboveTheLimitByItsEndDateIsRefused() throws Exception {
    Event series = createSeries(recurrence -> {
    });
    agendaEventService.updateEventFields(series.getId(), getFields("status", "CANCELLED"), false, false, userId());
    restartTransaction();
    // A cancelled series is stored without its start: its confirmation computes
    // its dates, so its rule, here above the limit, is checked
    storeRule(series.getId(), "FREQ=HOURLY;INTERVAL=1;UNTIL=20400101T000000Z");
    assertNull(agendaEventStorage.getEventById(series.getId()).getRecurrence().getOverallStart());

    try (MockedStatic<EntityMapper> mapper = noDateComputed()) {
      assertTooMany(() -> agendaEventService.updateEventFields(series.getId(),
                                                               getFields("status", "CONFIRMED"),
                                                               false,
                                                               false,
                                                               userId()));
      restartTransaction();
      Event update = agendaEventService.getEventById(series.getId()).clone();
      update.setStatus(EventStatus.CONFIRMED);
      assertTooMany(() -> update(update));
    }
    restartTransaction();
    assertEquals(EventStatus.CANCELLED, agendaEventStorage.getEventById(series.getId()).getStatus());

    // A series under the limit is confirmed
    storeRule(series.getId(), "FREQ=DAILY;INTERVAL=1;COUNT=5");
    agendaEventService.updateEventFields(series.getId(), getFields("status", "CONFIRMED"), false, false, userId());
    restartTransaction();
    assertEquals(EventStatus.CONFIRMED, agendaEventStorage.getEventById(series.getId()).getStatus());
  }

  @Test
  public void testASeriesByTheMinuteThatFiltersItsMinutesKeepsItsStoredDates() throws Exception {
    Event series = createSeries(recurrence -> {
    });
    Event stored = agendaEventService.getEventById(series.getId());
    storeDate(stored, stored.getStart().plusDays(4));
    restartTransaction();

    Event update = agendaEventService.getEventById(series.getId()).clone();
    ZonedDateTime start = update.getStart().withZoneSameInstant(update.getTimeZoneId());
    // Two days of one hour: none of its dates is near the stored one
    update.getRecurrence().setFrequency(EventRecurrenceFrequency.MINUTELY);
    update.getRecurrence().setByHour(List.of(String.valueOf(start.plusHours(3).getHour())));
    update.getRecurrence().setUntil(start.toLocalDate().plusDays(1));
    update(update);
    restartTransaction();

    assertEquals(1, agendaEventStorage.getExceptionalOccurenceIds(series.getId()).size());
  }

  @Test
  public void testTheStoredDatesOfASeriesAreCheckedByGroupsOfDays() throws Exception {
    Event series = createSeries(recurrence -> recurrence.setUntil(getDate().toLocalDate().plusDays(1100)));
    Event stored = agendaEventService.getEventById(series.getId());
    List<ZonedDateTime> ids = agendaEventService.getEventOccurrencesInPeriod(stored,
                                                                             getDate(),
                                                                             getDate().plusDays(1000),
                                                                             ZoneOffset.UTC,
                                                                             1000)
                                                .stream()
                                                .map(occurrence -> occurrence.getOccurrence().getId())
                                                .collect(Collectors.toList());
    assertEquals(1000, ids.size());
    for (ZonedDateTime id : ids) {
      storeDate(stored, id);
    }
    restartTransaction();

    Event update = agendaEventService.getEventById(series.getId()).clone();
    update.setStart(update.getStart().plusHours(1));
    update.setEnd(update.getEnd().plusHours(1));
    try (MockedStatic<Utils> utils = mockStatic(Utils.class, CALLS_REAL_METHODS)) {
      update(update);
      // 1,002 days, by groups of 92 days at most
      utils.verify(() -> Utils.getOccurrenceIds(any(), any(), any()), atLeastOnce());
      utils.verify(() -> Utils.getOccurrenceIds(any(), any(), any()), atMost(12));
    }
    restartTransaction();
    assertEquals(1000, agendaEventStorage.getExceptionalOccurenceIds(series.getId()).size());
  }

  @Test
  public void testTheStoredDatesOfACountedSeriesAreComputedInOneWalk() throws Exception {
    Event series = createSeries(recurrence -> {
      recurrence.setFrequency(EventRecurrenceFrequency.WEEKLY);
      countOf(recurrence, 30);
    });
    Event stored = agendaEventService.getEventById(series.getId());
    for (int week = 0; week < 30; week += 3) {
      storeDate(stored, stored.getStart().plusWeeks(week));
    }
    restartTransaction();

    Event update = agendaEventService.getEventById(series.getId()).clone();
    update.setStart(update.getStart().plusHours(1));
    update.setEnd(update.getEnd().plusHours(1));
    try (MockedStatic<Utils> utils = mockStatic(Utils.class, CALLS_REAL_METHODS)) {
      update(update);
      utils.verify(() -> Utils.getOccurrenceIds(any(), any(), any()), times(1));
    }
    restartTransaction();
    assertEquals(10, agendaEventStorage.getExceptionalOccurenceIds(series.getId()).size());
  }

  @Test
  public void testStoredDatesYearsApartAreComputedEachAroundItsDay() throws Exception {
    Event series = createSeries(recurrence -> {
      recurrence.setFrequency(EventRecurrenceFrequency.HOURLY);
      recurrence.setUntil(null);
    });
    Event stored = agendaEventService.getEventById(series.getId());
    storeDate(stored, stored.getStart());
    storeDate(stored, stored.getStart().plusYears(3));
    restartTransaction();

    Event update = agendaEventService.getEventById(series.getId()).clone();
    update.setEnd(update.getEnd().plusMinutes(10));
    try (MockedStatic<Utils> utils = mockStatic(Utils.class, CALLS_REAL_METHODS)) {
      update(update);
      utils.verify(() -> Utils.getOccurrenceIds(any(), any(), any()), times(2));
    }
    restartTransaction();
    assertEquals(2, agendaEventStorage.getExceptionalOccurenceIds(series.getId()).size());
  }

  @Test
  public void testAStoredDateAfterALongGapOfTheRuleIsKept() throws Exception {
    int leapYear = nextLeapYear(getDate().getYear());
    int followingLeapYear = nextLeapYear(leapYear);
    Event series = createSeries(recurrence -> {
      recurrence.setByMonth(List.of("2"));
      recurrence.setByMonthDay(List.of("29"));
      recurrence.setUntil(LocalDate.of(followingLeapYear, 12, 31));
    });
    Event stored = agendaEventService.getEventById(series.getId());
    ZonedDateTime time = stored.getStart();
    storeDate(stored, time.withYear(leapYear).withMonth(2).withDayOfMonth(29));
    // Four years later or more, more days than the library walks without a date
    storeDate(stored, time.withYear(followingLeapYear).withMonth(2).withDayOfMonth(29));
    restartTransaction();

    Event update = agendaEventService.getEventById(series.getId()).clone();
    update.setEnd(update.getEnd().plusMinutes(10));
    update(update);
    restartTransaction();
    assertEquals(2, agendaEventStorage.getExceptionalOccurenceIds(series.getId()).size());
  }

  @Test
  public void testASeriesByTheHourWithACountEndsWithItsLastDate() throws Exception {
    Event series = createSeries(recurrence -> {
      recurrence.setFrequency(EventRecurrenceFrequency.HOURLY);
      countOf(recurrence, 30);
    });
    Event stored = agendaEventService.getEventById(series.getId());
    // One hour long, every hour, thirty times
    assertEquals(stored.getStart().plusHours(30).toInstant(), stored.getRecurrence().getOverallEnd().toInstant());
  }

  @Test
  public void testConfirmingAPollDateThatGivesTooManyDatesIsRefused() throws Exception {
    Event poll = newSeries(recurrence -> {
    });
    poll.setStatus(EventStatus.TENTATIVE);
    ZonedDateTime later = poll.getStart().plusDays(1);
    List<EventDateOption> options =
                                  List.of(new EventDateOption(0, 0, poll.getStart(), poll.getEnd(), false, false, null),
                                          new EventDateOption(0, 0, later, later.plusHours(1), false, false, null));
    Event created = agendaEventService.createEvent(poll,
                                                   new ArrayList<>(),
                                                   new ArrayList<>(),
                                                   new ArrayList<>(),
                                                   options,
                                                   null,
                                                   false,
                                                   userId());
    // A stored rule above the limit
    storeRule(created.getId(), "FREQ=DAILY;INTERVAL=1;COUNT=6000");
    long dateOptionId = agendaEventDatePollService.getEventDateOptions(created.getId(), ZoneOffset.UTC).get(0).getId();

    IllegalStateException refusal =
                                  assertThrows(IllegalStateException.class,
                                               () -> agendaEventService.selectEventDateOption(created.getId(),
                                                                                              dateOptionId,
                                                                                              userId()));
    assertEquals(AgendaExceptionType.EVENT_RECURRENCE_TOO_MANY_DATES,
                 ((AgendaException) refusal.getCause()).getAgendaExceptionType());
    restartTransaction();
    assertEquals(EventStatus.TENTATIVE, agendaEventService.getEventById(created.getId()).getStatus());
  }

  /** Fails the test when a save computes the dates of a series */
  private static MockedStatic<EntityMapper> noDateComputed() {
    return mockStatic(EntityMapper.class, invocation -> {
      if ("writtenDates".equals(invocation.getMethod().getName())) {
        throw new AssertionError("The dates of the series are computed");
      }
      return invocation.callRealMethod();
    });
  }

  private void storeDate(Event series, ZonedDateTime id) {
    Event date = series.clone();
    date.setId(0);
    date.setParentId(series.getId());
    date.setRecurrence(null);
    date.setStart(id);
    date.setEnd(id.plusHours(1));
    date.setOccurrence(new EventOccurrence(id, false, false));
    agendaEventStorage.createEvent(date);
  }

  private long userId() {
    return Long.parseLong(testuser1Identity.getId());
  }

  /** A start date to patch, before the end of the series' first date */
  private String anHourBeforeTheStart(Event series) {
    Event stored = agendaEventService.getEventById(series.getId());
    return AgendaDateUtils.toRFC3339Date(stored.getStart().withZoneSameInstant(stored.getTimeZoneId()).minusHours(1));
  }

  private Event createSeries(Consumer<EventRecurrence> change) throws Exception {
    Event event = newSeries(change);
    return createEvent(event, userId(), testuser2Identity);
  }

  private Event newSeries(Consumer<EventRecurrence> change) {
    ZonedDateTime start = getDate().plusHours(2).withZoneSameInstant(ZoneId.systemDefault());
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.getRecurrence().setUntil(start.toLocalDate().plusDays(5));
    change.accept(event.getRecurrence());
    return event;
  }

  private void assertRefused(Consumer<EventRecurrence> change) throws Exception {
    Event event = newSeries(change);
    assertNotComputable(() -> createEvent(event, userId(), testuser2Identity));
    restartTransaction();
    assertTrue(agendaEventStorage.getParentRecurrentEventIds(getDate().minusDays(1), getDate().plusDays(30)).isEmpty());
  }

  private interface Save {
    void run() throws Exception;
  }

  private void assertNotComputable(Save save) {
    AgendaException refusal = assertThrows(AgendaException.class, save::run);
    assertEquals(AgendaExceptionType.EVENT_RECURRENCE_NOT_COMPUTABLE, refusal.getAgendaExceptionType());
  }

  private void assertTooMany(Save save) {
    AgendaException refusal = assertThrows(AgendaException.class, save::run);
    assertEquals(AgendaExceptionType.EVENT_RECURRENCE_TOO_MANY_DATES, refusal.getAgendaExceptionType());
  }

  private static int nextLeapYear(int after) {
    int year = after + 1;
    while (!Year.isLeap(year)) {
      year++;
    }
    return year;
  }

  private static void countOf(EventRecurrence recurrence, int count) {
    recurrence.setUntil(null);
    recurrence.setCount(count);
  }

  private void update(Event event) throws Exception {
    agendaEventService.updateEvent(event,
                                   new ArrayList<>(),
                                   new ArrayList<>(),
                                   new ArrayList<>(),
                                   null,
                                   null,
                                   false,
                                   userId());
  }

  private List<ZonedDateTime> occurrenceIds(Event series) {
    return agendaEventService.getEventOccurrencesInPeriod(agendaEventService.getEventById(series.getId()),
                                                          getDate(),
                                                          getDate().plusDays(10),
                                                          ZoneOffset.UTC,
                                                          0)
                             .stream()
                             .map(occurrence -> occurrence.getOccurrence().getId())
                             .collect(Collectors.toList());
  }

  /** Stores a rule as it is, without the save's check */
  private void storeRule(long seriesId, String rrule) {
    EventRecurrenceDAO recurrenceDAO = container.getComponentInstanceOfType(EventRecurrenceDAO.class);
    EventRecurrenceEntity recurrence = recurrenceDAO.find(agendaEventStorage.getEventById(seriesId).getRecurrence().getId());
    recurrence.setRrule(rrule);
    recurrenceDAO.update(recurrence);
    restartTransaction();
    ((CachedAgendaEventStorage) agendaEventStorage).clearCache();
  }

  /**
   * Gives series rules that can't be read, each in its way: one the parser
   * can't read, one with a value out of its range, and one that parses and
   * can't be computed. An identifier of 0 is skipped.
   */
  private void breakRules(long unparsable, long outOfRange, long uncomputable) {
    storeRule(unparsable, "NOT A RULE");
    if (outOfRange > 0) {
      storeRule(outOfRange, "FREQ=DAILY;BYHOUR=25");
    }
    // Week numbers in a monthly rule whose month is never the current one
    int otherMonth = getDate().plusMonths(6).getMonthValue();
    storeRule(uncomputable, "FREQ=MONTHLY;BYMONTH=" + otherMonth + ";BYWEEKNO=2");
  }

  private EventSearchResult hit(Event event) {
    EventSearchResult hit = new EventSearchResult();
    hit.setId(event.getId());
    hit.setCalendarId(event.getCalendarId());
    hit.setStatus(EventStatus.CONFIRMED);
    hit.setRecurrent(true);
    return hit;
  }

  private List<EventSearchResult> searchWith(AgendaSearchConnector connector) throws Exception {
    Field field = AgendaEventServiceImpl.class.getDeclaredField("agendaSearchConnector");
    field.setAccessible(true);
    Object original = field.get(agendaEventService);
    field.set(agendaEventService, connector);
    try {
      return agendaEventService.search(new AgendaEventSearchFilter(userId(),
                                                                   ZoneOffset.UTC,
                                                                   "eventSummary",
                                                                   null,
                                                                   null,
                                                                   null,
                                                                   0,
                                                                   10));
    } finally {
      field.set(agendaEventService, original);
    }
  }

  /**
   * The start of an event whose reminder is due in the current minute. The
   * reminders of that minute only are sent: the events are created early in it.
   */
  private ZonedDateTime startOfAnEventRemindedNow() throws InterruptedException {
    int second = ZonedDateTime.now().getSecond();
    if (second > 40) {
      Thread.sleep((61L - second) * 1000);
    }
    return ZonedDateTime.now().withNano(0).plusMinutes(1);
  }

}
