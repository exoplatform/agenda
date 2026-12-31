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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.Before;
import org.junit.Test;

import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventOccurrence;
import org.exoplatform.agenda.rest.model.EventEntity;
import org.exoplatform.agenda.rest.model.EventOccurrenceEntity;
import org.exoplatform.agenda.util.AgendaDateUtils;
import org.exoplatform.agenda.util.RestEntityBuilder;

/**
 * Pins that a date of a series moved on its own stays a moved date when it is
 * saved again (EXO-98737). Each save of a date gives the service the occurrence
 * the REST layer builds, as the page's do: the moved mark does not travel
 * there, so only the stored row can keep it.
 */
public class AgendaEventMovedDateTest extends BaseAgendaEventTest {

  private long          creatorId;

  private Event         series;

  private Event         date;

  private ZonedDateTime seriesStart;

  @Before
  public void createSeries() throws Exception { // NOSONAR
    creatorId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0).withSecond(0).withMinute(0).withHour(9);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setCalendarId(spaceCalendar.getId());
    // The base class sets a zone where 09:00 UTC is late in the evening: an hour later would be another day there
    event.setTimeZoneId(ZoneOffset.UTC);
    series = createEvent(event, creatorId, testuser1Identity, testuser2Identity);
    List<Event> dates = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    date = agendaEventService.saveEventExceptionalOccurrence(series.getId(), dates.get(1).getOccurrence().getId());
    seriesStart = date.getStart();
    restartTransaction();
  }

  @Test
  public void testAMovedDateRenamedKeepsItsHourWhenTheSeriesPeopleChange() throws Exception { // NOSONAR
    ZonedDateTime movedStart = moveDate();
    saveDate(event -> event.setSummary("renamed"), attendeesOf(date));
    assertTrue(storedDate().getOccurrence().isDatesModified());

    saveSeries(event -> {}, attendeesOf(series, testuser2Id()));

    assertStartsAt(movedStart);
    assertEquals("renamed", storedDate().getSummary());
    assertFalse(agendaEventAttendeeService.isEventAttendee(date.getId(), testuser2Id()));
    assertTrue(agendaEventAttendeeService.isEventAttendee(date.getId(), creatorId));
  }

  @Test
  public void testAMovedDateThatLosesAPersonKeepsItsHourWhenTheSeriesIsSavedUnchanged() throws Exception { // NOSONAR
    ZonedDateTime movedStart = moveDate();
    saveDate(event -> {}, attendeesOf(date, testuser2Id()));

    saveSeries(event -> {}, attendeesOf(series));

    assertStartsAt(movedStart);
    assertFalse(agendaEventAttendeeService.isEventAttendee(date.getId(), testuser2Id()));
  }

  @Test
  public void testAMovedDateCancelledThenRestoredKeepsItsHourWhenTheSeriesMoves() throws Exception { // NOSONAR
    ZonedDateTime movedStart = moveDate();
    saveDate(event -> event.setStatus(EventStatus.CANCELLED), attendeesOf(date));
    assertEquals(EventStatus.CANCELLED, storedDate().getStatus());
    saveDate(event -> event.setStatus(EventStatus.CONFIRMED), attendeesOf(date));

    saveSeries(this::oneHourLater, attendeesOf(series));

    assertStartsAt(movedStart);
    assertEquals(EventStatus.CONFIRMED, storedDate().getStatus());
  }

  @Test
  public void testAMovedDateMovedAgainThenRenamedKeepsItsLastHour() throws Exception { // NOSONAR
    moveDate();
    ZonedDateTime movedStart = moveDate();
    saveDate(event -> event.setSummary("renamed"), attendeesOf(date));

    saveSeries(this::oneHourLater, attendeesOf(series));

    assertStartsAt(movedStart);
  }

  @Test
  public void testADateNeverMovedStillFollowsItsSeriesOnceRenamed() throws Exception { // NOSONAR
    saveDate(event -> event.setSummary("renamed"), attendeesOf(date));
    assertFalse(storedDate().getOccurrence().isDatesModified());

    saveSeries(this::oneHourLater, attendeesOf(series));

    assertStartsAt(seriesStart.plusHours(1));
    assertEquals("renamed", storedDate().getSummary());
  }

  @Test
  public void testADatePutBackAtTheSeriesHourFollowsItsSeriesAgain() throws Exception { // NOSONAR
    moveDate();
    saveDate(event -> {
      event.setSummary("renamed");
      event.setStart(event.getStart().minusHours(2));
      event.setEnd(event.getEnd().minusHours(2));
    }, attendeesOf(date));
    assertStartsAt(seriesStart);
    assertFalse(storedDate().getOccurrence().isDatesModified());

    saveSeries(this::oneHourLater, attendeesOf(series));

    assertStartsAt(seriesStart.plusHours(1));
    assertEquals("renamed", storedDate().getSummary());
  }

  @Test
  public void testADateDraggedAwayThenBackIsAMovedDateOnlyInBetween() throws Exception { // NOSONAR
    dragDate(seriesStart.plusHours(2));
    assertTrue(storedDate().getOccurrence().isDatesModified());

    dragDate(seriesStart);
    assertFalse(storedDate().getOccurrence().isDatesModified());
  }

  @Test
  public void testADatePutBackAtTheSeriesHourWithAnotherLengthStaysMoved() throws Exception { // NOSONAR
    moveDate();
    saveDate(event -> event.setStart(event.getStart().minusHours(2)), attendeesOf(date));

    saveSeries(this::oneHourLater, attendeesOf(series));

    assertStartsAt(seriesStart);
  }

  @Test
  public void testAMovedDateTurnedIntoAPollStaysMoved() throws Exception { // NOSONAR
    moveDate();
    saveDate(event -> {
      event.setStatus(EventStatus.TENTATIVE);
      event.setStart(event.getStart().minusHours(2));
      event.setEnd(event.getEnd().minusHours(2));
    }, attendeesOf(date));

    assertTrue(storedDate().getOccurrence().isDatesModified());
  }

  @Test
  public void testAnAllDayDateMadeLongerOnTheDayClocksChangeStaysMoved() throws Exception { // NOSONAR
    LocalDate day = createAllDaySeriesOverAClockChange();
    saveDate(event -> event.setEnd(event.getEnd().plusDays(1)), attendeesOf(date));
    assertTrue(storedDate().getOccurrence().isDatesModified());

    saveSeries(event -> {}, attendeesOf(series));

    assertAllDay(day, day.plusDays(1));
  }

  @Test
  public void testAnAllDayDatePutBackOnTheDayClocksChangeFollowsItsSeriesAgain() throws Exception { // NOSONAR
    LocalDate day = createAllDaySeriesOverAClockChange();
    saveDate(event -> event.setEnd(event.getEnd().plusDays(1)), attendeesOf(date));
    saveDate(event -> event.setEnd(event.getEnd().minusDays(1)), attendeesOf(date));
    assertAllDay(day, day);
    assertFalse(storedDate().getOccurrence().isDatesModified());

    saveSeries(event -> event.setEnd(event.getEnd().plusDays(1)), attendeesOf(series));

    assertAllDay(day, day.plusDays(1));
  }

  @Test
  public void testADateItsRuleNoLongerGivesStaysMovedAtTheSeriesHour() throws Exception { // NOSONAR
    moveDate();
    // Written in the storage: a change of the series through the service would delete the date
    Event stored = agendaEventStorage.getEventById(series.getId());
    stored.getRecurrence().setUntil(stored.getStart().toLocalDate());
    agendaEventStorage.updateEvent(stored);
    restartTransaction();

    dragDate(seriesStart);

    assertStartsAt(seriesStart);
    assertTrue(storedDate().getOccurrence().isDatesModified());
  }

  /** An all-day series of one day in Paris, whose second date is the day of 23 hours, then used as the date. */
  private LocalDate createAllDaySeriesOverAClockChange() throws Exception { // NOSONAR
    LocalDate day = LocalDate.of(LocalDate.now().getYear() + 1, 3, 31).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
    ZonedDateTime start = day.minusDays(1).atStartOfDay(ZoneOffset.UTC);
    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setTimeZoneId(ZoneId.of("Europe/Paris"));
    series = createEvent(event, creatorId, testuser1Identity, testuser2Identity);
    date = agendaEventService.saveEventExceptionalOccurrence(series.getId(), day.atStartOfDay(ZoneOffset.UTC));
    restartTransaction();
    assertAllDay(day, day);
    return day;
  }

  private void assertAllDay(LocalDate firstDay, LocalDate lastDay) {
    Event stored = storedDate();
    assertTrue(stored.isAllDay());
    assertEquals(firstDay, stored.getStart().toLocalDate());
    assertEquals(lastDay, stored.getEnd().toLocalDate());
  }

  /** Drags the date on the calendar, as the page does: its dates alone are sent. */
  private void dragDate(ZonedDateTime start) throws Exception { // NOSONAR
    agendaEventService.updateEventFields(date.getId(),
                                         Map.of("start", List.of(AgendaDateUtils.toRFC3339Date(start)),
                                                "end", List.of(AgendaDateUtils.toRFC3339Date(start.plusHours(1))),
                                                "timeZoneId", List.of(ZoneOffset.UTC.getId())),
                                         false,
                                         true,
                                         creatorId);
    restartTransaction();
  }

  /** Moves the date two hours later on its own, and returns when it starts. */
  private ZonedDateTime moveDate() throws Exception { // NOSONAR
    ZonedDateTime start = storedDate().getStart().plusHours(2);
    saveDate(event -> {
      event.setStart(event.getStart().plusHours(2));
      event.setEnd(event.getEnd().plusHours(2));
    }, attendeesOf(date));
    assertTrue(storedDate().getOccurrence().isDatesModified());
    assertStartsAt(start);
    return start;
  }

  private void oneHourLater(Event event) {
    event.setStart(event.getStart().plusHours(1));
    event.setEnd(event.getEnd().plusHours(1));
  }

  private void saveDate(Consumer<Event> change, List<EventAttendee> attendees) throws Exception { // NOSONAR
    save(date, change, attendees);
  }

  private void saveSeries(Consumer<Event> change, List<EventAttendee> attendees) throws Exception { // NOSONAR
    save(series, change, attendees);
  }

  /** Reads an event, changes it and saves it whole. */
  private void save(Event event, Consumer<Event> change, List<EventAttendee> attendees) throws Exception { // NOSONAR
    Event posted = agendaEventService.getEventById(event.getId(), ZoneOffset.UTC, creatorId).clone();
    if (posted.getOccurrence() != null) {
      posted.setOccurrence(postedOccurrence(posted.getOccurrence()));
    }
    change.accept(posted);
    agendaEventService.updateEvent(posted,
                                   attendees,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    restartTransaction();
  }

  /** The occurrence of a date as the REST layer gives it to the service, from what it sent to the page. */
  private EventOccurrence postedOccurrence(EventOccurrence read) {
    EventEntity payload = new EventEntity();
    payload.setTimeZoneId(ZoneOffset.UTC.getId());
    payload.setOccurrence(new EventOccurrenceEntity(AgendaDateUtils.toRFC3339Date(read.getId()), read.isExceptional()));
    return RestEntityBuilder.toEvent(payload).getOccurrence();
  }

  private List<EventAttendee> attendeesOf(Event event, long... without) {
    List<EventAttendee> attendees = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(event.getId()).getEventAttendees());
    attendees.removeIf(attendee -> without.length > 0 && attendee.getIdentityId() == without[0]);
    return attendees;
  }

  private long testuser2Id() {
    return Long.parseLong(testuser2Identity.getId());
  }

  private Event storedDate() {
    Event stored = agendaEventService.getEventById(date.getId());
    assertNotNull(stored);
    return stored;
  }

  private void assertStartsAt(ZonedDateTime expected) {
    assertEquals(expected.toInstant(), storedDate().getStart().toInstant());
  }

}
