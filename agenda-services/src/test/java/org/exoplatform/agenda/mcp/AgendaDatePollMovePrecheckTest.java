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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.exoplatform.agenda.constant.EventRecurrenceFrequency;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventOccurrence;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.manager.IdentityManager;

/** What a change of an event is refused for, before the approval card. */
class AgendaDatePollMovePrecheckTest {

  private static final ZonedDateTime START = ZonedDateTime.of(2027, 3, 1, 9, 0, 0, 0, ZoneOffset.UTC);

  private AgendaEventService         agendaEventService;

  private AgendaDatePollMovePrecheck precheck;

  private Event                      event;

  @BeforeEach
  void setUp() throws Exception {
    agendaEventService = mock(AgendaEventService.class);
    IdentityManager identityManager = mock(IdentityManager.class);
    Identity identity = mock(Identity.class);
    when(identity.getIdentityId()).thenReturn(7L);
    when(identityManager.getOrCreateUserIdentity("mary")).thenReturn(identity);
    event = new Event();
    event.setId(12L);
    event.setStatus(EventStatus.TENTATIVE);
    event.setStart(START);
    event.setEnd(START.plusHours(1));
    when(agendaEventService.getEventById(12L, ZoneOffset.UTC, 7L)).thenReturn(event);
    precheck = new AgendaDatePollMovePrecheck(agendaEventService, identityManager);
  }

  @Test
  void onlyTheUpdateIsChecked() {
    assertTrue(precheck.supports("update_agenda_event"));
    assertFalse(precheck.supports("create_date_poll"));
    assertFalse(precheck.supports(null));
  }

  @Test
  void aDatePollIsNotMoved() {
    assertThrows(IllegalArgumentException.class, () -> check(12L, "2027-03-02T09:00:00Z", null));
    assertThrows(IllegalArgumentException.class, () -> check(12, null, "2027-03-01T12:00:00Z"));
    assertThrows(IllegalArgumentException.class, () -> check("12", "2027-03-02T09:00:00Z", null));
  }

  @Test
  void anythingElseIsLeftToTheTool() throws Exception {
    // The same moment given again, no date, an unreadable one, no event
    assertDoesNotThrow(() -> check(12L, "2027-03-01T10:00:00+01:00", null));
    assertDoesNotThrow(() -> check(12L, null, null));
    assertDoesNotThrow(() -> check(12L, "tomorrow", null));
    assertDoesNotThrow(() -> check(null, "2027-03-02T09:00:00Z", null));
    assertDoesNotThrow(() -> check(13L, "2027-03-02T09:00:00Z", null));

    event.setAllDay(true);
    assertDoesNotThrow(() -> check(12L, "tomorrow", null));
    when(agendaEventService.getEventById(14L, ZoneOffset.UTC, 7L)).thenThrow(new IllegalArgumentException("engine text"));
    assertDoesNotThrow(() -> check(14L, "2027-03-02T09:00:00Z", null));

    event.setAllDay(false);
    event.setStatus(EventStatus.CONFIRMED);
    assertDoesNotThrow(() -> check(12L, "2027-03-02T09:00:00Z", null));

    when(agendaEventService.getEventById(12L, ZoneOffset.UTC, 7L)).thenThrow(new IllegalAccessException());
    assertDoesNotThrow(() -> check(12L, "2027-03-02T09:00:00Z", null));
  }

  /** Each lost date is named by its day in the series' zone, not in UTC, and none is left out. */
  @Test
  void everyLostDateIsNamedByItsDayInTheSeriesZone() throws Exception {
    event.setStatus(EventStatus.CONFIRMED);
    event.setRecurrence(new EventRecurrence());
    // Friday evening in UTC is Saturday morning in Tokyo
    assertTrue(refusal("Asia/Tokyo", ZonedDateTime.of(2027, 1, 8, 23, 0, 0, 0, ZoneOffset.UTC), 1).contains(": 2027-01-09. "));
    // Saturday in UTC is still Friday in Los Angeles
    assertTrue(refusal("America/Los_Angeles", ZonedDateTime.of(2027, 1, 9, 1, 0, 0, 0, ZoneOffset.UTC), 1).contains(": 2027-01-08. "));
    String many = refusal("Europe/Paris", ZonedDateTime.of(2027, 1, 1, 8, 0, 0, 0, ZoneOffset.UTC), 12);
    assertTrue(many.contains("12 date(s)") && many.contains(", 2027-01-12. "), many);
    event.setAllDay(true);
    // a whole day kept as midnight UTC, still the day before in Los Angeles
    assertTrue(refusal("America/Los_Angeles", ZonedDateTime.of(2027, 1, 9, 0, 0, 0, 0, ZoneOffset.UTC), 1).contains(": 2027-01-09. "));
  }

  /** Two lost dates of one day are told apart by their hour, in the series' zone; a whole day has none. */
  @Test
  void theLostDatesOfOneDayAreNamedWithTheirHour() throws Exception {
    event.setStatus(EventStatus.CONFIRMED);
    EventRecurrence hourly = new EventRecurrence();
    hourly.setFrequency(EventRecurrenceFrequency.HOURLY);
    event.setRecurrence(hourly);
    ZonedDateTime late = ZonedDateTime.of(2027, 1, 9, 13, 30, 0, 0, ZoneOffset.UTC);
    event.setTimeZoneId(ZoneId.of("Europe/Paris"));
    when(agendaEventService.getOccurrencesLostByChange(eq(12L), any(), any(), any(), eq(7L))).thenReturn(List.of(lostDate(late), lostDate(late.minusHours(4))));
    String message = assertThrows(IllegalArgumentException.class, () -> check(12L, "2027-03-02T09:00:00Z", null)).getMessage();
    assertTrue(message.contains(": 2027-01-09 10:30, 2027-01-09 14:30. "), message);
    event.setAllDay(true);
    assertTrue(refusal("Europe/Paris", ZonedDateTime.of(2027, 1, 9, 0, 0, 0, 0, ZoneOffset.UTC), 1).contains(": 2027-01-09. "));
  }

  /**
   * @param occurrenceId a date of the series
   * @return it, as a change would lose it
   */
  private static Event lostDate(ZonedDateTime occurrenceId) {
    Event date = new Event();
    date.setOccurrence(new EventOccurrence(occurrenceId, true, false));
    return date;
  }

  /**
   * @param zone the series' time zone
   * @param first the first date the change would lose
   * @param count how many dates it would lose, one a day
   * @return the text of the refusal
   */
  private String refusal(String zone, ZonedDateTime first, int count) throws Exception {
    event.setTimeZoneId(ZoneId.of(zone));
    List<Event> lost = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      lost.add(lostDate(first.plusDays(i)));
    }
    when(agendaEventService.getOccurrencesLostByChange(eq(12L), any(), any(), any(), eq(7L))).thenReturn(lost);
    return assertThrows(IllegalArgumentException.class, () -> check(12L, "2027-03-02T09:00:00Z", null)).getMessage();
  }

  @Test
  void aSeriesLosesNoDateUnlessTheUserAcceptsIt() throws Exception {
    event.setStatus(EventStatus.CONFIRMED);
    event.setRecurrence(new EventRecurrence());
    Event lost = new Event();
    lost.setOccurrence(new EventOccurrence(START.plusDays(7), true, false));
    when(agendaEventService.getOccurrencesLostByChange(eq(12L), any(), any(), any(), eq(7L))).thenReturn(List.of(lost));

    String message = assertThrows(IllegalArgumentException.class, () -> check(12L, "2027-03-02T09:00:00Z", null)).getMessage();
    assertTrue(message.contains("2027-03-08"), message);
    Map<String, Object> repetition = new HashMap<>(Map.of("eventId", 12, "recurrenceFrequency", "daily"));
    assertThrows(IllegalArgumentException.class, () -> precheck.check("update_agenda_event", repetition, "mary"));
    repetition.put("acceptLostDates", true);
    assertDoesNotThrow(() -> precheck.check("update_agenda_event", repetition, "mary"));
    // No date nor repetition given: nothing can be lost
    assertDoesNotThrow(() -> check(12L, null, null));

    when(agendaEventService.getOccurrencesLostByChange(eq(12L), any(), any(), any(), eq(7L))).thenThrow(new IllegalArgumentException("engine text"));
    assertDoesNotThrow(() -> check(12L, "2027-03-02T09:00:00Z", null));
  }

  /** The dates lost are looked for with the repetition the tool saves: what the call leaves out is kept. */
  @Test
  void theRepetitionCheckedKeepsWhatIsNotGiven() throws Exception {
    event.setStatus(EventStatus.CONFIRMED);
    EventRecurrence stored = new EventRecurrence();
    stored.setFrequency(EventRecurrenceFrequency.WEEKLY);
    stored.setInterval(2);
    stored.setCount(8);
    event.setRecurrence(stored);

    precheck.check("update_agenda_event", new HashMap<>(Map.of("eventId", 12, "recurrenceFrequency", "weekly")), "mary");

    verify(agendaEventService).getOccurrencesLostByChange(eq(12L),
                                                          any(),
                                                          any(),
                                                          argThat(checked -> checked.getCount() == 8 && checked.getInterval() == 2),
                                                          eq(7L));
  }

  @Test
  void noStandingApprovalCoversTheLossOfDates() {
    AgendaLostDatesGrantConstraintEvaluator evaluator = new AgendaLostDatesGrantConstraintEvaluator();
    assertTrue(evaluator.supports("update_agenda_event"));
    assertFalse(evaluator.supports("create_agenda_event"));
    assertTrue(evaluator.allowsStandingApproval("update_agenda_event", Map.of("eventId", 12)));
    // An ordinary change, and the empty call the assistant asks about to know whether the tool is limited to a space
    assertTrue(evaluator.allowsStandingApproval("update_agenda_event", Map.of("eventId", 12, "location", "Room 2")));
    assertTrue(evaluator.allowsStandingApproval("update_agenda_event", Map.of()));
    assertTrue(evaluator.allowsStandingApproval("update_agenda_event", Map.of("acceptLostDates", false)));
    assertFalse(evaluator.allowsStandingApproval("update_agenda_event", Map.of("acceptLostDates", true)));
    assertFalse(evaluator.allowsStandingApproval("update_agenda_event", Map.of("acceptLostDates", "yes")));
    assertNull(evaluator.proposeConstraint("update_agenda_event", Map.of()));
  }

  private void check(Object eventId, String start, String end) {
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("eventId", eventId);
    arguments.put("start", start);
    arguments.put("end", end);
    precheck.check("update_agenda_event", arguments, "mary");
  }

}
