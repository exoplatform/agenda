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
package org.exoplatform.agenda.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.ListResourceBundle;
import java.util.ResourceBundle;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.exception.AgendaExceptionType;
import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventResponseOutcome;
import org.exoplatform.agenda.rest.model.EventEntity;
import org.exoplatform.agenda.rest.model.EventResponseOutcomeEntity;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.rest.model.CalendarEntity;
import org.exoplatform.agenda.service.AgendaCalendarService;
import org.exoplatform.agenda.service.AgendaEventAttendeeService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventDatePollService;
import org.exoplatform.agenda.service.AgendaEventReminderService;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.agenda.service.AgendaRemoteEventService;
import org.exoplatform.agenda.util.RestUtils;
import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.agenda.util.ConferenceLinkSchemeTest;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.container.PortalContainer;
import org.exoplatform.services.resources.ResourceBundleService;
import org.exoplatform.portal.config.UserPortalConfigService;
import org.exoplatform.services.security.ConversationState;
import org.exoplatform.services.security.IdentityConstants;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.rest.entity.IdentityEntity;

import org.exoplatform.services.rest.impl.MultivaluedMapImpl;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.MultivaluedMap;
import javax.ws.rs.core.Response;

/**
 * Pins the status contract of {@code PATCH /v1/agenda/events/{id}}, realigned
 * on the platform REST contract by eXIP 7.3.0.20 (EXO-89478): a caller who may
 * not edit the event gets 403 (was 401) and a refused field or value gets 400
 * with the message code in the body (was 500 through the generic catch).
 * <p>
 * The mapping lives in ordered catch blocks, which no service-level test can
 * see: a reordering, or a broader catch inserted above them, restores the old
 * answers with every other test still green.
 * <p>
 * Also pins the pre-check of {@code GET /v1/agenda/events/{id}/response/send}
 * (EXO-89479): it asks the Service for the answer right, so a viewer of an
 * open event gets through, and a refused caller is stopped before the
 * occurrence branch writes anything.
 * <p>
 * Since the Architects Lead's round 3 (2026-09-21) the two response endpoints
 * and the occurrence read answer a refusal with 403 and a fixed body, like the
 * PATCH of the same resource (they answered 401 with the exception message,
 * which carries the caller's identity). Pinned here as well.
 * <p>
 * The move of a split's customised dates
 * ({@code POST /v1/agenda/events/{id}/exceptionalOccurrences/move}, finding 14
 * of the integration review) answers under the same contract: 403, 400 with
 * the code, 404, and the identifiers kept on success.
 * <p>
 * The creation and the update of an event answer a web conference link that
 * runs a script (EXO-91510) with 400 and its message code.
 */
class AgendaEventRestTest {

  private static final String        USERNAME         = "testuser1";

  private static final long          USER_IDENTITY_ID = 5L;

  private static final long          EVENT_ID         = 42L;

  private static final long          CALENDAR_ID      = 7L;

  private AgendaEventService         agendaEventService;

  private AgendaEventAttendeeService attendeeService;

  private AgendaCalendarService      agendaCalendarService;

  private IdentityManager            identityManager;

  private AgendaEventRest            eventRest;

  @BeforeEach
  void setUp() {
    identityManager = Mockito.mock(IdentityManager.class);
    agendaEventService = Mockito.mock(AgendaEventService.class);
    attendeeService = Mockito.mock(AgendaEventAttendeeService.class);
    agendaCalendarService = Mockito.mock(AgendaCalendarService.class);
    // The resource resolves its caller from the conversation state, as every
    // real request does
    ConversationState.setCurrent(new ConversationState(new org.exoplatform.services.security.Identity(USERNAME)));
    Identity userIdentity = Mockito.mock(Identity.class);
    when(userIdentity.getId()).thenReturn(String.valueOf(USER_IDENTITY_ID));
    when(identityManager.getOrCreateIdentity(OrganizationIdentityProvider.NAME, USERNAME)).thenReturn(userIdentity);
    eventRest = new AgendaEventRest(identityManager,
                                    Mockito.mock(UserPortalConfigService.class),
                                    agendaCalendarService,
                                    agendaEventService,
                                    Mockito.mock(AgendaEventConferenceService.class),
                                    Mockito.mock(AgendaRemoteEventService.class),
                                    Mockito.mock(AgendaEventDatePollService.class),
                                    Mockito.mock(AgendaEventReminderService.class),
                                    attendeeService,
                                    Mockito.mock(PortalContainer.class));
  }

  @AfterEach
  void tearDown() {
    ConversationState.setCurrent(null);
  }

  @Test
  void aCallerWithoutTheEditRightGetsForbidden() throws Exception {
    when(agendaEventService.getEventById(eq(EVENT_ID), any(), anyLong())).thenReturn(new Event());
    Mockito.doThrow(new IllegalAccessException("not allowed"))
           .when(agendaEventService)
           .updateEventFields(eq(EVENT_ID), any(), anyBoolean(), anyBoolean(), anyBoolean(), anyLong());

    Response response = patch(fields("open", "true"));

    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
  }

  @Test
  void aRefusedFieldOrValueGetsBadRequestWithItsMessageCode() throws Exception {
    when(agendaEventService.getEventById(eq(EVENT_ID), any(), anyLong())).thenReturn(new Event());
    Mockito.doThrow(new IllegalArgumentException("agenda.openEvent.notAllowed"))
           .when(agendaEventService)
           .updateEventFields(eq(EVENT_ID), any(), anyBoolean(), anyBoolean(), anyBoolean(), anyLong());

    Response response = patch(fields("open", "true"));

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    assertEquals("agenda.openEvent.notAllowed", response.getEntity());
  }

  @Test
  void aPatchCarriesTheClosingConfirmationToTheService() throws Exception {
    when(agendaEventService.getEventById(eq(EVENT_ID), any(), anyLong())).thenReturn(new Event());

    eventRest.updateEventFields(EVENT_ID, false, false, null, true, fields("open", "false"));

    Mockito.verify(agendaEventService)
           .updateEventFields(eq(EVENT_ID), any(), eq(false), eq(false), eq(true), eq(USER_IDENTITY_ID));
  }

  @Test
  void anUnknownEventGetsNotFound() throws Exception {
    when(agendaEventService.getEventById(eq(EVENT_ID), any(), anyLong())).thenReturn(null);

    Response response = patch(fields("open", "true"));

    assertEquals(Response.Status.NOT_FOUND.getStatusCode(), response.getStatus());
  }

  @Test
  void anEmptyFieldSetGetsBadRequest() {
    Response response = patch(new MultivaluedMapImpl());

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void aViewerOfAnOpenEventAnswersThroughTheLink() throws Exception {
    Event event = new Event();
    when(agendaEventService.getEventById(EVENT_ID)).thenReturn(event);
    when(attendeeService.canRespondToEvent(event, USER_IDENTITY_ID)).thenReturn(true);
    // isEventAttendee stays unstubbed, false: the caller is a self-registrant
    when(attendeeService.sendEventResponse(EVENT_ID, null, USER_IDENTITY_ID, EventAttendeeResponse.ACCEPTED, true))
      .thenReturn(new EventResponseOutcome(EventAttendeeResponse.ACCEPTED, null));

    Response response = eventRest.sendEventResponse(null, EVENT_ID, null, "ACCEPTED", false, null, false);

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals(MediaType.APPLICATION_JSON, String.valueOf(response.getMetadata().getFirst("Content-Type")));
    assertEquals(new EventResponseOutcomeEntity(EventAttendeeResponse.ACCEPTED, null), response.getEntity());
  }

  /**
   * An answer from a date on returns the answer stored at that date, which is
   * not always the one sent (a place on the waiting list asked for is a seat
   * where one is free), and the first date it left waiting, in RFC 3339.
   */
  @Test
  void anAnswerFromADateReturnsTheAnswerStoredAndTheFirstDateItLeftWaiting() throws Exception {
    Event event = new Event();
    when(agendaEventService.getEventById(EVENT_ID)).thenReturn(event);
    when(attendeeService.canRespondToEvent(event, USER_IDENTITY_ID)).thenReturn(true);
    ZonedDateTime date = ZonedDateTime.of(2026, 9, 18, 8, 0, 0, 0, ZoneOffset.UTC);
    when(attendeeService.sendUpcomingEventResponse(EVENT_ID, date, USER_IDENTITY_ID, EventAttendeeResponse.WAITING, true))
      .thenReturn(new EventResponseOutcome(EventAttendeeResponse.ACCEPTED, date.plusDays(2)));

    Response response = eventRest.sendEventResponse(null, EVENT_ID, "2026-09-18T08:00:00.000Z", "WAITING", true, null, false);

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals(new EventResponseOutcomeEntity(EventAttendeeResponse.ACCEPTED, "2026-09-20T08:00:00.000Z"),
                 response.getEntity());
  }

  /**
   * An external attendee following a Yes link on a full date is told the
   * answer stored, a place on the waiting list, not the Yes they clicked.
   */
  @Test
  void aGuestWhoseYesWaitsIsToldSo() throws Exception {
    ConversationState.setCurrent(new ConversationState(new org.exoplatform.services.security.Identity(IdentityConstants.ANONIM)));
    Identity guest = Mockito.mock(Identity.class);
    when(guest.getId()).thenReturn(String.valueOf(USER_IDENTITY_ID));
    when(attendeeService.decryptUserIdentity(EVENT_ID, "token", EventAttendeeResponse.ACCEPTED)).thenReturn(guest);
    Event event = new Event();
    when(agendaEventService.getEventById(EVENT_ID)).thenReturn(event);
    when(attendeeService.canRespondToEvent(event, USER_IDENTITY_ID)).thenReturn(true);
    when(attendeeService.sendEventResponse(EVENT_ID, null, USER_IDENTITY_ID, EventAttendeeResponse.ACCEPTED, true))
      .thenReturn(new EventResponseOutcome(EventAttendeeResponse.WAITING, null));

    ResourceBundle bundle = new ListResourceBundle() {
      @Override
      protected Object[][] getContents() {
        return new Object[][] { { "agenda.guestResponse.recorded", "Your answer has been recorded: {0}" },
            { "agenda.accepted", "Accepted" }, { "agenda.waiting", "Waiting list" } };
      }
    };
    ResourceBundleService bundles = Mockito.mock(ResourceBundleService.class);
    when(bundles.getSharedResourceBundleNames()).thenReturn(new String[0]);
    when(bundles.getResourceBundle(any(String[].class), any())).thenReturn(bundle);
    Response response;
    try (MockedStatic<ExoContainerContext> container = Mockito.mockStatic(ExoContainerContext.class)) {
      container.when(() -> ExoContainerContext.getService(ResourceBundleService.class)).thenReturn(bundles);
      response = eventRest.sendEventResponse(null, EVENT_ID, null, "ACCEPTED", false, "token", true);
    }

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals(MediaType.TEXT_HTML, String.valueOf(response.getMetadata().getFirst("Content-Type")));
    String page = String.valueOf(response.getEntity());
    assertTrue(page.contains("Your answer has been recorded: Waiting list"), page);
  }

  @Test
  void aRefusedCallerLeavesNoExceptionalOccurrenceBehind() throws Exception {
    Event event = new Event();
    when(agendaEventService.getEventById(EVENT_ID)).thenReturn(event);
    when(attendeeService.canRespondToEvent(event, USER_IDENTITY_ID)).thenReturn(false);

    Response response = eventRest.sendEventResponse(null, EVENT_ID, "2026-09-18T08:00:00.000Z", "ACCEPTED", false, null, false);

    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
    assertEquals("Not allowed to answer this event", response.getEntity());
    Mockito.verify(agendaEventService, Mockito.never()).saveEventExceptionalOccurrence(anyLong(), any());
    Mockito.verify(attendeeService, Mockito.never()).sendEventResponse(anyLong(), anyLong(), any());
    Mockito.verify(attendeeService, Mockito.never()).sendEventResponse(anyLong(), any(), anyLong(), any(), anyBoolean());
  }

  /**
   * An answer to one date of a series goes to the Service with the date, a
   * place on the waiting list included, which asks for a seat as a Yes does:
   * the Service finds or creates the date's row under the lock of the
   * series, and the endpoint writes no row itself.
   */
  @Test
  void anAnswerToOneDateIsSentWithItsDateAndWritesNoRowHere() throws Exception {
    Event event = new Event();
    when(agendaEventService.getEventById(EVENT_ID)).thenReturn(event);
    when(attendeeService.canRespondToEvent(event, USER_IDENTITY_ID)).thenReturn(true);
    when(attendeeService.sendEventResponse(EVENT_ID,
                                           ZonedDateTime.of(2026, 9, 18, 8, 0, 0, 0, ZoneOffset.UTC),
                                           USER_IDENTITY_ID,
                                           EventAttendeeResponse.WAITING,
                                           true))
      .thenReturn(new EventResponseOutcome(EventAttendeeResponse.WAITING, null));

    Response response = eventRest.sendEventResponse(null, EVENT_ID, "2026-09-18T08:00:00.000Z", "WAITING", false, null, false);

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals(new EventResponseOutcomeEntity(EventAttendeeResponse.WAITING, null), response.getEntity());
    Mockito.verify(agendaEventService, Mockito.never()).saveEventExceptionalOccurrence(anyLong(), any());
  }

  @Test
  void aCallerWhoMayNotReadTheirAnswerGetsForbiddenWithAFixedBody() throws Exception {
    when(attendeeService.getEventResponse(EVENT_ID, null, USER_IDENTITY_ID))
      .thenThrow(new IllegalAccessException("User " + USER_IDENTITY_ID + " may not answer event " + EVENT_ID));

    Response response = eventRest.getEventResponse(EVENT_ID, null, null);

    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
    // The exception message names the caller; the body must not
    assertEquals("Not allowed to answer this event", response.getEntity());
  }

  @Test
  void aCallerWhoCannotAccessTheParentOfAnOccurrenceGetsForbidden() throws Exception {
    when(agendaEventService.getEventOccurrence(eq(EVENT_ID), any(), any(), eq(USER_IDENTITY_ID)))
      .thenThrow(new IllegalAccessException("User with identity id " + USER_IDENTITY_ID + " is not allowed to access event with id " + EVENT_ID));

    Response response = eventRest.getEventOccurrence(EVENT_ID, "2026-09-18T08:00:00.000Z", null, null);

    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
    assertEquals("Not allowed to access the occurrence served", response.getEntity());
  }

  @Test
  void aSplitByACallerWithoutTheEditRightGetsForbidden() throws Exception {
    Mockito.doThrow(new IllegalAccessException("not allowed"))
           .when(agendaEventService)
           .moveExceptionalOccurrences(eq(EVENT_ID), eq(43L), any(), anyLong());
    Response response = eventRest.moveEventExceptionalOccurrences(EVENT_ID, 43L, "2026-10-05T09:00:00.000Z");
    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
  }

  @Test
  void aSplitOfTwoEventsItCannotJoinGetsBadRequestWithItsMessageCode() throws Exception {
    Mockito.doThrow(new IllegalArgumentException("agenda.seriesSplit.notAllowed"))
           .when(agendaEventService)
           .moveExceptionalOccurrences(eq(EVENT_ID), eq(43L), any(), anyLong());
    Response response = eventRest.moveEventExceptionalOccurrences(EVENT_ID, 43L, "2026-10-05T09:00:00.000Z");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    assertEquals("agenda.seriesSplit.notAllowed", response.getEntity());
  }

  @Test
  void aSplitOfAnUnknownEventGetsNotFound() throws Exception {
    Mockito.doThrow(new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND))
           .when(agendaEventService)
           .moveExceptionalOccurrences(eq(EVENT_ID), eq(43L), any(), anyLong());
    Response response = eventRest.moveEventExceptionalOccurrences(EVENT_ID, 43L, "2026-10-05T09:00:00.000Z");
    assertEquals(Response.Status.NOT_FOUND.getStatusCode(), response.getStatus());
  }

  @Test
  void aSplitAnswersTheIdentifiersKept() throws Exception {
    java.util.List<Long> kept = java.util.Arrays.asList(7L, 8L);
    when(agendaEventService.moveExceptionalOccurrences(eq(EVENT_ID), eq(43L), any(), anyLong())).thenReturn(kept);
    Response response = eventRest.moveEventExceptionalOccurrences(EVENT_ID, 43L, "2026-10-05T09:00:00.000Z");
    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals(kept, response.getEntity());
  }

  @Test
  void aDeletionStillWaitingForItsDelayRunsWhenTheNodeStops() throws Exception {
    eventRest.start();

    Response response = deleteWithDelay(3600);

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    Mockito.verify(agendaEventService, Mockito.never()).deleteEventById(anyLong(), anyLong());
    long stopStart = System.nanoTime();
    eventRest.stop();
    // The stop drops the waiting deletion from the executor rather than waiting
    // for its delay up to the stop's timeout
    assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - stopStart) < 5);
    Mockito.verify(agendaEventService).deleteEventById(EVENT_ID, USER_IDENTITY_ID);
  }

  @Test
  void theStopGivesItsThreadBackItsContainerOnceTheWaitingDeletionsRan() throws Exception {
    eventRest.start();
    deleteWithDelay(3600);
    var callerContainer = ExoContainerContext.getCurrentContainerIfPresent();

    eventRest.stop();

    Mockito.verify(agendaEventService).deleteEventById(EVENT_ID, USER_IDENTITY_ID);
    // The thread that stops goes on with its own container, not the one the
    // deletion ran in
    assertSame(callerContainer, ExoContainerContext.getCurrentContainerIfPresent());
  }

  @Test
  void anUndoneDeletionIsNotRunWhenTheNodeStops() throws Exception {
    eventRest.start();
    deleteWithDelay(3600);

    Response response = eventRest.undoDeleteEvent(EVENT_ID);

    assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
    eventRest.stop();
    Mockito.verify(agendaEventService, Mockito.never()).deleteEventById(anyLong(), anyLong());
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), eventRest.undoDeleteEvent(EVENT_ID).getStatus());
  }

  @Test
  void aDeletionRunningWhenTheNodeStopsEnds() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    AtomicBoolean ended = new AtomicBoolean();
    Mockito.doAnswer(invocation -> {
      started.countDown();
      Thread.sleep(500);
      ended.set(true);
      return null;
    }).when(agendaEventService).deleteEventById(EVENT_ID, USER_IDENTITY_ID);
    eventRest.start();
    deleteWithDelay(1);
    assertTrue(started.await(10, TimeUnit.SECONDS));

    eventRest.stop();

    assertTrue(ended.get());
  }

  /**
   * Deletes the event after the given delay: the event built for the answer
   * reads the platform's metadata, out of this test's reach
   *
   * @param delay the delay, in seconds
   */
  private Response deleteWithDelay(long delay) {
    try (MockedStatic<RestUtils> restUtils = Mockito.mockStatic(RestUtils.class, Mockito.CALLS_REAL_METHODS)) {
      restUtils.when(() -> RestUtils.getEventByIdAndUser(any(),
                                                         any(),
                                                         any(),
                                                         any(),
                                                         any(),
                                                         any(),
                                                         any(),
                                                         any(),
                                                         anyLong(),
                                                         anyBoolean(),
                                                         anyLong(),
                                                         any(),
                                                         any(),
                                                         any()))
               .thenReturn(new EventEntity());
      return eventRest.deleteEvent(EVENT_ID, delay, null);
    }
  }

  /**
   * A web conference link that runs a script, refused by the Service, is a
   * caller error: 400 with its message code, never the 500 of the catch-all.
   * The Service is stubbed with the check it applies to the conferences it is
   * handed, so the pin also holds that the endpoint hands it the payload's.
   */
  @Test
  void aCreationWithAConferenceLinkThatRunsAScriptGetsBadRequestWithItsMessageCode() throws Exception {
    stubCalendarOwner();
    when(agendaEventService.createEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), anyLong()))
      .thenAnswer(invocation -> {
        Utils.checkConferenceUrls(invocation.getArgument(2));
        return new Event();
      });

    for (String url : ConferenceLinkSchemeTest.SCRIPT_URLS) {
      Response response = eventRest.createEvent(null, false, eventToSave(0, url));

      assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus(), url);
      assertEquals(Utils.CONFERENCE_URL_NOT_ALLOWED, response.getEntity(), url);
    }
  }

  /**
   * The update answers the same refusal the same way.
   */
  @Test
  void anUpdateWithAConferenceLinkThatRunsAScriptGetsBadRequestWithItsMessageCode() throws Exception {
    stubCalendarOwner();
    Event storedEvent = new Event();
    storedEvent.setId(EVENT_ID);
    storedEvent.setCalendarId(CALENDAR_ID);
    when(agendaEventService.getEventById(EVENT_ID)).thenReturn(storedEvent);
    when(agendaEventService.updateEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), anyLong()))
      .thenAnswer(invocation -> {
        Utils.checkConferenceUrls(invocation.getArgument(2));
        return storedEvent;
      });

    for (String url : ConferenceLinkSchemeTest.SCRIPT_URLS) {
      Response response = eventRest.updateEvent(eventToSave(EVENT_ID, url), null, false);

      assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus(), url);
      assertEquals(Utils.CONFERENCE_URL_NOT_ALLOWED, response.getEntity(), url);
    }
  }

  /**
   * A recurrence the save refuses is the caller's error, answered with its
   * code on every save.
   */
  @Test
  void aSaveWithARecurrenceThatCantBeComputedGetsBadRequestWithItsMessageCode() throws Exception {
    assertEverySaveAnswersBadRequest(AgendaExceptionType.EVENT_RECURRENCE_NOT_COMPUTABLE, "agenda.recurrence.notComputable");
  }

  @Test
  void aSaveWithARecurrenceOfTooManyDatesGetsBadRequestWithItsMessageCode() throws Exception {
    assertEverySaveAnswersBadRequest(AgendaExceptionType.EVENT_RECURRENCE_TOO_MANY_DATES, "agenda.recurrence.tooManyDates");
  }

  private void assertEverySaveAnswersBadRequest(AgendaExceptionType type, String messageCode) throws Exception {
    stubCalendarOwner();
    AgendaException refusal = new AgendaException(type);
    Event storedEvent = new Event();
    storedEvent.setId(EVENT_ID);
    storedEvent.setCalendarId(CALENDAR_ID);
    when(agendaEventService.getEventById(EVENT_ID)).thenReturn(storedEvent);
    when(agendaEventService.getEventById(eq(EVENT_ID), any(), anyLong())).thenReturn(storedEvent);
    when(agendaEventService.createEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), anyLong()))
        .thenThrow(refusal);
    when(agendaEventService.updateEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), anyLong()))
        .thenThrow(refusal);
    Mockito.doThrow(refusal)
           .when(agendaEventService)
           .updateEventFields(eq(EVENT_ID), any(), anyBoolean(), anyBoolean(), anyBoolean(), anyLong());
    Mockito.doThrow(new IllegalStateException(type.getMessage(), refusal))
           .when(agendaEventService)
           .selectEventDateOption(EVENT_ID, 10L, USER_IDENTITY_ID);

    List<Response> responses = List.of(eventRest.createEvent(null, false, eventToSave(0, "https://meet.example.org/a")),
                                       eventRest.updateEvent(eventToSave(EVENT_ID, "https://meet.example.org/a"), null, false),
                                       patch(fields("start", "2026-12-01T10:00:00Z")),
                                       eventRest.selectEventDateOption(EVENT_ID, 10L));

    for (Response response : responses) {
      assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
      assertEquals(messageCode, response.getEntity());
    }
  }

  private void stubCalendarOwner() {
    Identity owner = Mockito.mock(Identity.class);
    when(owner.getId()).thenReturn(String.valueOf(USER_IDENTITY_ID));
    when(owner.getProviderId()).thenReturn(OrganizationIdentityProvider.NAME);
    when(owner.getRemoteId()).thenReturn(USERNAME);
    when(identityManager.getIdentity(String.valueOf(USER_IDENTITY_ID))).thenReturn(owner);
    Calendar calendar = new Calendar();
    calendar.setId(CALENDAR_ID);
    calendar.setOwnerId(USER_IDENTITY_ID);
    when(agendaCalendarService.getCalendarById(CALENDAR_ID)).thenReturn(calendar);
  }

  private EventEntity eventToSave(long eventId, String conferenceUrl) {
    IdentityEntity ownerEntity = new IdentityEntity();
    ownerEntity.setId(String.valueOf(USER_IDENTITY_ID));
    CalendarEntity calendarEntity = new CalendarEntity();
    calendarEntity.setId(CALENDAR_ID);
    calendarEntity.setOwner(ownerEntity);
    EventConference conference = new EventConference();
    conference.setType("web");
    conference.setUrl(conferenceUrl);
    EventEntity eventEntity = new EventEntity();
    eventEntity.setId(eventId);
    eventEntity.setTimeZoneId("UTC");
    eventEntity.setSummary("Meeting");
    eventEntity.setStart("2026-11-12T09:00:00.000Z");
    eventEntity.setEnd("2026-11-12T10:00:00.000Z");
    eventEntity.setCalendar(calendarEntity);
    eventEntity.setConferences(new ArrayList<>(List.of(conference)));
    return eventEntity;
  }

  private Response patch(MultivaluedMap<String, String> fields) {
    return eventRest.updateEventFields(EVENT_ID, false, false, null, false, fields);
  }

  private MultivaluedMap<String, String> fields(String name, String value) {
    MultivaluedMap<String, String> fields = new MultivaluedMapImpl();
    fields.put(name, Collections.unmodifiableList(List.of(value)));
    return fields;
  }
}
