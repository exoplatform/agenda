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
package org.exoplatform.agenda.mcp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.time.DayOfWeek;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.AdditionalAnswers;

import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.constant.EventAccess;
import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventAvailability;
import org.exoplatform.agenda.constant.EventRecurrenceFrequency;
import org.exoplatform.agenda.constant.EventRecurrenceType;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.constant.EventVisibility;
import org.exoplatform.agenda.mcp.model.AgendaEventAttendeeModel;
import org.exoplatform.agenda.mcp.model.AgendaEventModel;
import org.exoplatform.agenda.mcp.model.ScheduleConflictEventModel;
import org.exoplatform.agenda.model.AgendaEventModification;
import org.exoplatform.agenda.model.AgendaEventSearchFilter;
import org.exoplatform.agenda.model.AvailabilityConflicts;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.model.EventFilter;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.agenda.model.EventSearchResult;
import org.exoplatform.agenda.model.RemoteEvent;
import org.exoplatform.agenda.search.AgendaSearchConnector;
import org.exoplatform.agenda.service.AgendaAvailabilityService;
import org.exoplatform.agenda.service.AgendaEventAttendeeService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.agenda.service.AgendaEventServiceImpl;
import org.exoplatform.agenda.service.AgendaScheduleConflictServiceImpl;
import org.exoplatform.agenda.service.BaseAgendaEventTest;
import org.exoplatform.agenda.service.RecordingStatementInspector;
import org.exoplatform.agenda.storage.AgendaEventConferenceStorage;
import org.exoplatform.agenda.util.AgendaDateUtils;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.portal.config.UserACL;
import org.exoplatform.portal.config.UserPortalConfigService;
import org.exoplatform.portal.config.model.PortalConfig;
import org.exoplatform.services.security.ConversationState;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.profileproperty.ProfilePropertyService;
import org.exoplatform.social.metadata.MetadataService;

import io.meeds.portal.permlink.model.PermanentLinkObject;
import io.meeds.portal.permlink.service.PermanentLinkService;
import io.meeds.social.timezone.service.UserTimeZoneService;
import io.meeds.social.translation.service.TranslationService;

/**
 * The assistant's agenda tool on the real agenda services: what its writes
 * keep, and what its reads show, against the rows the services store.
 */
public class AgendaEventMcpToolServicesTest extends BaseAgendaEventTest {

  /** What the agenda page's address starts with, the domain included. */
  private static final String       AGENDA_PAGE = System.getProperty("gatein.email.domain.url") + "portal/classic/agenda?";

  private AgendaEventMcpTool        tool;

  private AgendaAvailabilityService toolAvailability;

  private UserACL                   toolUserAcl;

  private UserPortalConfigService   toolPortalConfig;

  private PermanentLinkService      toolPermanentLinks;

  private AgendaSearchConnector     searchConnector;

  /** The real service, watched for the messages it is asked to send. */
  private AgendaEventAttendeeService attendeeService;

  /** Says where the current user lives. */
  private final UserTimeZoneService  userTimeZoneService = mock(UserTimeZoneService.class);

  /** The event service whose index is stubbed. */
  private AgendaEventServiceImpl searchingEventService;

  /**
   * Builds the tool on the container's agenda services, as the current user
   * {@code testuser1}; the access checks and the availability report, which
   * this test does not cover, are stubbed.
   *
   * @throws Exception when a stub can't be set
   */
  @Before
  public void setUpTool() throws Exception {
    ConversationState.setCurrent(new ConversationState(new org.exoplatform.services.security.Identity(testuser1Identity.getRemoteId())));
    UserACL userAcl = mock(UserACL.class);
    when(userAcl.hasEditPermission(any(), any(), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(userAcl.hasAccessPermission(any(), any(), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(userAcl.hasDeletePermission(any(), any(), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    AgendaAvailabilityService availabilityService = mock(AgendaAvailabilityService.class);
    when(availabilityService.getConflicts(any(), any(), any(), anyLong())).thenReturn(new AvailabilityConflicts(Collections.emptyList(),
                                                                                                              Collections.emptyList()));
    // The model built for the answer links each user to the default site
    UserPortalConfigService portalConfigService = mock(UserPortalConfigService.class);
    PortalConfig defaultSite = mock(PortalConfig.class);
    when(defaultSite.getName()).thenReturn("dw");
    when(portalConfigService.getDefaultSite(any())).thenReturn(defaultSite);
    // The permanent link of an event, as AgendaEventPermanentLinkPlugin builds it
    PermanentLinkService permanentLinkService = mock(PermanentLinkService.class);
    when(permanentLinkService.getLink(any())).thenAnswer(invocation -> "portal/classic/agenda?eventId="
        + invocation.<PermanentLinkObject> getArgument(0).getObjectId());
    // The search on the stored events, its index stubbed: each test says what it finds
    searchConnector = mock(AgendaSearchConnector.class);
    attendeeService = spy(agendaEventAttendeeService);
    searchingEventService = new AgendaEventServiceImpl(agendaCalendarService,
                                                       attendeeService,
                                                       agendaEventConferenceService,
                                                       agendaEventReminderService,
                                                       agendaRemoteEventService,
                                                       agendaEventDatePollService,
                                                       searchConnector,
                                                       agendaEventStorage,
                                                       identityManager,
                                                       spaceService,
                                                       listenerService,
                                                       mock(MetadataService.class));
    toolAvailability = availabilityService;
    toolUserAcl = userAcl;
    toolPortalConfig = portalConfigService;
    toolPermanentLinks = permanentLinkService;
    tool = toolOn(searchingEventService, attendeeService, agendaEventConferenceService);
    askedFrom("UTC");
  }

  private AgendaEventMcpTool toolOn(AgendaEventService eventService,
                                    AgendaEventAttendeeService attendeeService,
                                    AgendaEventConferenceService conferenceService) {
    return new AgendaEventMcpTool(agendaCalendarService,
                                  eventService,
                                  toolAvailability,
                                  new AgendaScheduleConflictServiceImpl(agendaEventService, agendaEventAttendeeService),
                                  conferenceService,
                                  attendeeService,
                                  agendaEventDatePollService,
                                  agendaEventReminderService,
                                  agendaRemoteEventService,
                                  agendaUserSettingsService,
                                  toolPortalConfig,
                                  mock(ProfilePropertyService.class),
                                  toolPermanentLinks,
                                  mock(TranslationService.class),
                                  identityManager,
                                  spaceService,
                                  toolUserAcl,
                                  new AgendaMeetingZone(userTimeZoneService));
  }

  /**
   * Makes a user the current one, whom the tool acts and reads for.
   *
   * @param identity the user's identity
   */
  private void actAs(Identity identity) {
    ConversationState.setCurrent(new ConversationState(new org.exoplatform.services.security.Identity(identity.getRemoteId())));
  }

  /**
   * Clears the conversation state installed for the test.
   */
  @After
  public void tearDownTool() {
    ConversationState.setCurrent(null);
  }

  /**
   * A meeting moved through the tool starts the others' answers over, so they
   * are told of its new time; a title changed next keeps the answers and is
   * told to nobody (EXO-98649).
   *
   * @throws Exception when the event can't be created, answered or updated
   */
  @Test
  public void aMovedMeetingAsksForNewAnswersAndTellsTheInvitedPeople() throws Exception {
    long invitedId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setRecurrence(null);
    long eventId = createEvent(event, Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity).getId();
    agendaEventAttendeeService.sendEventResponse(eventId, invitedId, EventAttendeeResponse.ACCEPTED);
    restartTransaction();
    clearInvocations(attendeeService);

    tool.updateAgendaEvent(eventId, "New title", null, null, null, null, null, null, null, null, null, null);
    restartTransaction();
    assertEquals(EventAttendeeResponse.ACCEPTED, agendaEventAttendeeService.getEventResponse(eventId, null, invitedId));
    verify(attendeeService, never()).sendInvitations(any(), any(), any());

    tool.updateAgendaEvent(eventId, null, null, null, format(start.plusHours(2)), format(start.plusHours(3)), null, null, null, null, null, null);
    restartTransaction();
    assertEquals(EventAttendeeResponse.NEEDS_ACTION, agendaEventAttendeeService.getEventResponse(eventId, null, invitedId));
    verify(attendeeService, times(1)).sendInvitations(any(),
                                                      any(),
                                                      argThat(m -> m.hasModification(AgendaEventModificationType.START_DATE_UPDATED)));
  }

  /**
   * A series moved through the tool moves the dates it already stores too: the
   * next days are kept ready for their reminders, and would else show the
   * former time.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aMovedSeriesMovesTheDatesItAlreadyStores() throws Exception {
    long userId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(1).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(ZoneOffset.UTC);
    long seriesId = createEvent(series, userId, testuser1Identity, testuser2Identity).getId();
    agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(1));
    restartTransaction();

    tool.updateAgendaEvent(seriesId, null, null, null, format(start.plusHours(2)), format(start.plusHours(3)), null, null, null, null, null, null);
    restartTransaction();

    Event date = agendaEventService.getEventOccurrence(seriesId, start.plusDays(1).plusHours(2), ZoneOffset.UTC, userId);
    assertEquals(start.plusDays(1).plusHours(2).toInstant(), date.getStart().toInstant());
  }

  /**
   * A series moved by a few hours keeps the dates somebody answered, changed
   * or cancelled: each follows the new time with its own room or its
   * cancellation. An answer given for one date starts over like the others,
   * since its hour changed too.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aMovedSeriesKeepsTheDatesAnsweredChangedOrCancelled() throws Exception {
    long userId = Long.parseLong(testuser1Identity.getId());
    long invitedId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(ZoneOffset.UTC);
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    series.getRecurrence().setUntil(start.plusDays(28).toLocalDate());
    long seriesId = createEvent(series, userId, testuser1Identity, testuser2Identity).getId();
    long answeredId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(7)).getId();
    agendaEventAttendeeService.sendEventResponse(answeredId, invitedId, EventAttendeeResponse.ACCEPTED);
    long changedId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(14)).getId();
    agendaEventService.updateEventFields(changedId, Map.of("location", List.of("Own room")), false, false, userId);
    tool.cancelAgendaEvent(seriesId, format(start.plusDays(21)));
    restartTransaction();
    assertEquals(EventAttendeeResponse.ACCEPTED, agendaEventAttendeeService.getEventResponse(answeredId, null, invitedId));

    tool.updateAgendaEvent(seriesId, null, null, null, format(start.plusHours(2)), format(start.plusHours(3)), null, null, null, null, null, null);
    restartTransaction();

    Event answered = agendaEventService.getEventById(answeredId, ZoneOffset.UTC, userId);
    assertEquals(start.plusDays(7).plusHours(2).toInstant(), answered.getStart().toInstant());
    assertEquals(EventAttendeeResponse.NEEDS_ACTION, agendaEventAttendeeService.getEventResponse(answeredId, null, invitedId));
    Event changed = agendaEventService.getEventById(changedId, ZoneOffset.UTC, userId);
    assertEquals("Own room", changed.getLocation());
    assertEquals(start.plusDays(14).plusHours(2).toInstant(), changed.getStart().toInstant());
    Event cancelled = agendaEventService.getEventOccurrence(seriesId, start.plusDays(21).plusHours(2), ZoneOffset.UTC, userId);
    assertEquals(EventStatus.CANCELLED, cancelled.getStatus());
  }

  /**
   * A series moved to another day no longer has the dates it stored: the change
   * is refused, and loses them once the call says the user accepts it.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aSeriesMovedToAnotherDayLosesTheDatesItStored() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
    assertSeriesLosesItsStoredDates(start, start.plusDays(1));
  }

  /**
   * A series given a later first date loses the dates before it, on the same
   * day of the week too, only once the call says the user accepts it.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aSeriesGivenALaterFirstDateLosesTheDatesBeforeIt() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).minusDays(28).withHour(9).withMinute(0).withSecond(0).withNano(0);
    assertSeriesLosesItsStoredDates(start, start.plusDays(35));
  }

  /**
   * The agenda page stores the day of the week of a weekly series: moved to
   * another day, its later dates move too, and the change is refused as long as
   * it would lose dates the user didn't accept to lose (EXO-98649).
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aWeeklySeriesOfThePageMovesToAnotherDayWithItsLaterDates() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
    ZonedDateTime newStart = start.plusDays(1);
    long seriesId = assertSeriesLosesItsStoredDates(start, newStart, List.of(weekday(start)));

    assertEquals(List.of(weekday(newStart)), agendaEventService.getEventById(seriesId).getRecurrence().getByDay());
    assertDates(seriesId, newStart, newStart.plusDays(7), newStart.plusDays(14));
  }

  /**
   * The agenda page stores the day of a monthly series: it moves too.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aMonthlySeriesOfThePageMovesToAnotherDayWithItsLaterDates() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusMonths(1).withDayOfMonth(11).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(ZoneOffset.UTC);
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.MONTHLY);
    series.getRecurrence().setByMonthDay(List.of("11"));
    series.getRecurrence().setUntil(start.plusMonths(6).toLocalDate());
    long seriesId = createEvent(series, Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity).getId();
    restartTransaction();

    move(seriesId, start.plusDays(1), null);
    restartTransaction();

    assertEquals(List.of("12"), agendaEventService.getEventById(seriesId).getRecurrence().getByMonthDay());
    assertDates(seriesId, start.plusDays(1), start.plusDays(1).plusMonths(1), start.plusDays(1).plusMonths(2));
  }

  /**
   * The agenda page stores the day and the month of a yearly series: both move.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aYearlySeriesOfThePageMovesToAnotherMonthWithItsLaterDates() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusYears(1).withMonth(3).withDayOfMonth(31).withHour(9).withMinute(0).withSecond(0).withNano(0);
    ZonedDateTime newStart = start.plusDays(1);
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(ZoneOffset.UTC);
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.YEARLY);
    series.getRecurrence().setByMonthDay(List.of("31"));
    series.getRecurrence().setByMonth(List.of("3"));
    series.getRecurrence().setUntil(start.plusYears(4).toLocalDate());
    long seriesId = createEvent(series, Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity).getId();
    restartTransaction();

    move(seriesId, newStart, null);
    restartTransaction();

    assertEquals(List.of("1"), agendaEventService.getEventById(seriesId).getRecurrence().getByMonthDay());
    assertEquals(List.of("4"), agendaEventService.getEventById(seriesId).getRecurrence().getByMonth());
    assertDates(seriesId, newStart, newStart.plusYears(1), newStart.plusYears(2));
  }

  /**
   * Moved from an evening to the next morning, or back, less than twelve hours
   * away or on the same UTC day, a series takes the dates changed or cancelled
   * on their own to its new day, and nothing is asked: none is lost.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aSeriesMovedFromAnEveningToTheNextMorningTakesItsStoredDatesAlong() throws Exception {
    // A zone ical4j knows: it reads the days of the « Z » one in the server's
    ZonedDateTime evening = ZonedDateTime.now(ZoneId.of("UTC")).plusDays(3).withHour(22).withMinute(0).withSecond(0).withNano(0);
    assertSeriesTakesItsStoredDatesAlong(evening, evening.plusHours(10));
    assertSeriesTakesItsStoredDatesAlong(evening.plusHours(10), evening);

    evening = ZonedDateTime.now(ZoneId.of("America/Los_Angeles")).plusDays(3).withHour(17).withMinute(0).withSecond(0).withNano(0);
    assertSeriesTakesItsStoredDatesAlong(evening, evening.plusDays(1).withHour(9));
    assertSeriesTakesItsStoredDatesAlong(evening.plusDays(1).withHour(9), evening);
  }

  /**
   * From twelve hours on, on another UTC day, a series moved to the next day
   * still loses the dates it stored.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aSeriesMovedToTheNextDayByTwelveHoursLosesTheDatesItStored() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneId.of("UTC")).plusDays(3).withHour(21).withMinute(0).withSecond(0).withNano(0);
    ZonedDateTime newStart = start.plusHours(12);
    long seriesId = assertSeriesLosesItsStoredDates(start, newStart, List.of(weekday(start)));
    assertDates(seriesId, newStart, newStart.plusDays(7), newStart.plusDays(14));
  }

  /**
   * A stored date follows its series to no day the series already had, whether
   * that day has a stored date or not: the first date of a daily series, and
   * the first day of a series with two days running, stay on their former day,
   * in place of the next one. Nothing is lost, and nothing is asked.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aStoredDateNeverTakesTheDayOfAnotherDateOfItsSeries() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneId.of("UTC")).plusDays(3).withHour(22).withMinute(0).withSecond(0).withNano(0);
    ZonedDateTime newStart = start.plusHours(10);

    long dailyId = createRepeatedSeries(start, EventRecurrenceFrequency.DAILY, null);
    long firstId = storeDateInOwnRoom(dailyId, start);
    long thirdId = storeDateInOwnRoom(dailyId, start.plusDays(2));
    restartTransaction();
    move(dailyId, newStart, null);
    restartTransaction();
    assertStoredDate(firstId, newStart.minusDays(1));
    assertStoredDate(thirdId, newStart.plusDays(1));

    long weeklyId = createRepeatedSeries(start, EventRecurrenceFrequency.WEEKLY, List.of(weekday(start), weekday(newStart)));
    long mondayId = storeDateInOwnRoom(weeklyId, start.plusDays(7));
    long tuesdayId = storeDateInOwnRoom(weeklyId, start.plusDays(8));
    long aloneId = storeDateInOwnRoom(weeklyId, start.plusDays(14));
    restartTransaction();
    moveWithoutTheAssistant(weeklyId, newStart, List.of(weekday(newStart), weekday(newStart.plusDays(1))));
    assertStoredDate(mondayId, newStart.plusDays(6));
    assertStoredDate(tuesdayId, newStart.plusDays(7));
    assertStoredDate(aloneId, newStart.plusDays(13));
    for (long dateId : List.of(mondayId, tuesdayId, aloneId)) {
      assertEquals("Own room", agendaEventService.getEventById(dateId).getLocation());
    }
  }

  /**
   * A whole series saved without the assistant takes its stored dates along
   * too: with another first day, as a connected calendar sends it, or with
   * another day of the week and the same first day, as the agenda page does.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aSeriesMovedWithoutTheAssistantTakesItsStoredDatesAlong() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneId.of("UTC")).plusDays(3).withHour(22).withMinute(0).withSecond(0).withNano(0);
    ZonedDateTime newStart = start.plusHours(10);
    long userId = Long.parseLong(testuser1Identity.getId());
    long seriesId = createRepeatedSeries(start, EventRecurrenceFrequency.WEEKLY, List.of(weekday(start)));
    long changedId = storeDateInOwnRoom(seriesId, start.plusDays(7));
    long cancelledId = storeDateInOwnRoom(seriesId, start.plusDays(14));
    agendaEventService.updateEventFields(cancelledId, Map.of("status", List.of("CANCELLED")), false, false, userId);
    restartTransaction();

    moveWithoutTheAssistant(seriesId, newStart, List.of(weekday(newStart)));

    assertStoredDate(changedId, newStart.plusDays(7));
    assertStoredDate(cancelledId, newStart.plusDays(14));
    assertEquals(EventStatus.CANCELLED, agendaEventService.getEventById(cancelledId).getStatus());
    assertDaysOfTheSeriesListed(seriesId, start, 1, 22, 29);

    long pageId = createRepeatedSeries(start, EventRecurrenceFrequency.WEEKLY, List.of(weekday(start)));
    long pageDateId = storeDateInOwnRoom(pageId, start.plusDays(7));
    restartTransaction();
    moveWithoutTheAssistant(pageId, start.withHour(newStart.getHour()), List.of(weekday(newStart)));
    assertStoredDate(pageDateId, newStart.plusDays(7));
    assertEquals("Own room", agendaEventService.getEventById(pageDateId).getLocation());
  }

  /**
   * Somebody who answered « from this date on » stays on that stored date when
   * its series moves to an earlier hour that gives it an earlier identifier. The
   * answer starts over, as everybody's does when the hour changes.
   *
   * @throws Exception when the series can't be created, answered or updated
   */
  @Test
  public void somebodyWhoAnsweredFromADateOnStaysOnThatStoredDate() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneId.of("America/New_York")).plusDays(3).withHour(21).withMinute(0).withSecond(0).withNano(0);
    long seriesId = createRepeatedSeries(start, EventRecurrenceFrequency.DAILY, null);
    ZonedDateTime date = start.plusDays(4);
    long userId = Long.parseLong(testuser2Identity.getId());
    agendaEventAttendeeService.sendUpcomingEventResponse(seriesId, date, userId, EventAttendeeResponse.ACCEPTED);
    long dateId = storeDateInOwnRoom(seriesId, date);
    restartTransaction();
    ZonedDateTime formerId = agendaEventService.getEventById(dateId).getOccurrence().getId();

    moveWithoutTheAssistant(seriesId, start.withHour(18), null);

    assertStoredDate(dateId, date.withHour(18));
    ZonedDateTime newId = agendaEventService.getEventById(dateId).getOccurrence().getId();
    assertTrue(newId.isBefore(formerId));
    EventAttendee attendee = agendaEventAttendeeService.getEventAttendees(dateId).getEventAttendee(userId, newId);
    assertNotNull(attendee);
    assertEquals(EventAttendeeResponse.NEEDS_ACTION, attendee.getResponse());
  }

  /**
   * A stored date follows its series to no date another one stands for: here
   * the one a first move left on its former day, which the second move gives
   * back to the series.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void twoStoredDatesNeverStandForTheSameDate() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneId.of("UTC")).plusDays(3).withHour(22).withMinute(0).withSecond(0).withNano(0);
    ZonedDateTime newStart = start.plusHours(10);
    long seriesId = createRepeatedSeries(start, EventRecurrenceFrequency.WEEKLY, List.of(weekday(start), weekday(newStart)));
    long mondayId = storeDateInOwnRoom(seriesId, start.plusDays(7));
    long tuesdayId = storeDateInOwnRoom(seriesId, start.plusDays(8));
    restartTransaction();

    moveWithoutTheAssistant(seriesId, newStart, List.of(weekday(newStart), weekday(newStart.plusDays(1))));
    moveWithoutTheAssistant(seriesId, start, List.of(weekday(start)));

    assertStoredDate(mondayId, start.plusDays(7));
    assertStoredDate(tuesdayId, start.plusDays(8));
  }

  /**
   * @param start the first date of a weekly series that names its day, as the
   *          agenda page stores it
   * @param newStart the first date given to it, on the day after or before
   * @throws Exception when the series can't be created or updated
   */
  private void assertSeriesTakesItsStoredDatesAlong(ZonedDateTime start, ZonedDateTime newStart) throws Exception {
    long userId = Long.parseLong(testuser1Identity.getId());
    long invitedId = Long.parseLong(testuser2Identity.getId());
    long seriesId = createRepeatedSeries(start, EventRecurrenceFrequency.WEEKLY, List.of(weekday(start)));
    long changedId = storeDateInOwnRoom(seriesId, start.plusDays(7));
    agendaEventService.updateEventFields(changedId, Map.of("summary", List.of("Own title")), false, false, userId);
    long answeredId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(14)).getId();
    agendaEventAttendeeService.sendEventResponse(answeredId, invitedId, EventAttendeeResponse.ACCEPTED);
    long cancelledId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(21)).getId();
    agendaEventService.updateEventFields(cancelledId, Map.of("status", List.of("CANCELLED")), false, false, userId);
    long aloneId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(28)).getId();
    saveDate(aloneId, 0, userId);
    long movedId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(35)).getId();
    saveDate(movedId, 1, userId, invitedId);
    restartTransaction();

    move(seriesId, newStart, null);
    restartTransaction();

    assertStoredDate(changedId, newStart.plusDays(7));
    Event changed = agendaEventService.getEventById(changedId);
    assertEquals("Own title", changed.getSummary());
    assertEquals("Own room", changed.getLocation());
    // Its hour changed: the answer is asked again, as on the whole series
    assertStoredDate(answeredId, newStart.plusDays(14));
    assertEquals(EventAttendeeResponse.NEEDS_ACTION, agendaEventAttendeeService.getEventResponse(answeredId, null, invitedId));
    assertStoredDate(cancelledId, newStart.plusDays(21));
    assertEquals(EventStatus.CANCELLED, agendaEventService.getEventById(cancelledId).getStatus());
    assertStoredDate(aloneId, newStart.plusDays(28));
    assertEquals(List.of(userId),
                 agendaEventAttendeeService.getEventAttendees(aloneId)
                                           .getEventAttendees()
                                           .stream()
                                           .map(EventAttendee::getIdentityId)
                                           .distinct()
                                           .toList());
    // Moved by hand, it stands for the new day and keeps its own hour
    Event moved = agendaEventService.getEventById(movedId);
    assertEquals(newStart.plusDays(35).toInstant(), moved.getOccurrence().getId().toInstant());
    assertEquals(start.plusDays(35).plusHours(1).toInstant(), moved.getStart().toInstant());
    int shift = (int) ChronoUnit.DAYS.between(start.toLocalDate(), newStart.toLocalDate());
    assertDaysOfTheSeriesListed(seriesId, start, shift, shift + 42, shift + 49);
  }

  /**
   * @param start the first date of a series of one hour, two people invited
   * @param frequency its frequency
   * @param days the days of the week it names, null when it names none
   * @return the series
   * @throws Exception when the series can't be created
   */
  private long createRepeatedSeries(ZonedDateTime start, EventRecurrenceFrequency frequency, List<String> days) throws Exception {
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(start.getZone());
    series.getRecurrence().setFrequency(frequency);
    series.getRecurrence().setByDay(days);
    series.getRecurrence().setUntil(start.plusDays(70).toLocalDate());
    return createEvent(series, Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity).getId();
  }

  /**
   * @param seriesId a series
   * @param date one of its dates
   * @return the stored date, given a room of its own
   * @throws Exception when the date can't be stored
   */
  private long storeDateInOwnRoom(long seriesId, ZonedDateTime date) throws Exception {
    long dateId = agendaEventService.saveEventExceptionalOccurrence(seriesId, date).getId();
    agendaEventService.updateEventFields(dateId,
                                         Map.of("location", List.of("Own room")),
                                         false,
                                         false,
                                         Long.parseLong(testuser1Identity.getId()));
    return dateId;
  }

  /**
   * @param dateId a stored date
   * @param hoursLater how much later it is saved
   * @param attendeeIds the people it is saved with, its owner first
   * @throws Exception when the date can't be saved
   */
  private void saveDate(long dateId, int hoursLater, long... attendeeIds) throws Exception {
    Event date = agendaEventService.getEventById(dateId).clone();
    date.setStart(date.getStart().plusHours(hoursLater));
    date.setEnd(date.getEnd().plusHours(hoursLater));
    List<EventAttendee> attendees = agendaEventAttendeeService.getEventAttendees(dateId)
                                                              .getEventAttendees()
                                                              .stream()
                                                              .filter(attendee -> LongStream.of(attendeeIds)
                                                                                            .anyMatch(id -> id == attendee.getIdentityId()))
                                                              .toList();
    agendaEventService.updateEvent(date, attendees, List.of(), List.of(), List.of(), null, false, attendeeIds[0]);
  }

  /**
   * @param dateId a stored date
   * @param expected the date of its series it stands for, and begins at
   */
  private void assertStoredDate(long dateId, ZonedDateTime expected) {
    Event date = agendaEventService.getEventById(dateId);
    assertNotNull(date);
    assertEquals(expected.toInstant(), date.getStart().toInstant());
    assertEquals(expected.toLocalDate(), date.getOccurrence().getId().withZoneSameInstant(expected.getZone()).toLocalDate());
  }

  /**
   * Saves a whole series as a connected calendar does.
   *
   * @param seriesId a weekly series
   * @param newStart the first date given to it, for one hour
   * @param days the days of the week given to it
   * @throws Exception when the series can't be updated
   */
  private void moveWithoutTheAssistant(long seriesId, ZonedDateTime newStart, List<String> days) throws Exception {
    Event series = agendaEventService.getEventById(seriesId).clone();
    series.setStart(newStart);
    series.setEnd(newStart.plusHours(1));
    series.getRecurrence().setByDay(days);
    agendaEventService.updateEvent(series,
                                   agendaEventAttendeeService.getEventAttendees(seriesId).getEventAttendees(),
                                   List.of(),
                                   List.of(),
                                   List.of(),
                                   null,
                                   false,
                                   Long.parseLong(testuser1Identity.getId()));
    restartTransaction();
  }

  /**
   * Moved to another day with its frequency given again, a series keeps its
   * number of dates, and the change is still refused for the dates it loses.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aSeriesMovedWithItsFrequencyGivenAgainKeepsItsNumberOfDates() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
    ZonedDateTime newStart = start.plusDays(1);
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(ZoneOffset.UTC);
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    series.getRecurrence().setByDay(List.of(weekday(start)));
    series.getRecurrence().setUntil(null);
    series.getRecurrence().setCount(8);
    long seriesId = createEvent(series, Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity).getId();
    long answeredId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(7)).getId();
    agendaEventAttendeeService.sendEventResponse(answeredId, Long.parseLong(testuser2Identity.getId()), EventAttendeeResponse.ACCEPTED);
    restartTransaction();

    String from = format(newStart);
    String to = format(newStart.plusHours(1));
    assertThrows(IllegalArgumentException.class,
                 () -> tool.updateAgendaEvent(seriesId, null, null, null, from, to, "weekly", null, null, null, null, null));
    tool.updateAgendaEvent(seriesId, null, null, null, from, to, "weekly", null, null, null, null, true);
    restartTransaction();

    Event moved = agendaEventService.getEventById(seriesId);
    assertEquals(8, moved.getRecurrence().getCount());
    assertEquals(List.of(weekday(newStart)), moved.getRecurrence().getByDay());
    assertEquals(8, Utils.getOccurrences(moved, newStart.toLocalDate(), newStart.plusDays(200).toLocalDate(), 0).size());

    // Given again with nothing else, it changes nothing and asks nothing
    tool.updateAgendaEvent(seriesId, null, null, null, null, null, "weekly", null, null, null, null, null);
    restartTransaction();
    assertEquals(8, agendaEventService.getEventById(seriesId).getRecurrence().getCount());
    assertDates(seriesId, newStart, newStart.plusDays(7), newStart.plusDays(14));
  }

  /**
   * A series of working days whose first date moves to a weekend is no longer
   * shown as « Working week days »; on another working day it still is.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aSeriesOfWorkingDaysMovedToAWeekendIsNoLongerCalledSo() throws Exception {
    ZonedDateTime monday = ZonedDateTime.now(ZoneOffset.UTC)
                                        .with(TemporalAdjusters.next(DayOfWeek.MONDAY))
                                        .withHour(9)
                                        .withMinute(0)
                                        .withSecond(0)
                                        .withNano(0);
    Event series = newEventInstance(monday, monday.plusHours(1), false);
    series.setTimeZoneId(ZoneOffset.UTC);
    series.getRecurrence().setType(EventRecurrenceType.WEEK_DAYS);
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    series.getRecurrence().setByDay(List.of("MO", "TU", "WE", "TH", "FR"));
    series.getRecurrence().setUntil(monday.plusDays(70).toLocalDate());
    long seriesId = createEvent(series, Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity).getId();
    restartTransaction();

    move(seriesId, monday.plusDays(1), null);
    restartTransaction();
    assertEquals(EventRecurrenceType.WEEK_DAYS, agendaEventService.getEventById(seriesId).getRecurrence().getType());

    move(seriesId, monday.plusDays(5), null);
    restartTransaction();
    EventRecurrence moved = agendaEventService.getEventById(seriesId).getRecurrence();
    assertEquals(EventRecurrenceType.CUSTOM, moved.getType());
    assertEquals(List.of("MO", "SA", "WE", "TH", "FR"), moved.getByDay());
  }

  /**
   * Every two weeks isn't « Working week days » either.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aSeriesOfWorkingDaysEveryTwoWeeksIsNoLongerCalledSo() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(ZoneOffset.UTC);
    series.getRecurrence().setType(EventRecurrenceType.WEEK_DAYS);
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    series.getRecurrence().setByDay(List.of("MO", "TU", "WE", "TH", "FR"));
    series.getRecurrence().setUntil(start.plusDays(70).toLocalDate());
    long seriesId = createEvent(series, Long.parseLong(testuser1Identity.getId()), testuser1Identity).getId();
    restartTransaction();

    tool.updateAgendaEvent(seriesId, null, null, null, null, null, "weekly", 2, null, null, null, null);
    restartTransaction();

    EventRecurrence changed = agendaEventService.getEventById(seriesId).getRecurrence();
    assertEquals(EventRecurrenceType.CUSTOM, changed.getType());
    assertEquals(2, changed.getInterval());
  }

  /**
   * A daily series keeps a date changed on its own, and one cancelled, as long
   * as it still has their day: twelve hours earlier on the same day, or begun
   * on the next morning.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aDailySeriesMovedByHalfADayKeepsTheDatesItStillHas() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneId.of("America/New_York")).plusDays(3).withHour(21).withMinute(0).withSecond(0).withNano(0);
    long seriesId = assertDailySeriesKeepsItsDates(start, start.withHour(9));
    assertDaysOfTheSeriesListed(seriesId, start, 0, 1, 2, 4, 6, 7);
    // Three hours only, but on the UTC day of the next date as well
    seriesId = assertDailySeriesKeepsItsDates(start, start.withHour(18));
    assertDaysOfTheSeriesListed(seriesId, start, 0, 1, 2, 4, 6, 7);

    seriesId = assertDailySeriesKeepsItsDates(start, start.plusDays(1).withHour(9));
    assertDaysOfTheSeriesListed(seriesId, start, 1, 2, 4, 6, 7);
    move(seriesId, start.plusDays(1), null);
    restartTransaction();
    assertDaysOfTheSeriesListed(seriesId, start, 1, 2, 4, 6, 7);
  }

  /**
   * Moved to its other day by twelve hours or more, a series with two days a
   * week keeps the dates changed or cancelled on their own, and the list shows
   * none of them a second time. Its former hour given back, or another one,
   * keeps them too.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aSeriesWithTwoDaysAWeekMovedToTheOtherShowsNoStoredDateTwice() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneId.of("America/Los_Angeles")).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
    assertSeriesWithTwoDaysAWeekShowsNoDateTwice(start, start.plusDays(2).withHour(21));
    start = ZonedDateTime.now(ZoneId.of("Asia/Tokyo")).plusDays(3).withHour(20).withMinute(0).withSecond(0).withNano(0);
    assertSeriesWithTwoDaysAWeekShowsNoDateTwice(start, start.plusDays(2).withHour(8));
  }

  /**
   * @param start the first date of a weekly series, which also falls two days
   *          later
   * @param newStart the first date given to it, two days later
   * @throws Exception when the series can't be created or updated
   */
  private void assertSeriesWithTwoDaysAWeekShowsNoDateTwice(ZonedDateTime start, ZonedDateTime newStart) throws Exception {
    long userId = Long.parseLong(testuser1Identity.getId());
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(start.getZone());
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    series.getRecurrence().setByDay(List.of(weekday(start), weekday(newStart)));
    series.getRecurrence().setUntil(start.plusDays(70).toLocalDate());
    long seriesId = createEvent(series, userId, testuser1Identity, testuser2Identity).getId();
    long changedId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(7)).getId();
    agendaEventService.updateEventFields(changedId, Map.of("location", List.of("Own room")), false, false, userId);
    long cancelledId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(14)).getId();
    agendaEventService.updateEventFields(cancelledId, Map.of("status", List.of("CANCELLED")), false, false, userId);
    restartTransaction();
    assertDaysOfTheSeriesListed(seriesId, start, 0, 2, 9, 16, 21);

    for (ZonedDateTime first : List.of(newStart, newStart.withHour(start.getHour()), newStart.plusHours(1))) {
      move(seriesId, first, null);
      restartTransaction();

      Event changed = agendaEventService.getEventById(changedId);
      assertNotNull(changed);
      assertEquals("Own room", changed.getLocation());
      assertEquals(start.plusDays(7).withHour(first.getHour()).toInstant(), changed.getStart().toInstant());
      assertEquals(EventStatus.CANCELLED, agendaEventService.getEventById(cancelledId).getStatus());
      assertDaysOfTheSeriesListed(seriesId, start, 2, 9, 16, 21);
    }
  }

  /**
   * @param seriesId a series
   * @param from a day of its zone
   * @param days the days after it, up to the last given, on which the
   *          calendar's list shows a date of the series itself: neither a date
   *          that has a row of its own, nor two dates
   */
  private void assertDaysOfTheSeriesListed(long seriesId, ZonedDateTime from, int... days) {
    Event series = agendaEventService.getEventById(seriesId);
    LocalDate last = from.toLocalDate().plusDays(days[days.length - 1]);
    List<LocalDate> listed = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                            from.minusDays(1),
                                                                            from.plusDays(days[days.length - 1] + 2L),
                                                                            from.getZone(),
                                                                            0)
                                               .stream()
                                               .map(date -> date.getStart().withZoneSameInstant(from.getZone()).toLocalDate())
                                               .filter(day -> !day.isAfter(last))
                                               .toList();
    assertEquals(IntStream.of(days).mapToObj(day -> from.toLocalDate().plusDays(day)).toList(), listed);
  }

  /**
   * @param start the first date of a daily series
   * @param newStart the first date given to it
   * @return the series, moved
   * @throws Exception when the series can't be created or updated
   */
  private long assertDailySeriesKeepsItsDates(ZonedDateTime start, ZonedDateTime newStart) throws Exception {
    long userId = Long.parseLong(testuser1Identity.getId());
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(start.getZone());
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.DAILY);
    series.getRecurrence().setUntil(start.plusDays(20).toLocalDate());
    long seriesId = createEvent(series, userId, testuser1Identity, testuser2Identity).getId();
    long changedId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(3)).getId();
    agendaEventService.updateEventFields(changedId, Map.of("location", List.of("Own room")), false, false, userId);
    long cancelledId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(5)).getId();
    agendaEventService.updateEventFields(cancelledId, Map.of("status", List.of("CANCELLED")), false, false, userId);
    restartTransaction();

    move(seriesId, newStart, null);
    restartTransaction();

    Event changed = agendaEventService.getEventById(changedId);
    assertNotNull(changed);
    assertEquals("Own room", changed.getLocation());
    assertEquals(start.plusDays(3).withHour(newStart.getHour()).toInstant(), changed.getStart().toInstant());
    assertEquals(EventStatus.CANCELLED, agendaEventService.getEventById(cancelledId).getStatus());
    return seriesId;
  }

  /**
   * On a series with two days a week, the first date's day moves and the other
   * stays; moved to that other day, both stay.
   *
   * @throws Exception when the series can't be created or updated
   */
  @Test
  public void aSeriesWithTwoDaysAWeekMovesTheFirstOnly() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
    ZonedDateTime other = start.plusDays(2);
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(ZoneOffset.UTC);
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    series.getRecurrence().setByDay(List.of(weekday(start), weekday(other)));
    series.getRecurrence().setUntil(start.plusDays(70).toLocalDate());
    long seriesId = createEvent(series, Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity).getId();
    restartTransaction();

    move(seriesId, start.plusDays(1), null);
    restartTransaction();
    List<String> days = List.of(weekday(start.plusDays(1)), weekday(other));
    assertEquals(days, agendaEventService.getEventById(seriesId).getRecurrence().getByDay());

    move(seriesId, other, null);
    restartTransaction();
    assertEquals(days, agendaEventService.getEventById(seriesId).getRecurrence().getByDay());
  }

  /**
   * @param date a date
   * @return its day of the week as a repetition names it
   */
  private static String weekday(ZonedDateTime date) {
    return date.getDayOfWeek().name().substring(0, 2);
  }

  /**
   * @param seriesId a series
   * @param dates its first dates, in order
   */
  private void assertDates(long seriesId, ZonedDateTime... dates) {
    Event series = agendaEventService.getEventById(seriesId);
    assertEquals(Stream.of(dates).map(ZonedDateTime::toInstant).toList(),
                 Utils.getOccurrences(series, dates[0].toLocalDate(), null, dates.length)
                      .stream()
                      .map(date -> date.getStart().toInstant())
                      .toList());
  }

  /**
   * @param start the first date of a weekly series
   * @param newStart the first date given to it
   * @throws Exception when the series can't be created or updated
   */
  private void assertSeriesLosesItsStoredDates(ZonedDateTime start, ZonedDateTime newStart) throws Exception {
    assertSeriesLosesItsStoredDates(start, newStart, null);
  }

  /**
   * @param start the first date of a weekly series
   * @param newStart the first date given to it
   * @param days the days of the week it stores, null when it stores none
   * @return the series, moved
   * @throws Exception when the series can't be created or updated
   */
  private long assertSeriesLosesItsStoredDates(ZonedDateTime start, ZonedDateTime newStart, List<String> days) throws Exception {
    long userId = Long.parseLong(testuser1Identity.getId());
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(start.getZone());
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    series.getRecurrence().setByDay(days);
    series.getRecurrence().setUntil(start.plusDays(70).toLocalDate());
    long seriesId = createEvent(series, userId, testuser1Identity, testuser2Identity).getId();
    long answeredId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(7)).getId();
    agendaEventAttendeeService.sendEventResponse(answeredId, Long.parseLong(testuser2Identity.getId()), EventAttendeeResponse.ACCEPTED);
    long changedId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(14)).getId();
    agendaEventService.updateEventFields(changedId, Map.of("location", List.of("Own room")), false, false, userId);
    restartTransaction();
    assertNotNull(agendaEventService.getEventById(changedId));

    // A date nobody touched and one cancelled are no loss
    long untouchedId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(21)).getId();
    long cancelledId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(28)).getId();
    agendaEventService.updateEventFields(cancelledId, Map.of("status", List.of("CANCELLED")), false, false, userId);
    restartTransaction();
    IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                                                    () -> move(seriesId, newStart, null));
    assertTrue(refused.getMessage(),
               refused.getMessage().contains("delete 2 date(s)")
                   && refused.getMessage().contains(start.plusDays(7).toLocalDate() + ", " + start.plusDays(14).toLocalDate()));
    assertThrows(IllegalArgumentException.class, () -> move(seriesId, newStart, false));
    restartTransaction();
    assertEquals(start.toInstant(), agendaEventService.getEventById(seriesId).getStart().toInstant());
    assertNotNull(agendaEventService.getEventById(answeredId));
    assertNotNull(agendaEventService.getEventById(untouchedId));
    // The same day at another hour loses nothing, and asks nothing: the date
    // keeps its identifier
    move(seriesId, start.plusHours(1), null);
    restartTransaction();
    Event answered = agendaEventService.getEventById(answeredId);
    assertNotNull(answered);
    assertEquals(start.plusDays(7).toInstant(), answered.getOccurrence().getId().toInstant());

    move(seriesId, newStart, true);
    restartTransaction();

    assertNull(agendaEventService.getEventById(answeredId));
    assertNull(agendaEventService.getEventById(changedId));
    return seriesId;
  }

  /**
   * @param seriesId a series
   * @param newStart the first date given to it, for one hour
   * @param acceptLostDates whether the call says the user accepts to lose dates
   * @throws Exception when the series can't be updated
   */
  private void move(long seriesId, ZonedDateTime newStart, Boolean acceptLostDates) throws Exception {
    tool.updateAgendaEvent(seriesId,
                           null,
                           null,
                           null,
                           format(newStart),
                           format(newStart.plusHours(1)),
                           null,
                           null,
                           null,
                           null,
                           null,
                           acceptLostDates);
  }

  /**
   * A repeated meeting the assistant creates keeps its hour for the person who
   * asked it once their clocks changed, whatever the server's own zone
   * (EXO-98648).
   *
   * @throws Exception when a series can't be created
   */
  @Test
  public void aRepeatedMeetingKeepsItsHourAfterTheClocksChange() throws Exception {
    onBothServers(() -> {
      assertKeepsItsHour("Europe/Paris", "2027-01-11T10:00:00+01:00", "WEEKLY", LocalDate.of(2027, 4, 12), "10:00");
      assertKeepsItsHour("Europe/Paris", "2027-07-05T10:00:00+02:00", "WEEKLY", LocalDate.of(2027, 12, 6), "10:00");
      assertKeepsItsHour("America/New_York", "2027-01-11T10:00:00-05:00", "WEEKLY", LocalDate.of(2027, 3, 22), "10:00");
      assertKeepsItsHour("Africa/Tunis", "2027-01-11T10:00:00+01:00", "WEEKLY", LocalDate.of(2027, 4, 12), "10:00");
      // Its UTC day is the day before
      assertKeepsItsHour("Asia/Tokyo", "2027-01-12T08:30:00+09:00", "MONTHLY", LocalDate.of(2027, 4, 12), "08:30");
    });
  }

  /**
   * The last day of a series is the one of the person asking, late in their
   * evening too, when it is already the next day in UTC.
   *
   * @throws Exception when the series can't be created
   */
  @Test
  public void aSeriesEndsOnTheDayOfThePersonAsking() throws Exception {
    onBothServers(() -> {
      ZoneId newYork = askedFrom("America/New_York");
      long id = create("2027-01-11T22:00:00-05:00", "WEEKLY", "2027-04-12");
      assertEquals(List.of("22:00"), hoursOn(id, LocalDate.of(2027, 4, 12), newYork));
      assertEquals(List.of(), hoursOn(id, LocalDate.of(2027, 4, 19), newYork));
    });
  }

  /**
   * A single meeting stored in UTC that the assistant makes repeated takes the
   * zone of the person asking, as on the page; a series keeps its own.
   *
   * @throws Exception when the events can't be created or updated
   */
  @Test
  public void aMeetingMadeRepeatedTakesTheZoneOfThePersonAsking() throws Exception {
    onBothServers(() -> {
      askedFrom("UTC");
      long id = create("2027-01-11T09:00:00Z", null, null);
      restartTransaction();
      ZoneId paris = askedFrom("Europe/Paris");
      tool.updateAgendaEvent(id, null, null, null, null, null, "WEEKLY", 1, null, 40, false, null);
      restartTransaction();
      assertEquals(paris, agendaEventService.getEventById(id).getTimeZoneId());
      assertEquals(List.of("10:00"), hoursOn(id, LocalDate.of(2027, 4, 12), paris));

      askedFrom("Asia/Tokyo");
      tool.updateAgendaEvent(id, null, null, null, null, null, "WEEKLY", 1, null, 30, false, null);
      restartTransaction();
      assertEquals(paris, agendaEventService.getEventById(id).getTimeZoneId());
    });
  }

  /**
   * Without a known zone a repeated meeting isn't created, nor a meeting made
   * repeated; a single one is, in UTC as before.
   *
   * @throws Exception when the single meeting can't be created
   */
  @Test
  public void aRepeatedMeetingIsNotSavedWithoutAZone() throws Exception {
    askedFrom(null);
    assertThrows(IllegalArgumentException.class, () -> create("2027-01-11T10:00:00+01:00", "WEEKLY", null));
    long id = create("2027-01-11T10:00:00+01:00", null, null);
    restartTransaction();
    assertEquals(ZoneOffset.UTC, agendaEventService.getEventById(id).getTimeZoneId().normalized());
    assertThrows(IllegalArgumentException.class,
                 () -> tool.updateAgendaEvent(id, null, null, null, null, null, "WEEKLY", 1, null, 3, false, null));
    restartTransaction();
    assertNull(agendaEventService.getEventById(id).getRecurrence());
  }

  /** A step of a test that may fail. */
  private interface Step {
    void run() throws Exception;
  }

  /**
   * @param step what to run on a server in UTC, then on one on Paris time
   * @throws Exception when it fails
   */
  private void onBothServers(Step step) throws Exception {
    TimeZone server = TimeZone.getDefault();
    try {
      for (String zone : List.of("UTC", "Europe/Paris")) {
        TimeZone.setDefault(TimeZone.getTimeZone(zone));
        step.run();
      }
    } finally {
      TimeZone.setDefault(server);
    }
  }

  /**
   * @param zone where the current user lives, null when it isn't known
   * @return that zone
   */
  private ZoneId askedFrom(String zone) {
    when(userTimeZoneService.getUserTimeZone(testuser1Identity.getRemoteId())).thenReturn(zone);
    return zone == null ? null : ZoneId.of(zone);
  }

  /**
   * @param start the first start of a meeting of one hour
   * @param frequency its repetition, null for none
   * @param until its last day, null for 52 dates
   * @return the id of the meeting the assistant created
   * @throws Exception when it can't be created
   */
  private long create(String start, String frequency, String until) throws Exception {
    String end = ZonedDateTime.parse(start).plusHours(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"));
    return tool.createAgendaEvent(null,
                                  "Weekly",
                                  null,
                                  null,
                                  start,
                                  end,
                                  List.of(),
                                  frequency,
                                  null,
                                  until,
                                  frequency == null || until != null ? null : 52,
                                  false,
                                  null)
               .getId();
  }

  /**
   * @param zone where the person asking lives
   * @param start the first start
   * @param frequency the repetition
   * @param day a later date of the series, after their clocks changed
   * @param hour the hour they read on that day
   * @throws Exception when the series can't be created
   */
  private void assertKeepsItsHour(String zone, String start, String frequency, LocalDate day, String hour) throws Exception {
    ZoneId reader = askedFrom(zone);
    assertEquals(zone + " on a server in " + TimeZone.getDefault().getID(),
                 List.of(hour),
                 hoursOn(create(start, frequency, null), day, reader));
  }

  /**
   * @param seriesId a series
   * @param day a day of the reader
   * @param reader the reader's zone
   * @return the hours the series starts at on that day, as the reader sees them
   */
  private List<String> hoursOn(long seriesId, LocalDate day, ZoneId reader) {
    return agendaEventService.getEventOccurrencesInPeriod(agendaEventService.getEventById(seriesId),
                                                          day.minusDays(2).atStartOfDay(reader),
                                                          day.plusDays(2).atStartOfDay(reader),
                                                          reader,
                                                          0)
                             .stream()
                             .map(date -> date.getStart().withZoneSameInstant(reader))
                             .filter(start -> start.toLocalDate().equals(day))
                             .map(start -> start.format(DateTimeFormatter.ofPattern("HH:mm")))
                             .toList();
  }

  /**
   * A cancellation without a date neither cancels the meeting nor declines it;
   * the deletion cancels it for everybody, who are told (EXO-98666).
   *
   * @throws Exception when the event can't be created or cancelled
   */
  @Test
  public void aMeetingIsCancelledForEverybodyByItsDeletionOnly() throws Exception {
    long userId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setRecurrence(null);
    long eventId = createEvent(event, userId, testuser1Identity, testuser2Identity).getId();
    restartTransaction();
    clearInvocations(attendeeService);

    EventAttendeeResponse answer = agendaEventAttendeeService.getEventResponse(eventId, null, userId);
    assertThrows(IllegalArgumentException.class, () -> tool.cancelAgendaEvent(eventId, null));
    restartTransaction();
    assertNotNull(agendaEventService.getEventById(eventId));
    assertEquals(answer, agendaEventAttendeeService.getEventResponse(eventId, null, userId));
    verify(attendeeService, never()).sendInvitations(any(), any(), any());

    tool.deleteAgendaEvent(eventId);
    restartTransaction();

    assertNull("the meeting is still there for the others", agendaEventService.getEventById(eventId));
    verify(attendeeService, times(1)).sendInvitations(any(),
                                                      any(),
                                                      argThat(m -> m.hasModification(AgendaEventModificationType.DELETED)));
  }

  /**
   * A date of a series changed on its own, then deleted by its own id, is gone:
   * the series doesn't show its normal date again (EXO-98666).
   *
   * @throws Exception when the series can't be created or changed
   */
  @Test
  public void aDeletedDateOfASeriesDoesNotComeBack() throws Exception {
    long userId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(ZoneOffset.UTC);
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    series.getRecurrence().setUntil(start.plusDays(21).toLocalDate());
    long seriesId = createEvent(series, userId, testuser1Identity, testuser2Identity).getId();
    long dateId = agendaEventService.saveEventExceptionalOccurrence(seriesId, start.plusDays(14)).getId();
    agendaEventService.updateEventFields(dateId, Map.of("location", List.of("Own room")), false, false, userId);
    restartTransaction();
    clearInvocations(attendeeService);

    tool.deleteAgendaEvent(dateId);
    restartTransaction();
    verify(attendeeService, times(1)).sendInvitations(any(),
                                                      any(),
                                                      argThat(m -> m.hasModification(AgendaEventModificationType.DELETED)));

    Event date = agendaEventService.getEventOccurrence(seriesId, start.plusDays(14), ZoneOffset.UTC, userId);
    assertTrue("the series' normal date came back", date == null || date.getStatus() == EventStatus.CANCELLED);
    Event next = agendaEventService.getEventOccurrence(seriesId, start.plusDays(21), ZoneOffset.UTC, userId);
    assertEquals("the next date stays", EventStatus.CONFIRMED, next.getStatus());
  }

  /**
   * A day a weekly series doesn't have isn't cancelled, and stores nothing.
   *
   * @throws Exception when the series can't be created
   */
  @Test
  public void aDayTheSeriesDoesNotHaveIsNotCancelled() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = newEventInstance(start, start.plusHours(1), false);
    series.setTimeZoneId(ZoneOffset.UTC);
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    series.getRecurrence().setUntil(start.plusDays(21).toLocalDate());
    long seriesId = createEvent(series, Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity).getId();
    restartTransaction();
    int stored = agendaEventService.getExceptionalOccurrenceEvents(seriesId, ZoneOffset.UTC, Long.parseLong(testuser1Identity.getId())).size();
    clearInvocations(attendeeService);

    String nextDay = format(start.plusDays(8));
    assertThrows(IllegalArgumentException.class, () -> tool.cancelAgendaEvent(seriesId, nextDay));

    assertEquals(stored,
                 agendaEventService.getExceptionalOccurrenceEvents(seriesId, ZoneOffset.UTC, Long.parseLong(testuser1Identity.getId())).size());
    verify(attendeeService, never()).sendInvitations(any(), any(), any());

    // Another hour of the date's day: the row stored is the date's own
    tool.cancelAgendaEvent(seriesId, format(start.plusDays(7).withHour(0)));
    long userId = Long.parseLong(testuser1Identity.getId());
    assertTrue(agendaEventService.getExceptionalOccurrenceEvents(seriesId, ZoneOffset.UTC, userId)
                                 .stream()
                                 .anyMatch(e -> e.getStatus() == EventStatus.CANCELLED
                                                && e.getOccurrence().getId().toInstant().equals(start.plusDays(7).toInstant())));
    verify(attendeeService, times(1)).sendInvitations(argThat(e -> e.getModifierId() == Long.parseLong(testuser1Identity.getId())),
                                                      any(),
                                                      argThat(m -> m.hasModification(AgendaEventModificationType.DELETED)));
  }

  /**
   * Making a single event weekly through the tool keeps both participants'
   * rows with their answers, its conference, its organiser's reminder and
   * the organiser's link to the event's copy in a remote calendar.
   * Mutant: the update given null lists, or no remote copy, which deletes
   * them.
   *
   * @throws Exception when the event can't be created, answered or updated
   */
  @Test
  public void aRecurrenceChangeKeepsTheParticipantsTheirAnswersTheConferencesAndTheReminders() throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    long acceptingId = Long.parseLong(testuser2Identity.getId());
    long decliningId = Long.parseLong(testuser3Identity.getId());
    ZonedDateTime start = getDate().withZoneSameInstant(ZoneOffset.UTC).plusDays(3);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setTimeZoneId(ZoneOffset.UTC);
    event.setRecurrence(null);
    event = createEvent(event, organiserId, testuser2Identity, testuser3Identity);
    long eventId = event.getId();
    agendaEventAttendeeService.sendEventResponse(eventId, acceptingId, EventAttendeeResponse.ACCEPTED);
    agendaEventAttendeeService.sendEventResponse(eventId, decliningId, EventAttendeeResponse.DECLINED);
    int rowsBefore = agendaEventAttendeeService.getEventAttendees(eventId).getEventAttendees().size();
    assertEquals(1, agendaEventConferenceService.getEventConferences(eventId).size());
    assertEquals(1, agendaEventReminderService.getEventReminders(eventId, organiserId).size());
    agendaRemoteEventService.saveRemoteEvent(eventId,
                                             new RemoteEvent(0,
                                                             eventId,
                                                             organiserId,
                                                             "copy-in-the-remote-calendar",
                                                             remoteProvider.getId(),
                                                             remoteProvider.getName()),
                                             organiserId);

    assertNotNull(tool.updateAgendaEvent(eventId, null, null, null, null, null, "WEEKLY", 1, null, 3, false, null));

    Event updated = agendaEventService.getEventById(eventId);
    assertNotNull(updated.getRecurrence());
    List<EventAttendee> rows = agendaEventAttendeeService.getEventAttendees(eventId).getEventAttendees();
    Map<Long, EventAttendeeResponse> answers = rows.stream()
                                                   .collect(Collectors.toMap(EventAttendee::getIdentityId,
                                                                             EventAttendee::getResponse));
    assertEquals(EventAttendeeResponse.ACCEPTED, answers.get(acceptingId));
    assertEquals(EventAttendeeResponse.DECLINED, answers.get(decliningId));
    assertEquals(rowsBefore, rows.size());
    assertEquals(1, agendaEventConferenceService.getEventConferences(eventId).size());
    assertEquals(1, agendaEventReminderService.getEventReminders(eventId, organiserId).size());
    RemoteEvent remoteCopy = agendaRemoteEventService.findRemoteEvent(eventId, organiserId);
    assertNotNull("the link to the copy in the remote calendar was dropped", remoteCopy);
    assertEquals("copy-in-the-remote-calendar", remoteCopy.getRemoteId());
  }

  /**
   * A user who declined a series and then said Yes from its second date holds
   * two rows. A read of the series lists them once, with the answer valid at
   * its next date, here the third: the Yes, as the event page shows it.
   * Mutant: the answer read from the first row, and one entry per row.
   *
   * @throws Exception when the series can't be created or answered
   */
  @Test
  public void aSeriesReadListsEachAttendeeOnceWithTheAnswerValidAtItsNextDate() throws Exception {
    long userId = Long.parseLong(testuser5Identity.getId());
    ZonedDateTime start = ZonedDateTime.now().minusHours(30).withNano(0).withSecond(0).withMinute(0);
    Event series = newEventInstance(start, start.plusHours(1), false);
    long seriesId = createEvent(series, Long.parseLong(testuser1Identity.getId()), testuser5Identity).getId();
    List<ZonedDateTime> dates = occurrenceIds(seriesId);
    agendaEventAttendeeService.sendEventResponse(seriesId, userId, EventAttendeeResponse.DECLINED);
    agendaEventAttendeeService.sendUpcomingEventResponse(seriesId, dates.get(1), userId, EventAttendeeResponse.ACCEPTED);
    assertEquals(2, agendaEventAttendeeService.getEventAttendees(seriesId).getEventAttendees(userId).size());
    assertTrue("the third date is the next one", dates.get(2).isAfter(ZonedDateTime.now()));

    actAs(testuser5Identity);
    AgendaEventModel model = tool.getAgendaEventById(seriesId);

    assertEquals(EventAttendeeResponse.ACCEPTED, model.getUserAnswer());
    assertEquals(agendaEventAttendeeService.getSeriesResponse(seriesId, userId), model.getUserAnswer());
    assertEquals(1,
                 model.getAttendees()
                      .stream()
                      .filter(attendee -> attendee.getUser() != null
                          && testuser5Identity.getRemoteId().equals(attendee.getUser().getUsername()))
                      .count());
  }

  /**
   * A user who declined a series, said Yes from its second date and No again
   * from its third holds three rows. A listing of the agenda shows the second
   * date as a date the series computes, with the user once and the answer
   * valid at it: the Yes, where the series' next date, the third, has the No.
   * Mutants: the rows of every date, which lists the user three times; the
   * answers of the series read as a whole, valid at its next date.
   *
   * @throws Exception when the series can't be created, answered or listed
   */
  @Test
  public void aListedDateOfASeriesShowsEachAttendeeOnceWithTheAnswerValidAtThatDate() throws Exception {
    long userId = Long.parseLong(testuser5Identity.getId());
    ZonedDateTime start = ZonedDateTime.now().minusHours(30).withNano(0).withSecond(0).withMinute(0);
    Event series = newEventInstance(start, start.plusHours(1), false);
    long seriesId = createEvent(series, Long.parseLong(testuser1Identity.getId()), testuser5Identity).getId();
    List<ZonedDateTime> dates = occurrenceIds(seriesId);
    agendaEventAttendeeService.sendEventResponse(seriesId, userId, EventAttendeeResponse.DECLINED);
    agendaEventAttendeeService.sendUpcomingEventResponse(seriesId, dates.get(1), userId, EventAttendeeResponse.ACCEPTED);
    agendaEventAttendeeService.sendUpcomingEventResponse(seriesId, dates.get(2), userId, EventAttendeeResponse.DECLINED);
    assertEquals(3, agendaEventAttendeeService.getEventAttendees(seriesId).getEventAttendees(userId).size());
    assertTrue("the third date is the next one", dates.get(2).isAfter(ZonedDateTime.now()));
    assertEquals("the series read as a whole gives the No of its next date",
                 EventAttendeeResponse.DECLINED,
                 agendaEventAttendeeService.getSeriesResponse(seriesId, userId));
    ZonedDateTime date = dates.get(1).withZoneSameInstant(ZoneOffset.UTC);

    actAs(testuser5Identity);
    List<AgendaEventModel> listed = tool.getAgendaEvents(date.minusMinutes(1).format(AgendaDateUtils.RFC_3339_FORMATTER),
                                                         date.plusMinutes(1).format(AgendaDateUtils.RFC_3339_FORMATTER),
                                                         null,
                                                         null)
                                        .getEvents();

    assertEquals(1, listed.size());
    AgendaEventModel model = listed.get(0);
    assertEquals("a date the series computes, not a row of its own", 0, model.getId());
    assertEquals(seriesId, model.getParentEventId());
    assertEquals(EventAttendeeResponse.ACCEPTED, model.getUserAnswer());
    List<AgendaEventAttendeeModel> userEntries = model.getAttendees()
                                                      .stream()
                                                      .filter(attendee -> attendee.getUser() != null
                                                          && testuser5Identity.getRemoteId()
                                                                              .equals(attendee.getUser().getUsername()))
                                                      .toList();
    assertEquals(1, userEntries.size());
    assertEquals(EventAttendeeResponse.ACCEPTED, userEntries.get(0).getResponse());
  }

  /**
   * A read of an event with a capacity limit gives its seats and the
   * reader's place on its waiting list, as the event page does.
   * Mutant: the seats left unfilled.
   *
   * @throws Exception when the event can't be created or answered
   */
  @Test
  public void aReadOfALimitedEventGivesItsSeatsAndTheReadersPlaceOnTheWaitingList() throws Exception {
    ZonedDateTime start = getDate().withZoneSameInstant(ZoneOffset.UTC).plusDays(3);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setRecurrence(null);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(true);
    event.setCapacity(1);
    long eventId = createEvent(event, Long.parseLong(testuser1Identity.getId()), testuser4Identity, testuser5Identity).getId();
    agendaEventAttendeeService.sendEventResponse(eventId, Long.parseLong(testuser4Identity.getId()), EventAttendeeResponse.ACCEPTED);
    agendaEventAttendeeService.sendEventResponse(eventId, Long.parseLong(testuser5Identity.getId()), EventAttendeeResponse.ACCEPTED);

    actAs(testuser5Identity);
    AgendaEventModel model = tool.getAgendaEventById(eventId);

    assertEquals(EventAttendeeResponse.WAITING, model.getUserAnswer());
    assertEquals(Integer.valueOf(1), model.getCapacity());
    assertEquals(Integer.valueOf(1), model.getAcceptedCount());
    assertEquals(Integer.valueOf(1), model.getWaitingCount());
    assertEquals(Integer.valueOf(1), model.getWaitingListPosition());
  }

  /**
   * A Yes given through the tool once every seat is taken joins the waiting
   * list, and the event read back says so, as the answer tool's does.
   * Mutant: the tool answering without reading the event back.
   *
   * @throws Exception when the event can't be created or answered
   */
  @Test
  public void anAcceptanceOnAFullEventReadsBackThePlaceOnTheWaitingList() throws Exception {
    long eventId = createLimitedEvent(1);
    agendaEventAttendeeService.sendEventResponse(eventId, Long.parseLong(testuser4Identity.getId()), EventAttendeeResponse.ACCEPTED);

    actAs(testuser5Identity);
    AgendaEventModel model = tool.acceptAgendaEventInvitation(eventId);

    assertNotNull("the event read back after the answer", model);
    assertEquals(EventAttendeeResponse.WAITING, model.getUserAnswer());
    assertEquals(Integer.valueOf(1), model.getWaitingListPosition());
  }

  /**
   * An event the user is on the waiting list of stays in their agenda, as
   * the agenda page lists it, with the WAITING answer.
   * Mutant: the listing's answers without WAITING, which drops the event.
   *
   * @throws Exception when the event can't be created, answered or listed
   */
  @Test
  public void aListingOfTheAgendaKeepsAnEventTheUserIsWaitingFor() throws Exception {
    long eventId = createLimitedEvent(1);
    agendaEventAttendeeService.sendEventResponse(eventId, Long.parseLong(testuser4Identity.getId()), EventAttendeeResponse.ACCEPTED);
    agendaEventAttendeeService.sendEventResponse(eventId, Long.parseLong(testuser5Identity.getId()), EventAttendeeResponse.ACCEPTED);
    Event event = agendaEventService.getEventById(eventId);

    actAs(testuser5Identity);
    List<AgendaEventModel> listed = tool.getAgendaEvents(event.getStart().minusMinutes(1).format(AgendaDateUtils.RFC_3339_FORMATTER),
                                                         event.getEnd().plusMinutes(1).format(AgendaDateUtils.RFC_3339_FORMATTER),
                                                         null,
                                                         null)
                                        .getEvents();

    AgendaEventModel model = listed.stream().filter(listedEvent -> listedEvent.getId() == eventId).findFirst().orElse(null);
    assertNotNull("the event the user is waiting for is listed", model);
    assertEquals(EventAttendeeResponse.WAITING, model.getUserAnswer());
  }

  /**
   * A link stored before links that run a script were refused is returned by
   * neither the conference tool nor the event model, whose other links are.
   *
   * @throws Exception when the event can't be created or read
   */
  @Test
  public void aScriptLinkStoredBeforeIsNotReturnedNextToAnHttpsLink() throws Exception {
    ZonedDateTime start = getDate().withZoneSameInstant(ZoneOffset.UTC).plusDays(3);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setRecurrence(null);
    long eventId = createEvent(event, Long.parseLong(testuser1Identity.getId())).getId();
    AgendaEventConferenceStorage storage = container.getComponentInstanceOfType(AgendaEventConferenceStorage.class);
    storage.removeEventConference(agendaEventConferenceService.getEventConferences(eventId).get(0).getId());
    storage.saveEventConference(new EventConference(0, eventId, "web", "javascript:alert(1)", null, null, null));
    assertNull(tool.getEventConference(eventId).getUrl());
    assertNull(tool.getAgendaEventById(eventId).getConferenceUrl());

    storage.saveEventConference(new EventConference(0, eventId, "web", "https://meet.example.com/room", null, null, null));

    assertEquals("https://meet.example.com/room", tool.getEventConference(eventId).getUrl());
    assertEquals("https://meet.example.com/room", tool.getAgendaEventById(eventId).getConferenceUrl());
  }

  /**
   * A date of a series without a row of its own has no id: its link names the
   * series and the date, and that pair opens the listed date. A date with a
   * row, moved or not, keeps the link to its row, for somebody invited to it
   * alone too.
   * Mutants: the link by the event's id, which is 0; the new form for every
   * date; the next date of the series.
   *
   * @throws Exception when the series can't be created, changed or listed
   */
  @Test
  public void aListedDateOfASeriesHasALinkThatOpensThatDate() throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    long seriesId = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC, testuser1Identity).getId();
    List<ZonedDateTime> dates = occurrenceIds(seriesId);
    assertEquals(3, dates.size());
    long rowId = agendaEventService.saveEventExceptionalOccurrence(seriesId, dates.get(1)).getId();
    Event moved = agendaEventService.saveEventExceptionalOccurrence(seriesId, dates.get(2));
    moved.setStart(dates.get(2).plusHours(3));
    moved.setEnd(dates.get(2).plusHours(4));
    agendaEventService.updateEvent(moved,
                                   List.of(new EventAttendee(0, moved.getId(), organiserId, null),
                                           new EventAttendee(0, moved.getId(), Long.parseLong(testuser5Identity.getId()), null)),
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   organiserId);

    List<AgendaEventModel> listed = list(start.minusHours(1), start.plusDays(3));

    assertEquals(3, listed.size());
    assertEquals("a date the series computes, not a row of its own", 0, listed.get(0).getId());
    assertEquals(dateLink(seriesId, dates.get(0)), listed.get(0).getUrl());
    assertEquals(AGENDA_PAGE + "eventId=" + rowId, listed.get(1).getUrl());
    assertEquals(AGENDA_PAGE + "eventId=" + moved.getId(), listed.get(2).getUrl());
    assertEquals(dates.get(0).toInstant(), openedStart(listed.get(0).getUrl(), organiserId).toInstant());

    actAs(testuser5Identity);
    List<AgendaEventModel> listedToAGuest = list(start.minusHours(1), start.plusDays(3));

    assertEquals(1, listedToAGuest.size());
    assertEquals(AGENDA_PAGE + "eventId=" + moved.getId(), listedToAGuest.get(0).getUrl());
  }

  /**
   * An all-day series created west of UTC: each date's link names its own day,
   * not the day before or after.
   * Mutant: the date read in the series' zone.
   *
   * @throws Exception when the series can't be created or listed
   */
  @Test
  public void anAllDayDateCreatedInNewYorkHasALinkToItsOwnDay() throws Exception {
    ZoneId newYork = ZoneId.of("America/New_York");
    LocalDate firstDay = LocalDate.now(newYork).plusDays(40);
    ZonedDateTime start = firstDay.atStartOfDay(newYork);
    long seriesId = createSeries(start, start, true, newYork, testuser1Identity).getId();

    List<AgendaEventModel> listed = list(start.minusDays(1), start.plusDays(4));

    assertEquals(3, listed.size());
    for (int i = 0; i < 3; i++) {
      String link = listed.get(i).getUrl();
      LocalDate day = firstDay.plusDays(i);
      assertEquals(dateLink(seriesId, day.atStartOfDay(ZoneOffset.UTC)), link);
      assertEquals(day, openedStart(link, Long.parseLong(testuser1Identity.getId())).toLocalDate());
    }
  }

  /**
   * An all-day date written as its local midnight east of UTC, the day before
   * in UTC, opens its own day, as the calls that act on it read it.
   * Mutant: the UTC day compared alone.
   *
   * @throws Exception when the series can't be created or opened
   */
  @Test
  public void anAllDayDateWrittenAsItsLocalMidnightOpensItsOwnDay() throws Exception {
    ZoneId paris = ZoneId.of("Europe/Paris");
    LocalDate firstDay = LocalDate.now(paris).plusDays(40);
    ZonedDateTime start = firstDay.atStartOfDay(paris);
    long userId = Long.parseLong(testuser1Identity.getId());
    long seriesId = createSeries(start, start, true, paris, testuser1Identity).getId();

    Event opened = agendaEventService.getEventOccurrence(seriesId, firstDay.plusDays(1).atStartOfDay(paris), ZoneOffset.UTC, userId);

    assertEquals(firstDay.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant(), opened.getOccurrence().getId().toInstant());
  }

  /**
   * On a series repeated every hour, the link of a date late in its day opens
   * that date, also once another date of the day has a row.
   * Mutant: the dates read bounded by a count.
   *
   * @throws Exception when the series can't be created or opened
   */
  @Test
  public void aLateDateOfAnHourlySeriesOpensFromItsLink() throws Exception {
    long userId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = newEventInstance(start, start.plusMinutes(30), false);
    series.setTimeZoneId(ZoneOffset.UTC);
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.HOURLY);
    long seriesId = createEvent(series, userId, testuser1Identity).getId();
    ZonedDateTime date = start.plusDays(1).withHour(15);

    actAs(testuser1Identity);
    String link = list(date.minusMinutes(10), date.plusMinutes(10)).get(0).getUrl();

    assertEquals(dateLink(seriesId, date), link);
    assertEquals(date.toInstant(), openedStart(link, userId).toInstant());

    agendaEventService.saveEventExceptionalOccurrence(seriesId, date.withHour(0));
    assertEquals(date.toInstant(), openedStart(link, userId).toInstant());
    assertEquals(date.withHour(1).toInstant(), openedStart(dateLink(seriesId, date.withHour(1)), userId).toInstant());
  }

  /**
   * A single event and a series read as a whole keep the link by their id.
   *
   * @throws Exception when an event can't be created or read
   */
  @Test
  public void aSingleEventAndAWholeSeriesKeepTheLinkByTheirId() throws Exception {
    ZonedDateTime start = getDate().withZoneSameInstant(ZoneOffset.UTC).plusDays(3);
    long seriesId = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC).getId();
    Event single = newEventInstance(start, start.plusHours(1), false);
    single.setRecurrence(null);
    long singleId = createEvent(single, Long.parseLong(testuser1Identity.getId())).getId();

    assertEquals(AGENDA_PAGE + "eventId=" + seriesId, tool.getAgendaEventById(seriesId).getUrl());
    assertEquals(AGENDA_PAGE + "eventId=" + singleId, tool.getAgendaEventById(singleId).getUrl());
  }

  /**
   * In a clash, a date of a series without a row of its own is linked by its
   * date: the series' own link opens its next date, another one here. Once it
   * has a row, its id alone names it, and declining it leaves the series
   * accepted.
   * Mutants: the link of the series; the row's date still given beside its id.
   *
   * @throws Exception when an event can't be created or answered
   */
  @Test
  public void aClashingDateOfASeriesHasALinkThatOpensThatDate() throws Exception {
    long userId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    long seriesId = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC, testuser2Identity).getId();
    agendaEventAttendeeService.sendEventResponse(seriesId, userId, EventAttendeeResponse.ACCEPTED);
    ZonedDateTime date = occurrenceIds(seriesId).get(1);
    Event single = newEventInstance(date.plusMinutes(30), date.plusMinutes(90), false);
    single.setRecurrence(null);
    single.setAvailability(EventAvailability.BUSY);
    long singleId = createEvent(single, Long.parseLong(testuser1Identity.getId()), testuser2Identity).getId();
    agendaEventAttendeeService.sendEventResponse(singleId, userId, EventAttendeeResponse.ACCEPTED);

    actAs(testuser2Identity);
    assertEquals(Map.of(seriesId, dateLink(seriesId, date), singleId, AGENDA_PAGE + "eventId=" + singleId), clashLinks(date));

    long rowId = agendaEventService.saveEventExceptionalOccurrence(seriesId, date).getId();
    assertEquals(Map.of(rowId, AGENDA_PAGE + "eventId=" + rowId, singleId, AGENDA_PAGE + "eventId=" + singleId), clashLinks(date));
    ScheduleConflictEventModel row = clashing(date).stream().filter(event -> event.getEventId() == rowId).findFirst().orElseThrow();
    assertNull(row.getOccurrenceId());
    tool.declineAgendaEventInvitation(row.getEventId(), row.getOccurrenceId());
    assertEquals(EventAttendeeResponse.DECLINED, agendaEventAttendeeService.getEventResponse(rowId, null, userId));
    assertEquals(EventAttendeeResponse.ACCEPTED, agendaEventAttendeeService.getEventResponse(seriesId, null, userId));
  }

  /**
   * @param date the start of a clashing date
   * @return the events of the clashes around it, as the tool gives them
   * @throws Exception when they can't be read
   */
  private List<ScheduleConflictEventModel> clashing(ZonedDateTime date) throws Exception {
    return tool.getScheduleConflicts(format(date.minusHours(1)), format(date.plusHours(3)))
               .getConflicts()
               .stream()
               .flatMap(conflict -> conflict.getEvents().stream())
               .toList();
  }

  /**
   * @param date the start of a clashing date
   * @return the link of each event of the clashes around it, by its id
   * @throws Exception when they can't be read
   */
  private Map<Long, String> clashLinks(ZonedDateTime date) throws Exception {
    return clashing(date).stream()
                         .collect(Collectors.toMap(ScheduleConflictEventModel::getEventId, ScheduleConflictEventModel::getUrl));
  }

  /**
   * A series found by a search is linked at the date the search shows, its
   * first one here, by the row of that date once it has its own. The result
   * still gives the series' id. A single event keeps the link by its id.
   * Mutants: the link of the series; the series' first date whatever is shown.
   *
   * @throws Exception when an event can't be created or stored
   */
  @Test
  public void aSeriesFoundByASearchHasALinkThatOpensTheShownDate() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC);
    Event single = newEventInstance(start, start.plusHours(1), false);
    single.setRecurrence(null);
    single = createEvent(single, Long.parseLong(testuser1Identity.getId()));
    List<ZonedDateTime> dates = occurrenceIds(series.getId());

    when(searchConnector.search(any())).thenReturn(List.of(hit(series), hit(single)));
    List<AgendaEventModel> found = tool.searchAgendaEvents("eventSummary", null, null, null);

    assertEquals(2, found.size());
    assertEquals(series.getId(), found.get(0).getId());
    assertEquals(dateLink(series.getId(), dates.get(0)), found.get(0).getUrl());
    assertEquals(start.toInstant(), openedStart(found.get(0).getUrl(), Long.parseLong(testuser1Identity.getId())).toInstant());
    assertEquals(AGENDA_PAGE + "eventId=" + single.getId(), found.get(1).getUrl());

    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), dates.get(0));
    AgendaEventModel later = searchSeries(series);

    assertEquals(series.getId(), later.getId());
    assertEquals(start.toInstant(), startOf(later));
    assertEquals(AGENDA_PAGE + "eventId=" + row.getId(), later.getUrl());
  }

  /**
   * The next date of a series is the one a search shows, also when it was
   * answered alone, with the user's answer to that date.
   * Mutants: a date with a row skipped; the answer to the series.
   *
   * @throws Exception when an event can't be created, stored or answered
   */
  @Test
  public void aSearchShowsTheNextDateAnsweredAlone() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC, testuser2Identity);
    long attendeeId = Long.parseLong(testuser2Identity.getId());
    agendaEventAttendeeService.sendEventResponse(series.getId(), attendeeId, EventAttendeeResponse.ACCEPTED);
    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), occurrenceIds(series.getId()).get(0));
    agendaEventAttendeeService.sendEventResponse(row.getId(), attendeeId, EventAttendeeResponse.DECLINED);

    actAs(testuser2Identity);
    AgendaEventModel found = searchSeries(series);

    assertEquals(start.toInstant(), startOf(found));
    assertEquals(AGENDA_PAGE + "eventId=" + row.getId(), found.getUrl());
    assertEquals(EventAttendeeResponse.DECLINED, found.getUserAnswer());
  }

  /**
   * The next date changed alone is shown with its own hour and title, and a
   * date moved after the next one leaves its place to it.
   * Mutants: a date with a row skipped; the dates taken in the order the
   * series gives them, whatever their new hour.
   *
   * @throws Exception when an event can't be created, stored or changed
   */
  @Test
  public void aSearchShowsTheNextDateChangedAloneAsItIsNow() throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC);
    List<ZonedDateTime> dates = occurrenceIds(series.getId());
    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), dates.get(0));

    move(row, start.plusHours(3), organiserId);
    agendaEventService.updateEventFields(row.getId(), Map.of("summary", List.of("Changed alone")), false, false, organiserId);
    AgendaEventModel changed = searchSeries(series);
    assertEquals(start.plusHours(3).toInstant(), startOf(changed));
    assertEquals("Changed alone", changed.getSummary());

    move(row, start.plusDays(1).plusHours(3), organiserId);
    AgendaEventModel next = searchSeries(series);
    assertEquals(dates.get(1).toInstant(), startOf(next));
    assertEquals(series.getSummary(), next.getSummary());
  }

  /**
   * A cancelled date is not shown: the date after it is, and a series whose
   * dates are all cancelled is not found.
   * Mutants: a cancelled date shown; the last date shown when all are
   * cancelled.
   *
   * @throws Exception when an event can't be created, stored or cancelled
   */
  @Test
  public void aSearchNeverShowsACancelledDate() throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC);
    List<ZonedDateTime> dates = occurrenceIds(series.getId());

    cancel(series, dates.get(0), organiserId);
    assertEquals(dates.get(1).toInstant(), startOf(searchSeries(series)));

    for (ZonedDateTime date : dates.subList(1, dates.size())) {
      cancel(series, date, organiserId);
    }
    when(searchConnector.search(any())).thenReturn(List.of(hit(series)));
    assertTrue(tool.searchAgendaEvents("eventSummary", null, null, null).isEmpty());
  }

  /**
   * A date of today that is over leaves its place to the next one, and an
   * ended series is shown at its last date, not at an earlier one.
   * Mutants: the day read instead of the hour; the first date of an ended
   * series.
   *
   * @throws Exception when an event can't be created
   */
  @Test
  public void aSearchPassesADateThatIsOver() throws Exception {
    ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC).withNano(0);
    Event running = createSeries(now.minusMinutes(20), now.minusMinutes(10), false, ZoneOffset.UTC);
    assertEquals(now.minusMinutes(20).plusDays(1).toInstant(), startOf(searchSeries(running)));

    ZonedDateTime first = now.minusDays(40).withHour(9).withMinute(0).withSecond(0);
    Event ended = createSeries(first, first.plusHours(1), false, ZoneOffset.UTC);
    assertEquals(first.plusDays(2).toInstant(), startOf(searchSeries(ended)));
  }

  /**
   * A weekly series as the agenda page stores it, with its day, whose hour
   * falls on another day in UTC: its next date answered alone is shown.
   * Mutants: a date with a row skipped; the row's day read in UTC.
   *
   * @throws Exception when an event can't be created or stored
   */
  @Test
  public void aSearchShowsTheNextDateOfAWeeklySeriesStoredWithItsDay() throws Exception {
    ZoneId tokyo = ZoneId.of("Asia/Tokyo");
    ZonedDateTime start = ZonedDateTime.now(tokyo).plusDays(40).withHour(8).withMinute(30).withSecond(0).withNano(0);
    Event weekly = newEventInstance(start, start.plusHours(1), false);
    weekly.setTimeZoneId(tokyo);
    weekly.getRecurrence().setType(EventRecurrenceType.WEEKLY);
    weekly.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    weekly.getRecurrence().setByDay(List.of(start.getDayOfWeek().name().substring(0, 2)));
    weekly.getRecurrence().setUntil(start.plusWeeks(3).toLocalDate());
    weekly = createEvent(weekly, Long.parseLong(testuser1Identity.getId()));
    Event row = agendaEventService.saveEventExceptionalOccurrence(weekly.getId(), start.withZoneSameInstant(ZoneOffset.UTC));

    AgendaEventModel found = searchSeries(weekly);

    assertEquals(start.toInstant(), startOf(found));
    assertEquals(AGENDA_PAGE + "eventId=" + row.getId(), found.getUrl());
  }

  /**
   * Someone taken out of the next date, renamed since, is shown the date after
   * it, and nothing of the one that is not theirs any more.
   * Mutants: the date shown without asking who reads it; the series left out
   * at the first date refused.
   *
   * @throws Exception when an event can't be created, stored or changed
   */
  @Test
  public void aSearchPassesADateItsReaderWasTakenOutOf() throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC, testuser1Identity, testuser5Identity);
    List<ZonedDateTime> dates = occurrenceIds(series.getId());
    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), dates.get(0));
    agendaEventService.updateEventFields(row.getId(), Map.of("summary", List.of("Without them")), false, false, organiserId);
    agendaEventAttendeeService.saveEventAttendees(agendaEventService.getEventById(row.getId()),
                                                  List.of(new EventAttendee(0, row.getId(), organiserId, EventAttendeeResponse.ACCEPTED)),
                                                  organiserId,
                                                  false,
                                                  false,
                                                  new AgendaEventModification(row.getId(), row.getCalendarId(), organiserId, new HashSet<>()));

    actAs(testuser5Identity);
    AgendaEventModel found = searchSeries(series);

    assertEquals(dates.get(1).toInstant(), startOf(found));
    assertEquals(series.getSummary(), found.getSummary());
  }

  /**
   * A search restricted to a space passes a date moved to another calendar: it
   * tells nothing of what is in there. The same search on everything shows it.
   * Mutant: the date shown whatever its calendar.
   *
   * @throws Exception when an event can't be created, stored or changed
   */
  @Test
  public void aSearchInASpacePassesADateOfAnotherCalendar() throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC, testuser1Identity);
    List<ZonedDateTime> dates = occurrenceIds(series.getId());
    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), dates.get(0));
    Event moved = agendaEventStorage.getEventById(row.getId());
    moved.setCalendarId(agendaCalendarService.getOrCreateCalendarByOwnerId(Long.parseLong(testuser2Identity.getId())).getId());
    agendaEventStorage.updateEvent(moved);
    when(searchConnector.search(any())).thenAnswer(invocation -> List.of(hit(series)));

    try {
      // The owner of the series' calendar stands for the space searched
      EventSearchResult restricted = searchingEventService.search(filterOf(organiserId, List.of(organiserId), 10)).get(0);
      assertEquals(dates.get(1).toInstant(), restricted.getStart().toInstant());

      EventSearchResult everywhere = searchingEventService.search(filterOf(organiserId, null, 10)).get(0);
      assertEquals(row.getId(), everywhere.getShownDate().getId());
    } finally {
      // The clean-up deletes the events calendar by calendar
      moved.setCalendarId(series.getCalendarId());
      agendaEventStorage.updateEvent(moved);
    }
  }

  /**
   * A series of someone's own calendar is found in a space it only invites:
   * its next date with a row, in the same calendar, is shown there too.
   * Mutant: every date with a row refused outside the calendar of the space.
   *
   * @throws Exception when an event can't be created or stored
   */
  @Test
  public void aSearchInAnInvitedSpaceShowsTheNextDateWithARow() throws Exception {
    long spaceOwnerId = Long.parseLong(testuser2Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC, testuser1Identity, testuser2Identity);
    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), occurrenceIds(series.getId()).get(0));
    when(searchConnector.search(any())).thenReturn(List.of(hit(series)));

    EventSearchResult found = searchingEventService.search(filterOf(Long.parseLong(testuser1Identity.getId()),
                                                                    List.of(spaceOwnerId),
                                                                    10))
                                                   .get(0);

    assertEquals(row.getId(), found.getShownDate().getId());
  }

  /**
   * The first page is completed for a series left out of it, or the page reads
   * as the last one and what follows is never found.
   * Mutant: the page left short.
   *
   * @throws Exception when an event can't be created or cancelled
   */
  @Test
  public void aSearchCompletesItsFirstPageForASeriesLeftOut() throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event cancelled = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC);
    for (ZonedDateTime date : occurrenceIds(cancelled.getId())) {
      cancel(cancelled, date, organiserId);
    }
    List<EventSearchResult> index = List.of(hit(cancelled),
                                            hit(createSeries(start, start.plusHours(1), false, ZoneOffset.UTC)),
                                            hit(createSeries(start, start.plusHours(1), false, ZoneOffset.UTC)),
                                            hit(createSeries(start, start.plusHours(1), false, ZoneOffset.UTC)));
    when(searchConnector.search(any())).thenAnswer(invocation -> {
      AgendaEventSearchFilter asked = invocation.getArgument(0);
      return index.stream().skip(asked.getOffset()).limit(asked.getLimit()).toList();
    });

    assertEquals(List.of(index.get(1).getId(), index.get(2).getId()),
                 searchingEventService.search(filterOf(organiserId, null, 2)).stream().map(EventSearchResult::getId).toList());
    assertEquals(3, searchingEventService.search(filterOf(organiserId, null, 10)).size());

    // An index that gives a meeting again: it is told once
    doReturn(index.subList(0, 2), index.subList(1, 3)).when(searchConnector).search(any());
    assertEquals(List.of(index.get(1).getId(), index.get(2).getId()),
                 searchingEventService.search(filterOf(organiserId, null, 2)).stream().map(EventSearchResult::getId).toList());
  }

  /**
   * Several series left out in a row don't leave the first page short: whole
   * pages of the index are read, and no more than the page needs is shown.
   * Mutants: only the missing count asked for; the limit passed.
   *
   * @throws Exception when an event can't be created or cancelled
   */
  @Test
  public void aSearchCompletesItsFirstPagePastSeveralSeriesLeftOut() throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event cancelled = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC);
    for (ZonedDateTime date : occurrenceIds(cancelled.getId())) {
      cancel(cancelled, date, organiserId);
    }
    Event first = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC);
    Event second = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC);
    Event third = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC);
    List<Event> index = List.of(cancelled, first, cancelled, cancelled, cancelled, cancelled, second, third);
    when(searchConnector.search(any())).thenAnswer(invocation -> {
      AgendaEventSearchFilter asked = invocation.getArgument(0);
      return index.stream().skip(asked.getOffset()).limit(asked.getLimit()).map(AgendaEventMcpToolServicesTest::hit).toList();
    });

    assertEquals(List.of(first.getId(), second.getId()),
                 searchingEventService.search(filterOf(organiserId, null, 2)).stream().map(EventSearchResult::getId).toList());
  }

  /**
   * A search reads the stored dates of all the series it found in one
   * statement, and the attendees of the dates it shows in another.
   * Mutants: the stored dates read per series; the attendees read per series.
   *
   * @throws Exception when an event can't be created or stored
   */
  @Test
  public void aSearchReadsTheDatesOfItsSeriesAtOnce() throws Exception {
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    List<EventSearchResult> index = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      Event series = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC, testuser1Identity, testuser2Identity);
      agendaEventService.saveEventExceptionalOccurrence(series.getId(), occurrenceIds(series.getId()).get(0));
      index.add(hit(series));
    }

    AgendaEventSearchFilter filter = filterOf(Long.parseLong(testuser1Identity.getId()), null, 10);
    when(searchConnector.search(any())).thenReturn(index);
    restartTransaction();
    searchingEventService.search(filter);
    restartTransaction();
    RecordingStatementInspector.start();
    List<EventSearchResult> found = searchingEventService.search(filter);
    List<String> statements = RecordingStatementInspector.stop().stream().map(statement -> statement.sql().toUpperCase()).toList();

    assertEquals(4, found.size());
    assertEquals(statements.toString(), 2, statements.size());
    assertEquals(1, statements.stream().filter(sql -> sql.contains("EXO_AGENDA_ATTENDEE ")).count());
  }

  /**
   * The dates its reader may not see are counted for the whole search: past
   * the limit, a series whose next date is refused is left out, and one whose
   * next date is the reader's is still shown.
   * Mutants: the limit counted per series, or per page of the index; the limit
   * ending the search; a series the index gives twice counted twice.
   *
   * @throws Exception when an event can't be created, stored or changed
   */
  @Test
  public void aSearchPassesALimitedNumberOfRefusedDates() throws Exception {
    long readerId = Long.parseLong(testuser5Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event first = seriesWithoutReaderOnItsFirstDates(start, 15);
    Event second = seriesWithoutReaderOnItsFirstDates(start, 15);
    Event theirs = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC, testuser1Identity, testuser5Identity);
    when(searchConnector.search(any())).thenReturn(List.of(hit(first), hit(second), hit(theirs)));

    List<EventSearchResult> found = searchingEventService.search(filterOf(readerId, null, 10));

    assertEquals(List.of(first.getId(), theirs.getId()), found.stream().map(EventSearchResult::getId).toList());
    assertEquals(start.plusDays(15).toInstant(), found.get(0).getStart().toInstant());

    // The same dates, refused over two pages of the index
    List<Event> index = List.of(first, cancelledSeries(start), second, theirs);
    when(searchConnector.search(any())).thenAnswer(invocation -> {
      AgendaEventSearchFilter asked = invocation.getArgument(0);
      return index.stream().skip(asked.getOffset()).limit(asked.getLimit()).map(AgendaEventMcpToolServicesTest::hit).toList();
    });
    assertEquals(List.of(first.getId(), theirs.getId()),
                 searchingEventService.search(filterOf(readerId, null, 2)).stream().map(EventSearchResult::getId).toList());

    // A series given twice: five more refused dates are still passed over
    Event third = seriesWithoutReaderOnItsFirstDates(start, 5);
    doReturn(List.of(hit(first), hit(first), hit(third))).when(searchConnector).search(any());
    assertEquals(List.of(first.getId(), third.getId()),
                 searchingEventService.search(filterOf(readerId, null, 10)).stream().map(EventSearchResult::getId).toList());
  }

  /**
   * @param start the start of the first date
   * @return a series whose dates are all cancelled
   * @throws Exception when it can't be created or cancelled
   */
  private Event cancelledSeries(ZonedDateTime start) throws Exception {
    Event cancelled = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC);
    for (ZonedDateTime date : occurrenceIds(cancelled.getId())) {
      cancel(cancelled, date, Long.parseLong(testuser1Identity.getId()));
    }
    return cancelled;
  }

  /**
   * @param start the start of the first date
   * @param dates how many first dates {@code testuser5} is taken out of
   * @return a daily series of twenty dates {@code testuser5} is invited to
   * @throws Exception when it can't be created, stored or changed
   */
  private Event seriesWithoutReaderOnItsFirstDates(ZonedDateTime start, int dates) throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setTimeZoneId(ZoneOffset.UTC);
    event.getRecurrence().setUntil(start.toLocalDate().plusDays(19));
    Event series = createEvent(event, organiserId, testuser1Identity, testuser5Identity);
    for (int day = 0; day < dates; day++) {
      Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), start.plusDays(day));
      agendaEventAttendeeService.saveEventAttendees(agendaEventService.getEventById(row.getId()),
                                                    List.of(new EventAttendee(0,
                                                                              row.getId(),
                                                                              organiserId,
                                                                              EventAttendeeResponse.ACCEPTED)),
                                                    organiserId,
                                                    false,
                                                    false,
                                                    new AgendaEventModification(row.getId(),
                                                                                row.getCalendarId(),
                                                                                organiserId,
                                                                                new HashSet<>()));
    }
    return series;
  }

  /**
   * The date shown brings its own call link, and the words that matched, which
   * quote the series, are not told of a date whose place is another one.
   * Mutants: the link of the series; the excerpts kept.
   *
   * @throws Exception when an event can't be created, stored or changed
   */
  @Test
  public void aSearchTellsTheCallAndThePlaceOfTheShownDate() throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event series = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC);
    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), occurrenceIds(series.getId()).get(0));
    agendaEventService.updateEventFields(row.getId(), Map.of("location", List.of("Room B")), false, false, organiserId);
    agendaEventConferenceService.saveEventConferences(row.getId(),
                                                      List.of(new EventConference(0,
                                                                                  row.getId(),
                                                                                  "webrtc",
                                                                                  "https://call.example/that-date",
                                                                                  null,
                                                                                  null,
                                                                                  null)));

    AgendaEventModel found = searchSeries(series);
    assertEquals("Room B", found.getLocation());
    assertEquals("https://call.example/that-date", found.getConferenceUrl());

    EventSearchResult hit = hit(series);
    hit.setExcerpts(List.of("in <em>Room A</em>"));
    when(searchConnector.search(any())).thenReturn(List.of(hit));
    assertTrue(searchingEventService.search(filterOf(organiserId, null, 10)).get(0).getExcerpts().isEmpty());
  }

  /**
   * @param readerId the identity of who searches
   * @param ownerIds the owners of the calendars searched, null for all
   * @param limit the most results
   * @return the first page of that search
   */
  private static AgendaEventSearchFilter filterOf(long readerId, List<Long> ownerIds, int limit) {
    return new AgendaEventSearchFilter(readerId, ZoneOffset.UTC, "eventSummary", ownerIds, null, null, 0, limit);
  }

  /**
   * @param series the one series the search's index finds
   * @return what the tool gives of it to the current user
   */
  private AgendaEventModel searchSeries(Event series) {
    when(searchConnector.search(any())).thenReturn(List.of(hit(series)));
    List<AgendaEventModel> found = tool.searchAgendaEvents("eventSummary", null, null, null);
    assertEquals(1, found.size());
    return found.get(0);
  }

  /**
   * @param event an event the tool gave
   * @return when it starts
   */
  private static Instant startOf(AgendaEventModel event) {
    return AgendaDateUtils.parseRFC3339ToZonedDateTime(event.getStart(), ZoneOffset.UTC).toInstant();
  }

  /**
   * Moves the row of a date, for an hour.
   *
   * @param row the row
   * @param start its new start
   * @param modifierId who moves it
   * @throws Exception when it can't be moved
   */
  private void move(Event row, ZonedDateTime start, long modifierId) throws Exception {
    agendaEventService.updateEventFields(row.getId(),
                                         Map.of("start", List.of(format(start)), "end", List.of(format(start.plusHours(1)))),
                                         false,
                                         false,
                                         modifierId);
  }

  /**
   * Cancels one date of a series, as the agenda page does.
   *
   * @param series the series
   * @param date its date
   * @param modifierId who cancels it
   * @throws Exception when it can't be cancelled
   */
  private void cancel(Event series, ZonedDateTime date, long modifierId) throws Exception {
    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), date);
    agendaEventService.updateEventFields(row.getId(), Map.of("status", List.of("CANCELLED")), false, false, modifierId);
  }

  /**
   * @param event a stored event
   * @return it as the search's index gives it
   */
  private static EventSearchResult hit(Event event) {
    EventSearchResult hit = new EventSearchResult();
    hit.setId(event.getId());
    hit.setCalendarId(event.getCalendarId());
    hit.setCreatorId(event.getCreatorId());
    hit.setSummary(event.getSummary());
    hit.setStart(event.getStart());
    hit.setEnd(event.getEnd());
    hit.setTimeZoneId(ZoneOffset.UTC);
    hit.setRecurrent(event.getRecurrence() != null);
    return hit;
  }

  /**
   * Creates a busy series of three daily dates.
   *
   * @param start the start of its first date
   * @param end the end of its first date
   * @param allDay whether it lasts all day
   * @param zone its time zone
   * @param attendees who is invited
   * @return the created series
   * @throws Exception when it can't be created
   */
  private Event createSeries(ZonedDateTime start,
                             ZonedDateTime end,
                             boolean allDay,
                             ZoneId zone,
                             Identity... attendees) throws Exception {
    Event series = newEventInstance(start, end, allDay);
    series.setTimeZoneId(zone);
    series.setAvailability(EventAvailability.BUSY);
    return createEvent(series, Long.parseLong(testuser1Identity.getId()), attendees);
  }

  /**
   * @param from the start of the window
   * @param to its end
   * @return what the tool lists there for the current user, by start
   * @throws Exception when it can't be listed
   */
  private List<AgendaEventModel> list(ZonedDateTime from, ZonedDateTime to) throws Exception {
    return tool.getAgendaEvents(format(from), format(to), null, null)
               .getEvents()
               .stream()
               .sorted(Comparator.comparing(AgendaEventModel::getStart))
               .toList();
  }

  /**
   * @param date a moment
   * @return it as the assistant gives it
   */
  private static String format(ZonedDateTime date) {
    return date.withZoneSameInstant(ZoneOffset.UTC).format(AgendaDateUtils.RFC_3339_FORMATTER);
  }

  /**
   * @param seriesId a series
   * @param date one of its dates
   * @return the whole address that opens that date
   */
  private static String dateLink(long seriesId, ZonedDateTime date) {
    return AGENDA_PAGE + "parentId=" + seriesId + "&occurrenceId="
        + DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").format(date.withZoneSameInstant(ZoneOffset.UTC));
  }

  /**
   * Opens a date from its link, as the agenda page does.
   *
   * @param link the address of a date of a series
   * @param userId the identity of who opens it
   * @return the start of the date that opens
   * @throws Exception when it can't be opened
   */
  private ZonedDateTime openedStart(String link, long userId) throws Exception {
    String[] parameters = link.substring(AGENDA_PAGE.length()).split("&");
    long seriesId = Long.parseLong(parameters[0].substring("parentId=".length()));
    ZonedDateTime date = AgendaDateUtils.parseRFC3339ToZonedDateTime(parameters[1].substring("occurrenceId=".length()),
                                                                     ZoneOffset.UTC);
    Event opened = agendaEventService.getEventOccurrence(seriesId, date, ZoneOffset.UTC, userId);
    assertNotNull("the date opens", opened);
    return opened.getStart();
  }

  /**
   * Creates an open event of the space calendar, in three days, with a
   * capacity limit, testuser4 and testuser5 invited.
   *
   * @param capacity its number of seats
   * @return its identifier
   * @throws Exception when it can't be created
   */
  private long createLimitedEvent(int capacity) throws Exception {
    ZonedDateTime start = getDate().withZoneSameInstant(ZoneOffset.UTC).plusDays(3);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setRecurrence(null);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(true);
    event.setCapacity(capacity);
    return createEvent(event, Long.parseLong(testuser1Identity.getId()), testuser4Identity, testuser5Identity).getId();
  }

  /**
   * The listing reads the attendees and the conferences of its events once,
   * whatever their number, and answers what reading event by event answers: the
   * dates of a series with the answer of each, a masked event with nothing.
   * Mutant: a read per event, or a masked event's conference read for the list.
   *
   * @throws Exception when the events can't be created or listed
   */
  @Test
  public void theListingReadsItsAttendeesAndConferencesOnce() throws Exception {
    ZonedDateTime firstDay = getDate().withZoneSameInstant(ZoneOffset.UTC).plusDays(3);
    long maskedId = listedEvent(firstDay, 0).getId();
    listedSeries(firstDay);
    AgendaEventService eventService = mock(AgendaEventService.class, AdditionalAnswers.delegatesTo(agendaEventService));
    AgendaEventAttendeeService attendeeService = mock(AgendaEventAttendeeService.class,
                                                      AdditionalAnswers.delegatesTo(agendaEventAttendeeService));
    AgendaEventConferenceService conferenceService = mock(AgendaEventConferenceService.class,
                                                          AdditionalAnswers.delegatesTo(agendaEventConferenceService));
    doAnswer(invocation -> withMasked(agendaEventService.getEvents((EventFilter) invocation.getArgument(0),
                                                                   invocation.getArgument(1),
                                                                   invocation.getArgument(2),
                                                                   invocation.getArgument(3)),
                                      maskedId)).when(eventService).getEvents(any(), any(), anyLong(), any());
    AgendaEventMcpTool listing = toolOn(eventService, attendeeService, conferenceService);
    String from = firstDay.minusHours(1).format(AgendaDateUtils.RFC_3339_FORMATTER);
    String to = firstDay.plusDays(2).plusHours(5).format(AgendaDateUtils.RFC_3339_FORMATTER);
    actAs(testuser1Identity);
    long fewReads = reads(() -> listing.getAgendaEvents(from, to, null, 100));

    for (int i = 1; i < 5; i++) {
      listedEvent(firstDay, i);
    }
    assertEquals(fewReads, reads(() -> listing.getAgendaEvents(from, to, null, 100)));
    clearInvocations(attendeeService, conferenceService);
    List<AgendaEventModel> answered = listing.getAgendaEvents(from, to, null, 100).getEvents();
    verify(attendeeService, never()).getEventAttendees(anyLong());
    verify(conferenceService, never()).getEventConferences(anyLong());

    // One by one: the service hands back no attendee and the conferences read
    // for the list are withheld, so the tool reads each event
    doAnswer(invocation -> withMasked(agendaEventService.getEvents((EventFilter) invocation.getArgument(0),
                                                                   invocation.getArgument(1),
                                                                   (long) invocation.getArgument(2)),
                                      maskedId)).when(eventService).getEvents(any(), any(), anyLong(), any());
    doReturn(Map.of()).when(conferenceService).getEventConferencesByEventIds(any());
    assertEquals(listing.getAgendaEvents(from, to, null, 100).getEvents(), answered);
    verify(conferenceService, atLeast(answered.size() - 1)).getEventConferences(anyLong());

    assertTrue("the series gives several dates", answered.stream().filter(event -> event.getId() == 0).count() > 1);
    for (AgendaEventModel event : answered) {
      if (event.getId() == maskedId) {
        assertTrue(event.getAttendees().isEmpty());
        assertNull(event.getConferenceUrl());
      } else {
        assertEquals(2, event.getAttendees().size());
        assertNotNull(event.getConferenceUrl());
      }
    }
  }

  /**
   * The search reads the attendees and the conferences of the hits it returns
   * once, and none for a hit left out of the window or masked.
   * Mutant: a read per hit, or a read before the hits are filtered.
   *
   * @throws Exception when the events can't be created or searched
   */
  @Test
  public void theSearchReadsItsAttendeesAndConferencesOnce() throws Exception {
    ZonedDateTime firstDay = getDate().withZoneSameInstant(ZoneOffset.UTC).plusDays(3);
    List<EventSearchResult> hits = new ArrayList<>();
    Event shown = listedEvent(firstDay, 0);
    Event maskedEvent = listedEvent(firstDay, 1);
    Event later = listedEvent(firstDay.plusDays(20), 2);
    hits.add(hit(shown));
    EventSearchResult maskedHit = hit(maskedEvent);
    maskedHit.setMasked(true);
    hits.add(maskedHit);
    hits.add(hit(later));
    AgendaEventService eventService = mock(AgendaEventService.class, AdditionalAnswers.delegatesTo(agendaEventService));
    AgendaEventAttendeeService attendeeService = mock(AgendaEventAttendeeService.class,
                                                      AdditionalAnswers.delegatesTo(agendaEventAttendeeService));
    AgendaEventConferenceService conferenceService = mock(AgendaEventConferenceService.class,
                                                          AdditionalAnswers.delegatesTo(agendaEventConferenceService));
    doReturn(hits).when(eventService).search(any());
    AgendaEventMcpTool search = toolOn(eventService, attendeeService, conferenceService);
    String to = firstDay.plusDays(2).format(AgendaDateUtils.RFC_3339_FORMATTER);
    actAs(testuser1Identity);
    long fewReads = reads(() -> search.searchAgendaEvents("x", null, to, null));
    for (int i = 3; i < 7; i++) {
      hits.add(hit(listedEvent(firstDay, i)));
    }
    // A series begun some days ago: its organiser's current answer is the one given from its second date
    EventSearchResult seriesHit = hit(listedSeries(firstDay.minusDays(6)));
    seriesHit.setRecurrent(true);
    hits.add(seriesHit);

    assertEquals(fewReads, reads(() -> search.searchAgendaEvents("x", null, to, null)));
    clearInvocations(attendeeService, conferenceService);
    List<AgendaEventModel> answered = search.searchAgendaEvents("x", null, to, null);
    List<Long> readIds = answered.stream()
                                 .map(AgendaEventModel::getId)
                                 .filter(id -> id != maskedEvent.getId())
                                 .toList();
    verify(attendeeService).getEventAttendeesByEventIds(readIds);
    verify(conferenceService).getEventConferencesByEventIds(readIds);
    verify(attendeeService, never()).getEventAttendees(anyLong());
    verify(attendeeService, never()).getSeriesAttendees(anyLong());
    verify(conferenceService, never()).getEventConferences(anyLong());
    assertEquals("each participant of a series is listed once", 2, answered.get(6).getAttendees().size());
    assertEquals(EventAttendeeResponse.ACCEPTED, answered.get(6).getUserAnswer());

    doReturn(Map.of()).when(attendeeService).getEventAttendeesByEventIds(any());
    doReturn(Map.of()).when(conferenceService).getEventConferencesByEventIds(any());
    assertEquals(search.searchAgendaEvents("x", null, to, null), answered);
    assertEquals(7, answered.size());
    assertTrue(answered.get(1).getAttendees().isEmpty());
    assertNull(answered.get(1).getConferenceUrl());
  }

  /**
   * A series found by a search whose next date has its own participants and its
   * own link is told with those, read once with the ones of the other hits: a
   * series told by a date that has no row, and a single meeting.
   * Mutants: the attendees or the conferences read once by the series instead
   * of its date; the attendees or the conference told from the series.
   *
   * @throws Exception when an event can't be created, changed or searched
   */
  @Test
  public void theSearchReadsOnceTheParticipantsOfTheDatesItShows() throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(40).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event changed = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC, testuser1Identity, testuser2Identity);
    Event plain = createSeries(start, start.plusHours(1), false, ZoneOffset.UTC, testuser1Identity, testuser2Identity);
    Event single = listedEvent(start, 0);
    Event row = agendaEventService.saveEventExceptionalOccurrence(changed.getId(), occurrenceIds(changed.getId()).get(0));
    agendaEventAttendeeService.saveEventAttendees(agendaEventService.getEventById(row.getId()),
                                                  List.of(new EventAttendee(0, row.getId(), organiserId, EventAttendeeResponse.ACCEPTED),
                                                          new EventAttendee(0,
                                                                            row.getId(),
                                                                            Long.parseLong(testuser5Identity.getId()),
                                                                            EventAttendeeResponse.NEEDS_ACTION)),
                                                  organiserId,
                                                  false,
                                                  false,
                                                  new AgendaEventModification(row.getId(), row.getCalendarId(), organiserId, new HashSet<>()));
    agendaEventConferenceService.saveEventConferences(row.getId(),
                                                      List.of(new EventConference(0, row.getId(), "webrtc", "own_uri", null, null, null)));
    when(searchConnector.search(any())).thenReturn(List.of(hit(changed), hit(plain), hit(single)));
    // The tool's own readers, apart from the ones the search itself asks
    AgendaEventAttendeeService toolAttendees = mock(AgendaEventAttendeeService.class,
                                                    AdditionalAnswers.delegatesTo(agendaEventAttendeeService));
    AgendaEventConferenceService toolConferences = mock(AgendaEventConferenceService.class,
                                                        AdditionalAnswers.delegatesTo(agendaEventConferenceService));

    List<AgendaEventModel> found = toolOn(searchingEventService, toolAttendees, toolConferences).searchAgendaEvents("x", null, null, null);

    assertEquals(3, found.size());
    assertEquals(Set.of(testuser1Identity.getRemoteId(), testuser5Identity.getRemoteId()), userNames(found.get(0)));
    assertEquals("own_uri", found.get(0).getConferenceUrl());
    for (AgendaEventModel other : found.subList(1, 3)) {
      assertEquals(Set.of(testuser1Identity.getRemoteId(), testuser2Identity.getRemoteId()), userNames(other));
      assertEquals("conf_uri", other.getConferenceUrl());
    }
    List<Long> readIds = List.of(row.getId(), plain.getId(), single.getId());
    verify(toolAttendees).getEventAttendeesByEventIds(readIds);
    verify(toolConferences).getEventConferencesByEventIds(readIds);
    verify(toolAttendees, never()).getEventAttendees(anyLong());
    verify(toolAttendees, never()).getSeriesAttendees(anyLong());
    verify(toolConferences, never()).getEventConferences(anyLong());
  }

  /**
   * @param event an event the tool tells
   * @return the user names of those who take part in it
   */
  private static Set<String> userNames(AgendaEventModel event) {
    return event.getAttendees().stream().map(attendee -> attendee.getUser().getUsername()).collect(Collectors.toSet());
  }

  private Event listedEvent(ZonedDateTime day, int index) throws Exception {
    Event event = newEventInstance(day.plusMinutes(index), day.plusMinutes(index + 30), false);
    event.setRecurrence(null);
    long organiserId = Long.parseLong(testuser1Identity.getId());
    return agendaEventService.getEventById(createEvent(event,
                                                       organiserId,
                                                       testuser1Identity,
                                                       testuser2Identity).getId());
  }

  /** A daily series whose organiser answered anew from its second date */
  private Event listedSeries(ZonedDateTime firstDay) throws Exception {
    long organiserId = Long.parseLong(testuser1Identity.getId());
    ZonedDateTime start = firstDay.plusHours(2);
    Event series = newEventInstance(start, start.plusMinutes(30), false);
    long seriesId = createEvent(series, organiserId, testuser1Identity, testuser2Identity).getId();
    List<ZonedDateTime> dates = occurrenceIds(seriesId);
    agendaEventAttendeeService.sendEventResponse(seriesId, organiserId, EventAttendeeResponse.TENTATIVE);
    agendaEventAttendeeService.sendUpcomingEventResponse(seriesId,
                                                         dates.get(1),
                                                         organiserId,
                                                         EventAttendeeResponse.ACCEPTED);
    return agendaEventService.getEventById(seriesId);
  }

  private static List<Event> withMasked(List<Event> events, long maskedId) {
    events.stream().filter(event -> event.getId() == maskedId).forEach(event -> {
      event.setVisibility(EventVisibility.PRIVATE);
      Utils.maskForAccess(event, EventAccess.SHARED);
    });
    return events;
  }

  /**
   * @return how many statements of a call, on a warm cache, name the attendee
   *         or the conference table
   */
  private long reads(Callable<?> call) throws Exception {
    restartTransaction();
    call.call();
    restartTransaction();
    RecordingStatementInspector.start();
    call.call();
    return RecordingStatementInspector.stop()
                                      .stream()
                                      .map(statement -> statement.sql().toUpperCase())
                                      .filter(sql -> sql.contains("EXO_AGENDA_ATTENDEE ")
                                          || sql.contains("EXO_AGENDA_CONFERENCE "))
                                      .count();
  }

  private List<ZonedDateTime> occurrenceIds(long seriesId) {
    Event stored = agendaEventService.getEventById(seriesId);
    ZonedDateTime start = stored.getStart();
    return agendaEventService.getEventOccurrencesInPeriod(stored, start.minusDays(1), start.plusDays(5), stored.getTimeZoneId(), 0)
                             .stream()
                             .map(occurrence -> occurrence.getOccurrence().getId())
                             .toList();
  }

}
