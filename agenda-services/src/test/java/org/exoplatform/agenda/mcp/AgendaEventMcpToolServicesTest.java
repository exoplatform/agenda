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
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.AdditionalAnswers;

import org.exoplatform.agenda.constant.EventAccess;
import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventVisibility;
import org.exoplatform.agenda.mcp.model.AgendaEventAttendeeModel;
import org.exoplatform.agenda.mcp.model.AgendaEventModel;
import org.exoplatform.agenda.model.AvailabilityConflicts;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.model.EventFilter;
import org.exoplatform.agenda.model.EventSearchResult;
import org.exoplatform.agenda.model.RemoteEvent;
import org.exoplatform.agenda.service.AgendaAvailabilityService;
import org.exoplatform.agenda.service.AgendaEventAttendeeService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.agenda.service.AgendaScheduleConflictService;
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

import io.meeds.portal.permlink.service.PermanentLinkService;
import io.meeds.social.translation.service.TranslationService;

/**
 * The assistant's agenda tool on the real agenda services: what its writes
 * keep, and what its reads show, against the rows the services store.
 */
public class AgendaEventMcpToolServicesTest extends BaseAgendaEventTest {

  private AgendaEventMcpTool        tool;

  private AgendaAvailabilityService toolAvailability;

  private UserACL                   toolUserAcl;

  private UserPortalConfigService   toolPortalConfig;

  /**
   * Builds the tool on the container's agenda services, as the current user
   * {@code testuser1}; the access checks and the availability report, which
   * this test does not cover, are stubbed.
   */
  @Before
  public void setUpTool() {
    ConversationState.setCurrent(new ConversationState(new org.exoplatform.services.security.Identity(testuser1Identity.getRemoteId())));
    UserACL userAcl = mock(UserACL.class);
    when(userAcl.hasEditPermission(any(), any(), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(userAcl.hasAccessPermission(any(), any(), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    AgendaAvailabilityService availabilityService = mock(AgendaAvailabilityService.class);
    when(availabilityService.getConflicts(any(), any(), any(), anyLong())).thenReturn(new AvailabilityConflicts(Collections.emptyList(),
                                                                                                              Collections.emptyList()));
    // The model built for the answer links each user to the default site
    UserPortalConfigService portalConfigService = mock(UserPortalConfigService.class);
    PortalConfig defaultSite = mock(PortalConfig.class);
    when(defaultSite.getName()).thenReturn("dw");
    when(portalConfigService.getDefaultSite(any())).thenReturn(defaultSite);
    toolAvailability = availabilityService;
    toolUserAcl = userAcl;
    toolPortalConfig = portalConfigService;
    tool = toolOn(agendaEventService, agendaEventAttendeeService, agendaEventConferenceService);
  }

  private AgendaEventMcpTool toolOn(AgendaEventService eventService,
                                    AgendaEventAttendeeService attendeeService,
                                    AgendaEventConferenceService conferenceService) {
    return new AgendaEventMcpTool(agendaCalendarService,
                                  eventService,
                                  toolAvailability,
                                  mock(AgendaScheduleConflictService.class),
                                  conferenceService,
                                  attendeeService,
                                  agendaEventDatePollService,
                                  agendaEventReminderService,
                                  agendaRemoteEventService,
                                  agendaUserSettingsService,
                                  toolPortalConfig,
                                  mock(ProfilePropertyService.class),
                                  mock(PermanentLinkService.class),
                                  mock(TranslationService.class),
                                  identityManager,
                                  spaceService,
                                  toolUserAcl);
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

    assertNotNull(tool.updateAgendaEvent(eventId, null, null, null, null, null, "WEEKLY", 1, null, 3, false));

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

  private static EventSearchResult hit(Event event) {
    EventSearchResult hit = new EventSearchResult();
    hit.setId(event.getId());
    hit.setCalendarId(event.getCalendarId());
    hit.setStart(event.getStart());
    hit.setEnd(event.getEnd());
    hit.setTimeZoneId(ZoneOffset.UTC);
    return hit;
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
