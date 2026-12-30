/*
 * Copyright (C) 2024 eXo Platform SAS.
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

import static org.exoplatform.agenda.util.RestUtils.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.annotation.security.RolesAllowed;
import javax.ws.rs.*;
import javax.ws.rs.core.*;
import javax.ws.rs.core.Response.Status;

import io.meeds.social.html.utils.HtmlUtils;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.exoplatform.social.core.space.SpaceUtils;
import org.picocontainer.Startable;

import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.exception.AgendaExceptionType;
import org.exoplatform.agenda.exception.CapacityBelowAcceptedException;
import org.exoplatform.agenda.exception.EventInvitationExpiredException;
import org.exoplatform.agenda.model.*;
import org.exoplatform.agenda.rest.model.*;
import org.exoplatform.agenda.service.*;
import org.exoplatform.agenda.util.*;
import org.exoplatform.commons.exception.ObjectNotFoundException;
import org.exoplatform.container.ExoContainer;
import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.container.PortalContainer;
import org.exoplatform.container.component.RequestLifeCycle;
import org.exoplatform.portal.config.UserPortalConfigService;
import org.exoplatform.services.security.IdentityConstants;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.services.rest.resource.ResourceContainer;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.manager.IdentityManager;

import org.exoplatform.services.rest.http.PATCH;

@Path("/v1/agenda/events")
@Tag(name = "/v1/agenda/events", description = "Manages agenda events associated to users and spaces")
public class AgendaEventRest implements ResourceContainer, Startable {

  private static final String          AGENDA_APP_URI      = "agenda";

  private static final Log             LOG                 = ExoLogger.getLogger(AgendaEventRest.class);

  /** Seconds a stop waits for a deletion running at that moment */
  private static final long            STOP_TIMEOUT        = 10;

  private IdentityManager              identityManager;

  private AgendaCalendarService        agendaCalendarService;

  private AgendaEventService           agendaEventService;

  private AgendaEventReminderService   agendaEventReminderService;

  private AgendaEventAttendeeService   agendaEventAttendeeService;

  private AgendaEventConferenceService agendaEventConferenceService;

  private AgendaRemoteEventService     agendaRemoteEventService;

  private AgendaEventDatePollService   agendaEventDatePollService;

  private ScheduledExecutorService     scheduledExecutor;

  private PortalContainer              container;

  /**
   * The events deleted with a delay, not yet deleted, by id, with the identity
   * of the user who deleted each. Written by the request threads and by the
   * delayed deletion: whichever removes an entry first owns it.
   */
  private final Map<Long, Long>        eventsToDeleteQueue = new ConcurrentHashMap<>();

  private String                       defaultSite         = null;

  public AgendaEventRest(IdentityManager identityManager,
                         UserPortalConfigService portalConfigService,
                         AgendaCalendarService agendaCalendarService,
                         AgendaEventService agendaEventService,
                         AgendaEventConferenceService agendaEventConferenceService,
                         AgendaRemoteEventService agendaRemoteEventService,
                         AgendaEventDatePollService agendaEventDatePollService,
                         AgendaEventReminderService agendaEventReminderService,
                         AgendaEventAttendeeService agendaEventAttendeeService,
                         PortalContainer container) {
    this.identityManager = identityManager;
    this.agendaCalendarService = agendaCalendarService;
    this.agendaEventService = agendaEventService;
    this.agendaEventReminderService = agendaEventReminderService;
    this.agendaEventAttendeeService = agendaEventAttendeeService;
    this.agendaEventConferenceService = agendaEventConferenceService;
    this.agendaRemoteEventService = agendaRemoteEventService;
    this.agendaEventDatePollService = agendaEventDatePollService;
    this.container = container;
    if (portalConfigService != null && portalConfigService.getMetaPortal() != null) {
      this.defaultSite = portalConfigService.getMetaPortal();
    } else {
      this.defaultSite = "dw";
    }
  }

  @Override
  public void start() {
    ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);
    // The deletions still waiting for their delay at stop are run by stop
    executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    scheduledExecutor = executor;
  }

  @Override
  public void stop() {
    if (scheduledExecutor != null) {
      // A deletion running now ends: interrupted, it would be lost
      scheduledExecutor.shutdown();
      try {
        if (!scheduledExecutor.awaitTermination(STOP_TIMEOUT, TimeUnit.SECONDS)) {
          LOG.warn("An event deletion did not end within {} seconds of the stop", STOP_TIMEOUT);
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    // A deletion still waiting for its delay would be lost with this node: it
    // runs now, its undo no longer possible
    new ArrayList<>(eventsToDeleteQueue.keySet()).forEach(this::deletePendingEvent);
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(
          summary = "Retrieves the list of events available for an owner of type user or space",
          description = "Retrieves the list of events available for an owner of type user or space, identitifed by its identity technical identifier."
               + " If no designated owner, all events available for authenticated user will be retrieved.",
           method = "GET"
  )
  @ApiResponses(
      value = {
          @ApiResponse(responseCode = "200", description = "Request fulfilled"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"),
      }
  )
  public Response getEvents(
                            @Parameter(description = "Identity technical identifiers of calendar owners")
                            @QueryParam(
                              "ownerIds"
                            )
                            List<Long> ownerIds,
                            @Parameter(
                                description = "Attendee identity identifier to filter on events where user is attendee",
                                required = true
                            )
                            @QueryParam("attendeeIdentityId")
                            long attendeeIdentityId,
                            @Parameter(description = "Properties to expand", required = false)
                            @QueryParam(
                              "expand"
                            )
                            String expand,
                            @Parameter(description = "Start datetime using RFC-3339 representation", required = true)
                            @QueryParam(
                              "start"
                            )
                            String start,
                            @Parameter(description = "End datetime using RFC-3339 representation", required = false)
                            @QueryParam(
                              "end"
                            )
                            String end,
                            @Parameter(description = "IANA Time zone identitifer", required = false)
                            @QueryParam(
                              "timeZoneId"
                            )
                            String timeZoneId,
                            @Parameter(
                                description = "Maximum number of events to return. Honoured whenever it is greater than zero, including when an end date is set: the response is then capped at this many events inside the requested period. Omit it, or pass zero, to get every event of the period.") @Schema(defaultValue = "10")
                            @QueryParam("limit")
                            int limit,
                            @Parameter(
                                description = "Attendee Response statuses to filter events by attendee response",
                                required = false
                            )
                            @QueryParam("responseTypes")
                            List<EventAttendeeResponse> responseTypes,
                            @Parameter(
                                description = "Technical identifiers of the calendars whose events must be left out of the results, whatever the selected owners bring in."
                                    + " Every personal calendar of a user shares the user identity as owner, so ownerIds alone cannot express a selection inside them.",
                                required = false
                            )
                            @QueryParam("excludedCalendarIds")
                            List<Long> excludedCalendarIds,
                            @Parameter(
                                description = "Technical identifiers of the calendars other users shared with the authenticated user, whose events are wanted on top of the owner selection (EXO-90357)."
                                    + " Each is checked against the user; a calendar they may not read refuses the whole request.",
                                required = false
                            )
                            @QueryParam("calendarIds")
                            List<Long> calendarIds,
                            @Parameter(
                                description = "With an attendee, also reads the calendars subscribed by the owners of this listing"
                                    + " (EXO-90373), whatever the response types: their events carry no attendee row. Defaults"
                                    + " to false: they are left out.",
                                required = false
                            )
                            @QueryParam("includeSubscribedCalendars")
                            boolean includeSubscribedCalendars) {

    if (StringUtils.isBlank(start)) {
      return Response.status(Status.BAD_REQUEST).entity("Start datetime is mandatory").build();
    }
    if (StringUtils.isBlank(timeZoneId)) {
      return Response.status(Status.BAD_REQUEST).entity("Time zone is mandatory").build();
    }

    ZoneId userTimeZone = StringUtils.isBlank(timeZoneId) ? ZoneOffset.UTC : ZoneId.of(timeZoneId);

    ZonedDateTime endDatetime = null;
    if (StringUtils.isBlank(end)) {
      if (limit <= 0) {
        limit = 10;
      }
    } else {
      endDatetime = AgendaDateUtils.parseRFC3339ToZonedDateTime(end, userTimeZone);
    }

    ZonedDateTime startDatetime = AgendaDateUtils.parseRFC3339ToZonedDateTime(start, userTimeZone);
    if (endDatetime != null && (endDatetime.isBefore(startDatetime) || endDatetime.equals(startDatetime))) {
      return Response.status(Status.BAD_REQUEST).entity("Start date must be before end date").build();
    }

    long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
    try {
      EventFilter eventFilter = new EventFilter(attendeeIdentityId,
                                                ownerIds,
                                                responseTypes,
                                                startDatetime,
                                                endDatetime,
                                                limit);
      eventFilter.setExcludedCalendarIds(excludedCalendarIds);
      // Absent means none: the client names the shared calendars it draws.
      // Only a caller of the service itself gets the "every shared calendar"
      // default a null carries, which is what the MCP tools rely on
      eventFilter.setCalendarIds(calendarIds == null ? Collections.emptyList() : calendarIds);
      eventFilter.setSubscribedCalendarsIncluded(includeSubscribedCalendars);
      // Attendees, conferences and remote events are read once for the whole
      // page
      Map<Long, EventAttendeeList> readAttendees = new HashMap<>();
      List<Event> events = agendaEventService.getEvents(eventFilter, userTimeZone, userIdentityId, readAttendees);
      Map<Long, EventAttendeeList> attendeesByParentEventId = new HashMap<>();
      Map<Long, List<EventReminder>> remindersByParentEventId = new HashMap<>();
      Map<Long, List<EventDateOptionEntity>> dateOptionsByParentEventId = new HashMap<>();
      List<String> expandProperties = StringUtils.isBlank(expand) ? Collections.emptyList()
                                                                  : Arrays.asList(StringUtils.split(expand.replaceAll(" ", ""),
                                                                                                    ","));
      Map<Long, List<EventConference>> conferencesByParentEventId = readShownConferences(events, expandProperties);
      Map<Long, RemoteEvent> remoteEventByParentEventId = readRemoteEvents(events, userIdentityId);
      List<EventEntity> eventEntities = events.stream().map(event -> {
        EventEntity eventEntity = RestEntityBuilder.fromEvent(agendaCalendarService,
                                                              agendaEventService,
                                                              identityManager,
                                                              event,
                                                              userTimeZone);

        ZonedDateTime occurrenceId = event.getOccurrence() == null ? null : event.getOccurrence().getId();
        if (expandProperties.contains("all") || expandProperties.contains("attendees")) {
          try {
            fillAttendees(identityManager,
                          agendaEventAttendeeService,
                          eventEntity,
                          occurrenceId,
                          attendeesByParentEventId,
                          0l,
                          readAttendees);
          } catch (Exception e) {
            LOG.warn("Error retrieving event reminders, retrieve event without it", e);
          }
        } else if (expandProperties.contains("response")) {
          try {
            fillAttendees(identityManager,
                          agendaEventAttendeeService,
                          eventEntity,
                          occurrenceId,
                          attendeesByParentEventId,
                          userIdentityId,
                          readAttendees);
          } catch (Exception e) {
            LOG.warn("Error retrieving event reminders, retrieve event without it", e);
          }
        }
        List<EventAttendeeEntity> attendees = eventEntity.getAttendees();
        // Avoid to return an event with user response not in selected
        // responseTypes
        if (CollectionUtils.isNotEmpty(responseTypes) && CollectionUtils.isNotEmpty(attendees)) {
          for (EventAttendeeEntity attendee : attendees) {
            if (Long.parseLong(attendee.getIdentity().getId()) == userIdentityId
                && !responseTypes.contains(attendee.getResponse())) {
              return null;
            }
          }
        }
        if (expandProperties.contains("all") || expandProperties.contains("conferences")) {
          try {
            fillConferences(agendaEventConferenceService, eventEntity, conferencesByParentEventId);
          } catch (Exception e) {
            LOG.warn("Error retrieving event conferences, retrieve event without it", e);
          }
        }
        if (expandProperties.contains("all") || expandProperties.contains("reminders")) {
          try {
            fillReminders(agendaEventReminderService, eventEntity, userIdentityId, remindersByParentEventId);
          } catch (Exception e) {
            LOG.warn("Error retrieving event reminders, retrieve event without it", e);
          }
        }
        if (expandProperties.contains("all") || expandProperties.contains("dateOptions")) {
          try {
            fillDateOptions(agendaEventDatePollService, eventEntity, userTimeZone, dateOptionsByParentEventId);
          } catch (Exception e) {
            LOG.warn("Error retrieving event date options, retrieve event without it", e);
          }
        }
        fillRemoteEvent(agendaRemoteEventService, eventEntity, userIdentityId, remoteEventByParentEventId);
        if (eventEntity.getParent() != null) {
          fillRemoteEvent(agendaRemoteEventService, eventEntity.getParent(), userIdentityId, remoteEventByParentEventId);
        }
        if (isComputedOccurrence(eventEntity)) {
          cleanupAttachedEntitiesIds(eventEntity);
        }
        return eventEntity;
      }).filter(Objects::nonNull).toList();

      EventList eventList = new EventList();
      eventList.setEvents(eventEntities);
      eventList.setStart(start);
      eventList.setEnd(end);
      eventList.setLimit(limit);
      return Response.ok(eventList).build();
    } catch (IllegalAccessException e) {
      LOG.warn("User '{}' attempts to access not authorized events of owner Id '{}'", RestUtils.getCurrentUser(), ownerIds, e);
      return Response.status(Status.UNAUTHORIZED).entity(e.getMessage()).build();
    } catch (Exception e) {
      LOG.warn("Error retrieving list of events", e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("{eventId}")
  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(
      summary = "Retrieves an event identified by its technical identifier",
      description = "Retrieves an event identified by its technical identifier",
      method = "GET"
  )
  @ApiResponses(
      value = { @ApiResponse(responseCode = "200", description = "Request fulfilled"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response getEventById(
                               @Parameter(description = "Event technical identifier", required = true)
                               @PathParam(
                                 "eventId"
                               )
                               long eventId,
                               @Parameter(description= "Properties to expand")
                               @QueryParam(
                                 "expand"
                               )
                               String expand,
                               @Parameter(description= "IANA Time zone identitifer")
                               @QueryParam(
                                 "timeZoneId"
                               )
                               String timeZoneId,
                               @Parameter(description= "Whether to retrieve first occurrence or not")
                               @QueryParam(
                                 "firstOccurrence"
                               )
                               boolean firstOccurrence) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event identifier must be a positive integer").build();
    }

    String currentUser = RestUtils.getCurrentUser();
    try {
      List<String> expandProperties = StringUtils.isBlank(expand) ? Collections.emptyList()
                                                                  : Arrays.asList(StringUtils.split(expand.replaceAll(" ", ""),
                                                                                                    ","));
      ZoneId userTimeZone = StringUtils.isBlank(timeZoneId) ? ZoneOffset.UTC : ZoneId.of(timeZoneId);
      EventEntity eventEntity = getEventByIdAndUser(identityManager,
                                                    agendaCalendarService,
                                                    agendaEventService,
                                                    agendaRemoteEventService,
                                                    agendaEventDatePollService,
                                                    agendaEventReminderService,
                                                    agendaEventConferenceService,
                                                    agendaEventAttendeeService,
                                                    eventId,
                                                    firstOccurrence,
                                                    RestUtils.getCurrentUserIdentityId(identityManager),
                                                    null,
                                                    userTimeZone,
                                                    expandProperties);
      if (eventEntity == null) {
        return Response.status(Status.NOT_FOUND).build();
      } else {
        RestUtils.fillSeatCounts(agendaEventAttendeeService, eventEntity, RestUtils.getCurrentUserIdentityId(identityManager));
        return Response.ok(eventEntity).build();
      }
    } catch (IllegalAccessException e) {
      LOG.warn("User '{}' attempts to access not authorized event with Id '{}'", currentUser, eventId, e);
      return Response.status(Status.UNAUTHORIZED).entity(e.getMessage()).build();
    } catch (Exception e) {
      LOG.warn("Error retrieving event with id '{}'", eventId, e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("occurrence/{parentEventId}/{occurrenceId}")
  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(
      summary = "Retrieves an occurrence of a recurring event, identified by the parent event identifier and the occurrence date",
      description = "Retrieves an occurrence of a recurring event, identified by the parent event identifier and the occurrence date. The caller must be able to access the occurrence served: a stored exceptional occurrence is checked against its own row (member of the calendar owner, or attendee of that date), a computed occurrence against its series. 403 otherwise.",
      method = "GET"
  )
  @ApiResponses(
      value = { @ApiResponse(responseCode = "200", description = "Request fulfilled"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "403", description = "Forbidden operation: the caller can't access the parent event"),
          @ApiResponse(responseCode = "404", description = "Event not found"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response getEventOccurrence(
                                     @Parameter(description= "Event technical identifier", required = true)
                                     @PathParam(
                                       "parentEventId"
                                     )
                                     long parentEventId,
                                     @Parameter(description= "Event technical identifier", required = true)
                                     @PathParam(
                                       "occurrenceId"
                                     )
                                     String occurrenceId,
                                     @Parameter(description= "Properties to expand")
                                     @QueryParam(
                                       "expand"
                                     )
                                     String expand,
                                     @Parameter(description= "IANA Time zone identitifer")
                                     @QueryParam(
                                       "timeZoneId"
                                     )
                                     String timeZoneId) {
    if (parentEventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event identifier must be a positive integer").build();
    }
    if (StringUtils.isBlank(occurrenceId)) {
      return Response.status(Status.BAD_REQUEST).entity("Event occurrence identifier is mandatory").build();
    }

    try {
      List<String> expandProperties = StringUtils.isBlank(expand) ? Collections.emptyList()
                                                                  : Arrays.asList(StringUtils.split(expand.replaceAll(" ", ""),
                                                                                                    ","));
      ZoneId userTimeZone = StringUtils.isBlank(timeZoneId) ? ZoneOffset.UTC : ZoneId.of(timeZoneId);
      long identityId = RestUtils.getCurrentUserIdentityId(identityManager);
      ZonedDateTime occurrenceDate = AgendaDateUtils.parseRFC3339ToZonedDateTime(occurrenceId, ZoneOffset.UTC);
      Event event = agendaEventService.getEventOccurrence(parentEventId, occurrenceDate, userTimeZone, identityId);
      if (event == null) {
        return Response.status(Status.NOT_FOUND).build();
      }
      EventEntity eventEntity = getEventEntity(identityManager,
                                               agendaCalendarService,
                                               agendaEventService,
                                               agendaRemoteEventService,
                                               agendaEventDatePollService,
                                               agendaEventReminderService,
                                               agendaEventConferenceService,
                                               agendaEventAttendeeService,
                                               event,
                                               occurrenceDate,
                                               userTimeZone,
                                               expandProperties);
      RestUtils.fillSeatCounts(agendaEventAttendeeService, eventEntity, identityId);
      return Response.ok(eventEntity).build();
    } catch (IllegalAccessException e) {
      // 403 like the other answers of this resource; a refusal is a normal
      // flow, and the fixed body keeps the caller's identity out of it
      LOG.debug("User '{}' attempts to access not authorized event with parentId '{}' and occurrenceId '{}'",
                RestUtils.getCurrentUser(),
                parentEventId,
                occurrenceId,
                e);
      return Response.status(Status.FORBIDDEN).entity("Not allowed to access the occurrence served").build();
    } catch (Exception e) {
      LOG.warn("Error retrieving event with parentId '{}' and occurrenceId '{}'",
               RestUtils.getCurrentUser(),
               parentEventId,
               occurrenceId,
               e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("{eventId}/exceptionalOccurrences")
  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(
      summary = "Retrieves the list of exceptional occurrences of an event",
      description = "Retrieves the list of exceptional occurrences of an event",
      method = "GET"
  )
  @ApiResponses(
      value = { @ApiResponse(responseCode = "200", description = "Request fulfilled"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response getEventExceptionalOccurrences(
                                                 @Parameter(description= "Event technical identifier", required = true)
                                                 @PathParam(
                                                   "eventId"
                                                 )
                                                 long parentEventId,
                                                 @Parameter(description= "Properties to expand")
                                                 @QueryParam(
                                                   "expand"
                                                 )
                                                 String expand,
                                                 @Parameter(description = "IANA Time zone identitifer")
                                                 @QueryParam(
                                                   "timeZoneId"
                                                 )
                                                 String timeZoneId) {
    List<String> expandProperties = StringUtils.isBlank(expand) ? Collections.emptyList()
                                                                : Arrays.asList(StringUtils.split(expand.replaceAll(" ", ""),
                                                                                                  ","));
    long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
    try {
      ZoneId userTimeZone = StringUtils.isBlank(timeZoneId) ? ZoneOffset.UTC : ZoneId.of(timeZoneId);
      List<Event> events = agendaEventService.getExceptionalOccurrenceEvents(parentEventId, userTimeZone, userIdentityId);
      List<EventEntity> eventEntities = getEventEntities(events,
                                                         userTimeZone,
                                                         userIdentityId,
                                                         expandProperties,
                                                         readShownAttendees(events, expandProperties));
      return Response.ok(eventEntities).build();
    } catch (IllegalAccessException e) {
      LOG.warn("User '{}' attempts to access not authorized events", RestUtils.getCurrentUser(), e);
      return Response.status(Status.UNAUTHORIZED).entity(e.getMessage()).build();
    } catch (Exception e) {
      LOG.warn("Error retrieving list of events", e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("{eventId}/exceptionalOccurrences/move")
  @POST
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(
      summary = "Moves the exceptional occurrences of a recurring event dated from a day on under another recurring event",
      description = "The second half of a 'this and upcoming' split: the dates the organiser had customised from the split day on move under the series that continues the first one, and are merged into it as a series change merges them — what was customised on a date is kept, what was not follows the new series, a day the new series does not produce is dropped. Called after the continuing series is created and before the first series is shortened",
      method = "POST"
  )
  @ApiResponses(
      value = {
          @ApiResponse(responseCode = "200", description = "Request fulfilled: the identifiers of the rows moved and kept"),
          @ApiResponse(
              responseCode = "400",
              description = "Invalid query input: a missing or malformed parameter, two events a split cannot join, or a person from outside the platform the merge would leave on an open date. The body carries the message code"
          ),
          @ApiResponse(responseCode = "403", description = "Forbidden operation"),
          @ApiResponse(responseCode = "404", description = "Object not found"),
          @ApiResponse(responseCode = "500", description = "Internal server error"),
      }
  )
  public Response moveEventExceptionalOccurrences(
                                                  @Parameter(
                                                      description = "Technical identifier of the recurring event the rows belong to",
                                                      required = true
                                                  )
                                                  @PathParam("eventId")
                                                  long eventId,
                                                  @Parameter(
                                                      description = "Technical identifier of the recurring event they move under",
                                                      required = true
                                                  )
                                                  @QueryParam("toEventId")
                                                  long toEventId,
                                                  @Parameter(
                                                      description = "First day moved, inclusive, as an RFC 3339 date-time",
                                                      required = true
                                                  )
                                                  @QueryParam("from")
                                                  String from) {
    if (eventId <= 0 || toEventId <= 0) {
      return Response.status(Status.BAD_REQUEST)
                     .entity(AgendaExceptionType.EVENT_ID_MANDATORY.getCompleteMessage())
                     .build();
    }
    long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
    try {
      ZonedDateTime fromDate = AgendaDateUtils.parseRFC3339ToZonedDateTime(from, ZoneOffset.UTC);
      List<Long> keptIds = agendaEventService.moveExceptionalOccurrences(eventId, toEventId, fromDate, userIdentityId);
      return Response.ok(keptIds).build();
    } catch (AgendaException e) {
      LOG.debug("Error in event validation", e);
      if (e.getAgendaExceptionType() == AgendaExceptionType.EVENT_NOT_FOUND) {
        return Response.status(Status.NOT_FOUND).entity("Event not found").build();
      }
      return Response.status(Status.BAD_REQUEST).entity(e.getAgendaExceptionType().getCompleteMessage()).build();
    } catch (IllegalArgumentException | DateTimeException e) {
      // Two events a split cannot join, or a day that does not parse: a caller
      // error and not an incident, answered with the code the frontend and
      // third-party integrators can act on
      LOG.debug("Invalid move of the exceptional occurrences of event {} under event {}", eventId, toEventId, e);
      return Response.status(Status.BAD_REQUEST).entity(e.getMessage()).build();
    } catch (IllegalAccessException e) {
      // The platform REST contract answers 403 when the caller is
      // authenticated but not allowed (backend-spring.md §5)
      LOG.debug("User '{}' attempts to split a non authorized event", RestUtils.getCurrentUser(), e);
      return Response.status(Status.FORBIDDEN).build();
    } catch (Exception e) {
      LOG.warn("Error moving the exceptional occurrences of event {}", eventId, e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(summary = "Create a new event", description = "Create a new event", method = "POST")
  @ApiResponses(
      value = { @ApiResponse(responseCode = "204", description = "Request fulfilled"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"),
      }
  )
  public Response createEvent(
                              @Parameter(description= "IANA Time zone identitifer")
                              @QueryParam(
                                "timeZoneId"
                              )
                              String timeZoneId,
                              @Parameter(
                                  description = "Whether the user confirmed closing the date of a series saved, while people are waiting for a seat"
                              )
                              @Schema(defaultValue = "false")
                              @QueryParam("confirmClose")
                              boolean confirmClose,
                              @Parameter(description = "Event object to create", required = true)
                              EventEntity eventEntity) {
    if (eventEntity == null) {
      return Response.status(Status.BAD_REQUEST).entity(AgendaExceptionType.EVENT_MANDATORY.getCompleteMessage()).build();
    }
    if (eventEntity.getCalendar() == null || eventEntity.getCalendar().getOwner() == null) {
      return Response.status(Status.BAD_REQUEST).entity(AgendaExceptionType.CALENDAR_OWNER_NOT_FOUND).build();
    }

    long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
    try {
      Event event = createEventEntity(identityManager,
                                      agendaCalendarService,
                                      agendaEventService,
                                      agendaEventAttendeeService,
                                      eventEntity,
                                      userIdentityId,
                                      timeZoneId,
                                      confirmClose);
      return getEventById(event.getId(), "all", timeZoneId == null ? event.getTimeZoneId().getId() : timeZoneId, false);
    } catch (IllegalAccessException e) {
      LOG.warn("User '{}' attempts to create an event in calendar '{}'",
               RestUtils.getCurrentUser(),
               eventEntity.getCalendar(),
               e);
      return Response.status(Status.UNAUTHORIZED).entity(e.getMessage()).build();
    } catch (AgendaException e) {
      LOG.debug("Error in event validation", e);
      return saveRefusal(e);
    } catch (IllegalArgumentException e) {
      // A value the event's invariants refuse is a caller error, its message a
      // code, as for a patch
      LOG.debug("Invalid event created", e);
      return Response.status(Status.BAD_REQUEST).entity(badRequestEntity(e)).build();
    } catch (Exception e) {
      LOG.warn("Error creating an event", e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @PUT
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(summary = "Update an existing event", description = "Update an existing event", method = "PUT")
  @ApiResponses(
      value = { @ApiResponse(responseCode = "204", description = "Request fulfilled"),
          @ApiResponse(responseCode = "404", description = "Object not found"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"),
      }
  )
  public Response updateEvent(
                              @Parameter(description= "Event object to update", required = true)
                              EventEntity eventEntity,
                              @Parameter(description= "IANA Time zone identitifer")
                              @QueryParam(
                                "timeZoneId"
                              )
                              String timeZoneId,
                              @Parameter(
                                  description = "Whether the user confirmed that closing the event removes its capacity limit and confirms its waiting list"
                              )
                              @Schema(defaultValue = "false")
                              @QueryParam("confirmClose")
                              boolean confirmClose) {
    if (eventEntity == null) {
      return Response.status(Status.BAD_REQUEST).entity(AgendaExceptionType.EVENT_MANDATORY.getCompleteMessage()).build();
    }
    if (eventEntity.getId() <= 0) {
      return Response.status(Status.BAD_REQUEST).entity(AgendaExceptionType.EVENT_ID_MANDATORY.getCompleteMessage()).build();
    }

    long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
    try {
      // Resolve the destination calendar against the stored event, so an
      // update without an explicit destination preserves the event's calendar
      // instead of snapping it back to the owner's default one
      Event storedEvent = agendaEventService.getEventById(eventEntity.getId());
      checkCalendar(identityManager,
                    agendaCalendarService,
                    eventEntity,
                    storedEvent);

      RestUtils.resolveTypedAddresses(eventEntity.getAttendees(), identityManager, agendaEventAttendeeService, userIdentityId);
      List<EventAttendeeEntity> attendeeEntities = eventEntity.getAttendees();
      List<EventAttendee> attendees = null;
      if (attendeeEntities != null && !attendeeEntities.isEmpty()) {
        attendees = new ArrayList<>();
        for (EventAttendeeEntity attendeeEntity : attendeeEntities) {
          attendees.add(RestEntityBuilder.toEventAttendee(identityManager, eventEntity.getId(), attendeeEntity));
        }
      }

      Event event = RestEntityBuilder.toEvent(eventEntity);
      List<EventReminderEntity> reminderEntities = eventEntity.getReminders();
      List<EventReminder> reminders = null;
      if (reminderEntities != null && !reminderEntities.isEmpty()) {
        reminders = new ArrayList<>();
        for (EventReminderEntity reminderEntity : reminderEntities) {
          reminders.add(RestEntityBuilder.toEventReminder(eventEntity.getId(), reminderEntity));
        }
      }

      RemoteEvent remoteEvent = getRemoteEvent(eventEntity, userIdentityId);

      String userTimeZoneId = timeZoneId == null ? event.getTimeZoneId().getId() : timeZoneId;
      ZoneId userTimeZone = userTimeZoneId == null ? ZoneOffset.UTC : ZoneId.of(userTimeZoneId);

      List<EventDateOptionEntity> dateOptionEntities = eventEntity.getDateOptions();
      List<EventDateOption> dateOptions = dateOptionEntities == null ? Collections.emptyList()
                                                                     : dateOptionEntities.stream()
                                                                                         .map(dateOptionEntity -> RestEntityBuilder.toEventDateOption(dateOptionEntity,
                                                                                                                                                      userTimeZone))
                                                                                         .collect(Collectors.toList());

      agendaEventService.updateEvent(event,
                                     attendees,
                                     eventEntity.getConferences(),
                                     reminders,
                                     dateOptions,
                                     remoteEvent,
                                     eventEntity.isSendInvitation(),
                                     confirmClose,
                                     userIdentityId);
      return getEventById(event.getId(), "all", userTimeZoneId, false);
    } catch (AgendaException e) {
      LOG.debug("Error in event validation", e);
      return saveRefusal(e);
    } catch (IllegalArgumentException e) {
      // A value the event's invariants refuse is a caller error, its message a
      // code, as for a patch
      LOG.debug("Invalid update of event {}", eventEntity.getId(), e);
      return Response.status(Status.BAD_REQUEST).entity(badRequestEntity(e)).build();
    } catch (IllegalAccessException e) {
      LOG.error("User '{}' attempts to update a non authorized event", RestUtils.getCurrentUser(), e);
      return Response.status(Status.UNAUTHORIZED).build();
    } catch (Exception e) {
      LOG.warn("Error updating an event", e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("{eventId}")
  @PATCH
  @Consumes("application/x-www-form-urlencoded")
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(summary = "Update an attribute of an existing event", description = "Update an attribute of an existing event", method = "PATCH")
  @ApiResponses(
      value = {
          @ApiResponse(responseCode = "200", description = "Request fulfilled"),
          @ApiResponse(responseCode = "404", description = "Object not found"),
          @ApiResponse(
              responseCode = "400",
              description = "Invalid query input: unsupported field, or a value the event's invariants refuse. The body carries the message code; a limit of a series below the Yes answers of one of its dates is answered with an object carrying the code and that date"
          ),
          @ApiResponse(responseCode = "403", description = "Forbidden operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"),
      }
  )
  public Response updateEventFields(
                                    @Parameter(
                                        description = "Event technical identifier",
                                        required = true
                                    )
                                    @PathParam("eventId")
                                    long eventId,
                                    @Parameter(
                                        description = "Update all event occurrences or only parent occurrence")
                                    @Schema(defaultValue = "false")
                                    @QueryParam("updateAllOccurrences")
                                    boolean updateAllOccurrences,
                                    @Parameter(
                                        description = "Whether notify attendees about the modification or not")
                                    @Schema(defaultValue = "false")
                                    @QueryParam("sendInvitations")
                                    boolean sendInvitations,
                                    @Parameter(description= "IANA Time zone identitifer", required = false)
                                    @QueryParam(
                                      "timeZoneId"
                                    )
                                    String timeZoneId,
                                    @Parameter(
                                        description = "Whether the user confirmed that closing the event removes its capacity limit and confirms its waiting list"
                                    )
                                    @Schema(defaultValue = "false")
                                    @QueryParam("confirmClose")
                                    boolean confirmClose,
                                    @Parameter(
                                        description = "Event fields to patch",
                                        required = true
                                    )
                                    MultivaluedMap<String, String> eventFields) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST)
                     .entity(AgendaExceptionType.EVENT_ID_MANDATORY.getCompleteMessage())
                     .build();
    }

    if (eventFields == null || eventFields.isEmpty()) {
      return Response.status(Status.BAD_REQUEST)
                     .entity(AgendaExceptionType.EVENT_FIELDS_MANDATORY.getCompleteMessage())
                     .build();
    }

    long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
    try {
      Event event = agendaEventService.getEventById(eventId, ZoneOffset.UTC, userIdentityId);
      if (event == null) {
        return Response.status(Status.NOT_FOUND).entity("Event not found").build();
      }

      if (eventFields.containsKey("remoteId") || eventFields.containsKey("remoteProviderId")
          || eventFields.containsKey("remoteProviderName")) {
        String remoteId = eventFields.containsKey("remoteId") ? eventFields.get("remoteId").get(0) : null;
        String remoteProviderId = eventFields.containsKey("remoteProviderId") ? eventFields.get("remoteProviderId").get(0) : null;
        String remoteProviderName = eventFields.containsKey("remoteProviderName") ? eventFields.get("remoteProviderName").get(0)
                                                                                  : null;

        RemoteEvent remoteEvent = new RemoteEvent(0,
                                                  eventId,
                                                  userIdentityId,
                                                  remoteId,
                                                  remoteProviderId == null ? 0 : Long.parseLong(remoteProviderId),
                                                  remoteProviderName);
        agendaRemoteEventService.saveRemoteEvent(eventId, remoteEvent, userIdentityId);
      }

      eventFields.remove("remoteId");
      eventFields.remove("remoteProviderId");
      eventFields.remove("remoteProviderName");

      if (!eventFields.isEmpty()) {
        agendaEventService.updateEventFields(eventId,
                                             eventFields,
                                             updateAllOccurrences,
                                             sendInvitations,
                                             confirmClose,
                                             userIdentityId);
      }

      ZoneId userTimeZone = timeZoneId == null ? null : ZoneId.of(timeZoneId);
      EventEntity eventEntity = getEventByIdAndUser(identityManager,
                                                    agendaCalendarService,
                                                    agendaEventService,
                                                    agendaRemoteEventService,
                                                    agendaEventDatePollService,
                                                    agendaEventReminderService,
                                                    agendaEventConferenceService,
                                                    agendaEventAttendeeService,
                                                    eventId,
                                                    false,
                                                    userIdentityId,
                                                    null,
                                                    userTimeZone,
                                                    Collections.singletonList("all"));
      return Response.ok(eventEntity).build();
    } catch (AgendaException e) {
      LOG.debug("Error in event validation", e);
      return saveRefusal(e);
    } catch (IllegalArgumentException e) {
      // An unsupported field, or a value the invariants refuse, is a caller
      // error and not an incident: the message is a code the frontend and
      // third-party integrators can act on
      LOG.debug("Invalid field patched on event {}", eventId, e);
      return Response.status(Status.BAD_REQUEST).entity(badRequestEntity(e)).build();
    } catch (IllegalAccessException e) {
      // The platform REST contract answers 403 when the caller is
      // authenticated but not allowed (backend-spring.md §5)
      LOG.debug("User '{}' attempts to update a non authorized event", RestUtils.getCurrentUser(), e);
      return Response.status(Status.FORBIDDEN).build();
    } catch (Exception e) {
      LOG.warn("Error updating an event", e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @DELETE
  @Path("{eventId}")
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(
      summary = "Delete an existing event or delay deleting an existing event with a fixed period.",
      method = "DELETE")
  @ApiResponses(
      value = { @ApiResponse(responseCode = "200", description = "Request fulfilled"),
          @ApiResponse(responseCode = "404", description = "Object not found"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response deleteEvent(
                              @Parameter(description= "Event technical identifier", required = true)
                              @PathParam(
                                "eventId"
                              )
                              long eventId,
                              @Parameter(description= "Time to effectively delete event", required = false)
                              @QueryParam(
                                "delay"
                              )
                              long delay,
                              @Parameter(description= "IANA Time zone identitifer", required = false)
                              @QueryParam(
                                "timeZoneId"
                              )
                              String timeZoneId) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event technical identifier must be positive").build();
    }

    long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
    try {
      ZoneId userTimeZone = timeZoneId == null ? null : ZoneId.of(timeZoneId);
      EventEntity eventEntity = getEventByIdAndUser(identityManager,
                                                    agendaCalendarService,
                                                    agendaEventService,
                                                    agendaRemoteEventService,
                                                    agendaEventDatePollService,
                                                    agendaEventReminderService,
                                                    agendaEventConferenceService,
                                                    agendaEventAttendeeService,
                                                    eventId,
                                                    false,
                                                    userIdentityId,
                                                    null,
                                                    userTimeZone,
                                                    Collections.singletonList("all"));
      if (eventEntity == null) {
        return Response.status(Status.NOT_FOUND).entity("Event not found").build();
      }
      if (delay > 0) {
        eventsToDeleteQueue.put(eventId, userIdentityId);
        scheduledExecutor.schedule(() -> deletePendingEvent(eventId), delay, TimeUnit.SECONDS);
      } else {
        eventsToDeleteQueue.remove(eventId);
        agendaEventService.deleteEventById(eventId, userIdentityId);
      }
      return Response.ok(eventEntity).build();
    } catch (IllegalAccessException e) {
      LOG.error("User '{}' attempts to delete a non authorized event", RestUtils.getCurrentUser(), e);
      return Response.status(Status.UNAUTHORIZED).entity(e.getMessage()).build();
    } catch (Exception e) {
      LOG.warn("Error deleting an event", e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  private void deletePendingEvent(long eventId) {
    Long userIdentityId = eventsToDeleteQueue.remove(eventId);
    if (userIdentityId == null) {
      // Undone, or deleted already
      return;
    }
    // The stop runs the waiting deletions on the thread that stops: its
    // container is given back once the deletion ends
    ExoContainer callerContainer = ExoContainerContext.getCurrentContainerIfPresent();
    ExoContainerContext.setCurrentContainer(container);
    RequestLifeCycle.begin(container);
    try {
      agendaEventService.deleteEventById(eventId, userIdentityId);
    } catch (IllegalAccessException e) {
      LOG.error("User '{}' attempts to delete a non authorized event", userIdentityId, e);
    } catch (Exception e) {
      LOG.warn("Error deleting an event", e);
    } finally {
      RequestLifeCycle.end();
      ExoContainerContext.setCurrentContainer(callerContainer);
    }
  }

  @Path("{eventId}/undoDelete")
  @POST
  @RolesAllowed("users")
  @Operation(
      summary = "Undo deleting event if not yet effectively deleted",
      description = "Undo deleting event if not yet effectively deleted",
      method = "POST")
  @ApiResponses(
      value = {
          @ApiResponse(responseCode = "204", description = "Request fulfilled"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "403", description = "Forbidden operation"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response undoDeleteEvent(
                                  @Parameter(description= "Event technical identifier", required = true)
                                  @PathParam(
                                    "eventId"
                                  )
                                  long eventId) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event identifier must be a positive integer").build();
    }
    Long originalModifierUserId = eventsToDeleteQueue.get(eventId);
    if (originalModifierUserId != null) {
      long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
      if (originalModifierUserId != userIdentityId) {
        LOG.warn("User {} attempts to cancel deletion of an event deleted by user {}",
                 userIdentityId,
                 originalModifierUserId);
        return Response.status(Status.FORBIDDEN).build();
      }
    }
    // Removed here, the delayed deletion finds nothing to delete; removed there
    // first, the event is deleted already
    if (originalModifierUserId != null && eventsToDeleteQueue.remove(eventId, originalModifierUserId)) {
      return Response.noContent().build();
    } else {
      return Response.status(Status.BAD_REQUEST).entity("Event id was already deleted or isn't planned to be deleted").build();
    }
  }

  @POST
  @Path("{eventId}/selectDateOption/{dateOptionId}")
  @RolesAllowed("users")
  @Operation(
      summary = "Select an Date Option for an event having multiple dates options",
      description = "Select an Date Option for an event having multiple dates options",
      method = "POST")
  @ApiResponses(
      value = {
          @ApiResponse(responseCode = "204", description = "Request fulfilled"),
          @ApiResponse(responseCode = "404", description = "Object not found"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"),
      }
  )
  public Response selectEventDateOption(
                                        @Parameter(description= "Event technical identifier", required = true)
                                        @PathParam(
                                          "eventId"
                                        )
                                        long eventId,
                                        @Parameter(description= "Event date option technical identifier", required = true)
                                        @PathParam(
                                          "dateOptionId"
                                        )
                                        long dateOptionId) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event identifier must be a positive integer").build();
    }
    if (dateOptionId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event date option identifier must be a positive integer").build();
    }

    Identity identity = RestUtils.getCurrentUserIdentity(identityManager);
    if (identity == null) {
      return Response.status(Status.FORBIDDEN).build();
    }
    long userIdentityId = Long.parseLong(identity.getId());
    try {
      agendaEventService.selectEventDateOption(eventId, dateOptionId, userIdentityId);
      return Response.noContent().build();
    } catch (ObjectNotFoundException e) {
      LOG.debug("User '{}' attempts to select date option a not existing event '{}'", userIdentityId, eventId, e);
      return Response.status(Status.NOT_FOUND).entity("Event Date Option not found").build();
    } catch (IllegalAccessException e) {
      LOG.warn("User '{}' attempts to select Date Option on a not authorized event with Id '{}'",
               RestUtils.getCurrentUser(),
               eventId,
               e);
      return Response.status(Status.UNAUTHORIZED).entity(e.getMessage()).build();
    } catch (Exception e) {
      // The confirmed date is refused like any save of it
      if (e instanceof IllegalStateException && e.getCause() instanceof AgendaException refusal) {
        LOG.debug("Date option '{}' of event '{}' is refused", dateOptionId, eventId, refusal);
        return saveRefusal(refusal);
      }
      LOG.warn("Error voting on event with id '{}' with date option '{}'", eventId, dateOptionId, e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("{eventId}/reminders")
  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(
      summary = "Retrieve preferred reminders for currently authenticated user for an event",
      description = "Retrieve preferred reminders for currently authenticated user for an event identified by its technical identifier.",
      method = "GET")
  @ApiResponses(
      value = { @ApiResponse(responseCode = "200", description = "Request fulfilled"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response getEventRemindersById(
                                        @Parameter(description= "Event technical identifier", required = true)
                                        @PathParam(
                                          "eventId"
                                        )
                                        long eventId) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event identifier must be a positive integer").build();
    }
    long identityId = RestUtils.getCurrentUserIdentityId(identityManager);
    try {
      List<EventReminder> reminders = agendaEventReminderService.getEventReminders(eventId, identityId);
      if (reminders == null) {
        return Response.status(Status.NOT_FOUND).build();
      } else {
        return Response.ok(reminders).build();
      }
    } catch (Exception e) {
      LOG.warn("Error retrieving event reminders with id '{}'", eventId, e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("{eventId}/reminders")
  @PUT
  @Consumes(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(
      summary = "Update the list of preferred reminders for authenticated user on a selected event.",
      description = "Update the list of preferred reminders for authenticated user on a selected event",
      method = "PUT"
  )
  @ApiResponses(
      value = { @ApiResponse(responseCode = "204", description = "Request fulfilled"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response saveEventReminders(
                                     @Parameter(description= "Event technical identifier", required = true)
                                     @PathParam(
                                       "eventId"
                                     )
                                     long eventId,
                                     @Parameter(description= "Event occurrence identifier", required = true)
                                     @QueryParam(
                                       "occurrenceId"
                                     )
                                     String occurrenceId,
                                     @Parameter(
                                         description = "Whether apply on Event occurrence and its upcoming or not",
                                         required = true
                                     )
                                     @QueryParam(
                                       "upcoming"
                                     )
                                     boolean upcoming,
                                     @Parameter(
                                         description = "List of reminders to store on event for currently authenticated user",
                                         required = true
                                     )
                                     List<EventReminder> reminders) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event identifier must be a positive integer").build();
    }

    long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
    try {
      Event event = agendaEventService.getEventById(eventId, null, userIdentityId);
      if (event == null) {
        return Response.status(Status.NOT_FOUND).entity("Event with id " + eventId + " is not found").build();
      }

      if (StringUtils.isBlank(occurrenceId)) {
        agendaEventReminderService.saveEventReminders(event, reminders, userIdentityId);
      } else {
        if (event.getRecurrence() == null) {
          return Response.status(Status.BAD_REQUEST).entity("Event is not recurrent, no occurrenceId is needed").build();
        }

        ZonedDateTime occurrenceIdDateTime = AgendaDateUtils.parseRFC3339ToZonedDateTime(occurrenceId, ZoneOffset.UTC);
        if (upcoming) {
          agendaEventReminderService.saveUpcomingEventReminders(eventId, occurrenceIdDateTime, reminders, userIdentityId);
        } else {
          Event occurrenceEvent = agendaEventService.saveEventExceptionalOccurrence(eventId, occurrenceIdDateTime);
          agendaEventReminderService.saveEventReminders(occurrenceEvent, reminders, userIdentityId);
        }
      }

      return Response.noContent().build();
    } catch (IllegalAccessException e) {
      LOG.warn("User '{}' attempts to access reminders for a not authorized event with Id '{}'", userIdentityId, eventId, e);
      return Response.status(Status.UNAUTHORIZED).entity(e.getMessage()).build();
    } catch (Exception e) {
      LOG.warn("Error updating event reminders with id '{}'", eventId, e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("{eventId}/response")
  @GET
  @Produces(MediaType.TEXT_PLAIN)
  @Operation(
      summary = "Retrieves currently authenticated user response to an event",
      description = "Retrieves currently authenticated (using token or effectively authenticated) user response to an event. An invited attendee may always read it; on an open event, so may any user who can access it.",
      method = "GET"
  )
  @ApiResponses(
      value = { @ApiResponse(responseCode = "200", description = "Request fulfilled"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "403", description = "Forbidden operation: not an attendee, and the event isn't open to the caller, or the caller could not be identified from the token"),
          @ApiResponse(responseCode = "404", description = "Event not found"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response getEventResponse(
                                   @Parameter(description= "Event technical identifier", required = true)
                                   @PathParam(
                                     "eventId"
                                   )
                                   long eventId,
                                   @Parameter(
                                       description = "Event occurrence identifier"
                                   )
                                   @QueryParam(
                                     "occurrenceId"
                                   )
                                   String occurrenceId,
                                   @Parameter(description= "User token to ", required = false)
                                   @QueryParam("token")
                                   String token) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event identifier must be a positive integer").build();
    }

    long identityId = 0;

    try {
      Identity identity = null;
      if (StringUtils.isNotBlank(token)) {
        identity = agendaEventAttendeeService.decryptUserIdentity(eventId, token, null);
      } else {
        identity = RestUtils.getCurrentUserIdentity(identityManager);
      }
      if (identity == null) {
        return Response.status(Status.FORBIDDEN).build();
      }
      identityId = Long.parseLong(identity.getId());
      ZonedDateTime occurrenceIdDateTime = AgendaDateUtils.parseRFC3339ToZonedDateTime(occurrenceId, ZoneOffset.UTC);
      EventAttendeeResponse response = agendaEventAttendeeService.getEventResponse(eventId, occurrenceIdDateTime, identityId);
      return Response.ok(response.getValue()).build();
    } catch (ObjectNotFoundException e) {
      LOG.debug("User '{}' attempts to get event response of a not existing event '{}'", identityId, eventId, e);
      return Response.status(Status.NOT_FOUND).entity("Event not found").build();
    } catch (IllegalAccessException e) {
      // A refused answer is a normal flow (a locked event, a page rendered
      // before a lock), not an incident; the fixed body keeps the caller's
      // identity, which the exception message carries, out of the response
      LOG.debug("User '{}' attempts to access invitation response for a not authorized event with Id '{}'",
                RestUtils.getCurrentUser(),
                eventId,
                e);
      return Response.status(Status.FORBIDDEN).entity("Not allowed to answer this event").build();
    } catch (Exception e) {
      LOG.warn("Error retrieving event response with id '{}'", eventId, e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("{eventId}/votes")
  @POST
  @Consumes("application/x-www-form-urlencoded")
  @RolesAllowed("users")
  @Operation(
          summary = "Registers voted date poll options for currently authenticated user",
          description = "Registers voted date poll options for currently authenticated user",
          method = "POST")
  @ApiResponses(
      value = { @ApiResponse(responseCode = "204", description = "Request fulfilled"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "403", description = "Forbidden operation"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response voteEvent(
                            @Parameter(description= "Event technical identifier", required = true)
                            @PathParam(
                              "eventId"
                            )
                            long eventId,
                            @Parameter(description= "Accepted event date options technical identifier")
                            @FormParam(
                              "dateOptionId"
                            )
                            List<Long> dateOptionId) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event identifier must be a positive integer").build();
    }
    if (dateOptionId == null) {
      dateOptionId = Collections.emptyList();
    }

    long identityId = 0;
    try {
      Identity identity = RestUtils.getCurrentUserIdentity(identityManager);
      if (identity == null) {
        return Response.status(Status.FORBIDDEN).build();
      }
      identityId = Long.parseLong(identity.getId());
      agendaEventDatePollService.saveEventVotes(eventId, dateOptionId, identityId);
      return Response.noContent().build();
    } catch (ObjectNotFoundException e) {
      LOG.debug("User '{}' attempts to vote on non existing event '{}'", identityId, eventId, e);
      return Response.status(Status.NOT_FOUND).entity("Event with id " + eventId + " not found").build();
    } catch (IllegalAccessException e) {
      LOG.warn("User '{}' attempts to vote on a not authorized event with Id '{}'",
               RestUtils.getCurrentUser(),
               eventId,
               e);
      return Response.status(Status.UNAUTHORIZED).entity(e.getMessage()).build();
    } catch (Exception e) {
      LOG.warn("Error voting on event with id '{}'", eventId, e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("{eventId}/votes/{dateOptionId}")
  @POST
  @RolesAllowed("users")
  @Operation(
      summary = "Registers voted date poll option for currently authenticated user",
      description = "Registers voted date poll option for currently authenticated user",
      method = "POST")
  @ApiResponses(
      value = { @ApiResponse(responseCode = "204", description = "Request fulfilled"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "403", description = "Forbidden operation"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response voteEventDateOption(
                                      @Parameter(description= "Event technical identifier", required = true)
                                      @PathParam(
                                        "eventId"
                                      )
                                      long eventId,
                                      @Parameter(description= "Event date option technical identifier", required = true)
                                      @PathParam(
                                        "dateOptionId"
                                      )
                                      long dateOptionId) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event identifier must be a positive integer").build();
    }
    if (dateOptionId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event date option identifier must be a positive integer").build();
    }

    long identityId = 0;
    try {
      Identity identity = RestUtils.getCurrentUserIdentity(identityManager);
      if (identity == null) {
        return Response.status(Status.FORBIDDEN).build();
      }
      identityId = Long.parseLong(identity.getId());
      agendaEventDatePollService.voteDateOption(dateOptionId, identityId);
      return Response.noContent().build();
    } catch (ObjectNotFoundException e) {
      LOG.debug("User '{}' attempts to vote on non existing event '{}' with date option '{}'",
                identityId,
                eventId,
                dateOptionId,
                e);
      return Response.status(Status.NOT_FOUND).entity("Date option with id " + dateOptionId + " not found").build();
    } catch (IllegalAccessException e) {
      LOG.warn("User '{}' attempts to vote on a not authorized event with Id '{}'",
               RestUtils.getCurrentUser(),
               eventId,
               e);
      return Response.status(Status.UNAUTHORIZED).entity(e.getMessage()).build();
    } catch (Exception e) {
      LOG.warn("Error voting on event with id '{}' with date option '{}'", eventId, dateOptionId, e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("{eventId}/votes/{dateOptionId}")
  @DELETE
  @RolesAllowed("users")
  @Operation(
      summary = "Dismisses vote on date poll option for currently authenticated user",
      description = "Dismisses vote on date poll option for currently authenticated user",
      method = "DELETE")
  @ApiResponses(
      value = { @ApiResponse(responseCode = "204", description = "Request fulfilled"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "403", description = "Forbidden operation"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response dismissEventDateOption(
                                         @Parameter(description= "Event technical identifier", required = true)
                                         @PathParam(
                                           "eventId"
                                         )
                                         long eventId,
                                         @Parameter(description= "Event date option technical identifier", required = true)
                                         @PathParam(
                                           "dateOptionId"
                                         )
                                         long dateOptionId) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event identifier must be a positive integer").build();
    }
    if (dateOptionId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event date option identifier must be a positive integer").build();
    }

    long identityId = 0;
    try {
      Identity identity = RestUtils.getCurrentUserIdentity(identityManager);
      if (identity == null) {
        return Response.status(Status.FORBIDDEN).build();
      }
      identityId = Long.parseLong(identity.getId());
      agendaEventDatePollService.dismissDateOption(dateOptionId, identityId);
      return Response.noContent().build();
    } catch (ObjectNotFoundException e) {
      LOG.debug("User '{}' attempts to dismiss vote on non existing event '{}' with date option '{}'",
                identityId,
                eventId,
                dateOptionId,
                e);
      return Response.status(Status.NOT_FOUND).entity("Date option with id " + dateOptionId + " not found").build();
    } catch (Exception e) {
      LOG.warn("Error dismissing vote on event with id '{}' with date option '{}'", eventId, dateOptionId, e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("{eventId}/response/send")
  @GET
  // This query modify data, and use GET verb. It is used in mail notification to accept events with a link, and it is not possible to make a POST by this way. So we keep GET here and assume that it will not be protected by CSRF protection
  @Operation(
      summary = "Send event invitation response for currently authenticated user",
      description = "Send event invitation response for currently authenticated user (using token or effectively authenticated). An invited attendee may always answer; on an open event, so may any user who can access it.",
      method = "GET")
  @ApiResponses(
      value = {
          @ApiResponse(responseCode = "200", description = "Request fulfilled: without redirect, the answer stored at the date answered and the first date of a series it left waiting, in JSON; with a redirect, answer acknowledged by an HTML page shown to an external attendee"),
          @ApiResponse(responseCode = "400", description = "Invalid query input"),
          @ApiResponse(responseCode = "403", description = "Forbidden operation: not an attendee, and the event isn't open to the caller, or the caller could not be identified from the token"),
          @ApiResponse(responseCode = "404", description = "Event not found"),
          @ApiResponse(responseCode = "410", description = "The invitation link has expired: the meeting it answers is over"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response sendEventResponse(
                                    @Context
                                    HttpServletRequest request,
                                    @Parameter(description= "Event technical identifier", required = true)
                                    @PathParam(
                                      "eventId"
                                    )
                                    long eventId,
                                    @Parameter(
                                        description = "Event occurrence identifier"
                                    )
                                    @QueryParam(
                                      "occurrenceId"
                                    )
                                    String occurrenceId,
                                    @Parameter(
                                        description = "Response to event invitation. Possible values: ACCEPTED, DECLINED, TENTATIVE or WAITING, which asks for a seat as ACCEPTED does.",
                                        required = true
                                    )
                                    @QueryParam("response")
                                    String responseString,
                                    @Parameter(
                                        description = "Whether apply response on upcoming event of a recurrent event or not"
                                    )
                                    @QueryParam("upcoming")
                                    boolean upcoming,
                                    @Parameter(
                                        description = "User token used to identify user and his response to apply new reponse even when user is not authenticated"
                                    )
                                    @QueryParam(
                                      "token"
                                    )
                                    String token,
                                    @Parameter(
                                        description = "Whether redirect to Event details after applying new response or not")
                                    @Schema(defaultValue = "false")
                                    @QueryParam(
                                      "redirect"
                                    )
                                    boolean redirect) {
    if (eventId <= 0) {
      return Response.status(Status.BAD_REQUEST).entity("Event identifier must be a positive integer").build();
    }
    if (StringUtils.isBlank(responseString)) {
      return Response.status(Status.BAD_REQUEST).entity("Event response is mandatory").build();
    }
    EventAttendeeResponse response = EventAttendeeResponse.fromValue(responseString);
    // WAITING is accepted: it asks for a seat as a Yes does, which the Service
    // stores as a Yes when a seat is free
    if (response == null || response == EventAttendeeResponse.NEEDS_ACTION) {
      return Response.status(Status.BAD_REQUEST).entity("Event response is not recognized").build();
    }
    if (upcoming && StringUtils.isBlank(occurrenceId)) {
      return Response.status(Status.BAD_REQUEST).entity("Event occurrenceId is mandatory when having upcoming = true").build();
    }

    String currentUser = RestUtils.getCurrentUser();
    // Captured before currentUser is overwritten with whoever the token names:
    // what matters below is whether the browser carried a session, not who the
    // answer turned out to belong to.
    //
    // A request with no session is NOT blank here. RestUtils.getCurrentUser
    // reads ConversationState, and the platform binds one to every request,
    // naming the anonymous identity when nobody is logged in - so a blank
    // check alone calls every anonymous caller authenticated, and the page
    // below would never be shown to the one person it exists for. Verified on
    // a rig 2026-08-27: a cookie-less click returned 303 to the portal, which
    // is a login form for somebody with no account.
    boolean authenticatedSession = StringUtils.isNotBlank(currentUser)
        && !IdentityConstants.ANONIM.equals(currentUser)
        && !IdentityConstants.SYSTEM.equals(currentUser);
    try {
      Identity identity = null;
      if (StringUtils.isNotBlank(token)) {
        identity = agendaEventAttendeeService.decryptUserIdentity(eventId, token, response);
      } else if (StringUtils.isNotBlank(currentUser)) {
        identity = identityManager.getOrCreateIdentity(OrganizationIdentityProvider.NAME, currentUser);
      }
      if (identity == null) {
        return Response.status(Status.FORBIDDEN).build();
      }
      currentUser = identity.getRemoteId();
      long identityId = Long.parseLong(identity.getId());
      // Checked here, on the series, before anything is written: answering
      // one date may create the date's row, and a refused caller must not
      // leave one behind. The Service applies the same rule again on the
      // event it writes.
      Event event = agendaEventService.getEventById(eventId);
      if (event == null) {
        throw new ObjectNotFoundException("Event with id " + eventId + " wasn't found");
      }
      if (!agendaEventAttendeeService.canRespondToEvent(event, identityId)) {
        throw new IllegalAccessException("User " + currentUser + " may not answer event with id " + eventId
            + ": not an attendee, and the event isn't open to them");
      }

      EventResponseOutcome outcome;
      if (StringUtils.isBlank(occurrenceId)) {
        outcome = agendaEventAttendeeService.sendEventResponse(eventId, null, identityId, response, true);
      } else {
        ZonedDateTime occurrenceIdDateTime = AgendaDateUtils.parseRFC3339ToZonedDateTime(occurrenceId, ZoneOffset.UTC);
        if (upcoming) {
          outcome = agendaEventAttendeeService.sendUpcomingEventResponse(eventId,
                                                                         occurrenceIdDateTime,
                                                                         identityId,
                                                                         response,
                                                                         true);
        } else {
          // The Service finds or creates the date's row under the lock of
          // the series, then answers on it
          outcome = agendaEventAttendeeService.sendEventResponse(eventId, occurrenceIdDateTime, identityId, response, true);
        }
      }
      if (redirect) {
        // Who gets the self contained page instead of the redirect: whoever has
        // no eXo session in the browser they clicked in. Redirecting them lands
        // them on a login form, which tells them nothing about the answer they
        // just gave. That was already true of a guest, who has no account at
        // all (EXO-89705); it is now true of an internal attendee answering
        // from the description of their calendar copy, on a client whose
        // browser was never logged into eXo (EXO-89753). Somebody who does have
        // a session still gets the event page, which shows their answer in
        // context and is better feedback than any static page.
        if (!authenticatedSession) {
          // The page tells the answer stored, a place on the waiting list
          // for a Yes given on a full date
          Locale locale = request == null ? null : request.getLocale();
          return Response.ok(Utils.buildGuestResponseConfirmationPage(outcome.response(), locale), MediaType.TEXT_HTML)
                         .build();
        }
        URI location = new URI("/portal/" + this.defaultSite + "/" + AGENDA_APP_URI + "?eventId=" + eventId); // NOSONAR
        return Response.seeOther(location).build();
      } else {
        return Response.ok(new EventResponseOutcomeEntity(outcome.response(),
                                                          AgendaDateUtils.toRFC3339Date(outcome.firstWaitingOccurrenceId())),
                           MediaType.APPLICATION_JSON)
                       .build();
      }
    } catch (EventInvitationExpiredException e) {
      // Not an incident and not an attack: somebody followed a link in good
      // faith, after the meeting it answers. Debug, never warn.
      LOG.debug("Expired invitation link followed for event with id '{}'", eventId, e);
      // GONE, not UNAUTHORIZED. The link was valid and is now spent: no
      // credential the caller could present would revive it, which is exactly
      // what 401 invites them to try. It also keeps the page out of reach of
      // anything that treats a 401 as a challenge - a reverse proxy adding
      // WWW-Authenticate turns this page into a browser password prompt, and
      // the person answering an invitation has no password to give.
      if (redirect) {
        Locale locale = request == null ? null : request.getLocale();
        return Response.status(Status.GONE)
                       .entity(Utils.buildInvitationExpiredPage(locale, NotificationUtils.getEventURL(eventId)))
                       .type(MediaType.TEXT_HTML)
                       .build();
      }
      return Response.status(Status.GONE).entity(e.getMessage()).build();
    } catch (ObjectNotFoundException e) {
      return Response.status(Status.NOT_FOUND).entity("Event not found").build();
    } catch (IllegalAccessException e) {
      // Same contract as the other answers of this resource (403, platform
      // REST contract); a refusal is a normal flow, and the fixed body keeps
      // the caller's identity out of the response
      LOG.debug("User '{}' attempts to send invitation response for a not authorized event with Id '{}'", currentUser, eventId, e);
      return Response.status(Status.FORBIDDEN).entity("Not allowed to answer this event").build();
    } catch (Exception e) {
      LOG.warn("Error sending event invitation response for event with id '{}'", eventId, e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("search")
  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(
          summary = "Search the list of events available with query for an owner of type user or space",
          description = "Search the list of events available with query for an owner of type user or space, identified by its identity technical identifier."
             + " If no designated owner, all events available for authenticated user will be retrieved.",
          method = "GET")
  @ApiResponses(
      value = { @ApiResponse(responseCode = "200", description = "Request fulfilled"),
          @ApiResponse(responseCode = "401", description = "Unauthorized operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"), }
  )
  public Response search(
                         @Parameter(description= "Term to search", required = true)
                         @QueryParam(
                           "query"
                         )
                         String query,
                         @Parameter(description= "IANA Time zone identitifer")
                         @QueryParam(
                           "timeZoneId"
                         )
                         String timeZoneId,
                         @Parameter(description= "Properties to expand")
                         @QueryParam(
                           "expand"
                         )
                         String expand,
                         @Parameter(description= "Space identifier used to search event")
                         @QueryParam(
                           "spaceId"
                         )
                         List<Long> spaceIds,
                         @Parameter(description = "Sort filed")
                         @QueryParam(
                           "sortField"
                         )
                         String sortField,
                         @Parameter(description = "Sort order (asc or desc)")
                         @QueryParam(
                           "sortDirection"
                         )
                         String sortDirection,
                         @Parameter(description= "Offset") @Schema(defaultValue = "0")
                         @QueryParam(
                           "offset"
                         )
                         int offset,
                         @Parameter(description= "Limit") @Schema(defaultValue = "20")
                         @QueryParam(
                           "limit"
                         )
                         int limit) throws Exception { // NOSONAR
    if (offset < 0) {
      return Response.status(Status.BAD_REQUEST).entity("Offset must be 0 or positive").build();
    }
    if (limit < 0) {
      return Response.status(Status.BAD_REQUEST).entity("Limit must be positive").build();
    }
    List<String> expandProperties = StringUtils.isBlank(expand) ? Collections.emptyList()
                                                                : Arrays.asList(StringUtils.split(expand.replaceAll(" ", ""),
                                                                                                  ","));
    long currentUserId = RestUtils.getCurrentUserIdentityId(identityManager);
    ZoneId userTimeZone = StringUtils.isBlank(timeZoneId) ? ZoneOffset.UTC : ZoneId.of(timeZoneId);

    List<EventSearchResult> searchResults = agendaEventService.search(new AgendaEventSearchFilter(currentUserId, userTimeZone, query, getSpaceIdentityIds(spaceIds), sortField, sortDirection, offset, limit));
    Map<Long, EventAttendeeList> readAttendees = readShownAttendees(searchResults, expandProperties);
    Map<Long, List<EventConference>> readConferences = readShownConferences(searchResults, expandProperties);
    Map<Long, RemoteEvent> readRemoteEvents = readRemoteEvents(searchResults, currentUserId);
    List<EventSearchResultEntity> results = searchResults.stream()
                                                         .map(searchResult -> getEventSearchResultEntity(identityManager,
                                                                                                         agendaCalendarService,
                                                                                                         agendaEventService,
                                                                                                         agendaRemoteEventService,
                                                                                                         agendaEventDatePollService,
                                                                                                         agendaEventReminderService,
                                                                                                         agendaEventConferenceService,
                                                                                                         agendaEventAttendeeService,
                                                                                                         searchResult,
                                                                                                         null,
                                                                                                         userTimeZone,
                                                                                                         expandProperties,
                                                                                                         readAttendees,
                                                                                                         readConferences,
                                                                                                         readRemoteEvents))
                                                         .collect(Collectors.toList());
    return Response.ok(results).build();
  }

  @Path("datePolls")
  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(
      summary = "Retrieves the list of pending date polls for currently authenticated user",
      description = "Retrieves the list of pending date polls for currently authenticated user.",
      method = "GET")
  @ApiResponses(
      value = {
          @ApiResponse(responseCode = "200", description = "Request fulfilled"),
          @ApiResponse(responseCode = "403", description = "Forbidden operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"),
      }
  )
  public Response getDatePolls(
                               @Parameter(description= "Identity technical identifiers of calendar owners")
                               @QueryParam(
                                 "ownerIds"
                               )
                               List<Long> ownerIds,
                               @Parameter(description= "Offset") @Schema(defaultValue = "0")
                               @QueryParam(
                                 "offset"
                               )
                               int offset,
                               @Parameter(
                                   description = "Limit of results to return"
                               )
                               @QueryParam("limit")
                               int limit,
                               @Parameter(description= "Start datetime using RFC-3339 representation", required = true)
                               @QueryParam(
                                 "start"
                               )
                               String start,
                               @Parameter(description= "End datetime using RFC-3339 representation")
                               @QueryParam(
                                 "end"
                               )
                               String end,
                               @Parameter(description= "IANA Time zone identitifer")
                               @QueryParam(
                                 "timeZoneId"
                               )
                               String timeZoneId,
                               @Parameter(description= "Properties to expand")
                               @QueryParam(
                                 "expand"
                               )
                               String expand,
                               @Parameter(description= "Whether to answer the number of date polls only, without their list")
                               @Schema(defaultValue = "false")
                               @QueryParam(
                                 "onlySize"
                               )
                               boolean onlySize) {
    if (offset < 0) {
      return Response.status(Status.BAD_REQUEST).entity("Offset must be 0 or positive").build();
    }

    ZoneId userTimeZone = StringUtils.isBlank(timeZoneId) ? ZoneOffset.UTC : ZoneId.of(timeZoneId);
    ZonedDateTime endDatetime = null;
    if (StringUtils.isBlank(end)) {
      if (limit <= 0) {
        limit = 10;
      }
    } else {
      endDatetime = AgendaDateUtils.parseRFC3339ToZonedDateTime(end, userTimeZone);
    }

    ZonedDateTime startDatetime = null;
    if (StringUtils.isBlank(start)) {
      if (limit <= 0) {
        limit = 10;
      }
    } else {
      startDatetime = AgendaDateUtils.parseRFC3339ToZonedDateTime(start, userTimeZone);
    }

    if (endDatetime != null && startDatetime != null
        && (endDatetime.isBefore(startDatetime) || endDatetime.equals(startDatetime))) {
      return Response.status(Status.BAD_REQUEST).entity("Start date must be before end date").build();
    }

    long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
    try {
      EventList eventList = new EventList();
      eventList.setLimit(limit);
      if (onlySize) {
        eventList.setSize(agendaEventService.countEventDatePolls(ownerIds, userIdentityId));
        return Response.ok(eventList).build();
      }
      EventFilter eventFilter = startDatetime != null && endDatetime != null ? new EventFilter(ownerIds,
                                                                                               startDatetime,
                                                                                               endDatetime)
                                                                             : new EventFilter(ownerIds,
                                                                                               offset,
                                                                                               limit);

      Map<Long, EventAttendeeList> readAttendees = new HashMap<>();
      List<Event> events = agendaEventService.getEventDatePolls(eventFilter, userTimeZone, userIdentityId, readAttendees);
      List<String> expandProperties = StringUtils.isBlank(expand) ? Collections.emptyList()
                                                                  : Arrays.asList(StringUtils.split(expand.replaceAll(" ", ""),
                                                                                                    ","));
      List<EventEntity> eventEntities = getEventEntities(events, userTimeZone, userIdentityId, expandProperties, readAttendees);
      eventList.setEvents(eventEntities);
      eventList.setSize(agendaEventService.countEventDatePolls(ownerIds, userIdentityId));
      return Response.ok(eventList).build();
    } catch (Exception e) {
      LOG.warn("Error retrieving list of events", e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }

  @Path("pending")
  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed("users")
  @Operation(
      summary = "Retrieves the list of pending events for currently authenticated user",
      description = "Retrieves the list of pending events for currently authenticated user.",
      method = "GET"
  )
  @ApiResponses(
      value = {
          @ApiResponse(responseCode = "200", description = "Request fulfilled"),
          @ApiResponse(responseCode = "403", description = "Forbidden operation"),
          @ApiResponse(responseCode = "500", description = "Internal server error"),
      }
  )
  public Response getPendingEvents(
                                   @Parameter(description= "Identity technical identifiers of calendar owners")
                                   @QueryParam(
                                     "ownerIds"
                                   )
                                   List<Long> ownerIds,
                                   @Parameter(description= "Offset") @Schema(defaultValue = "0")
                                   @QueryParam(
                                     "offset"
                                   )
                                   int offset,
                                   @Parameter(
                                       description = "Limit of results to return"
                                   )
                                   @QueryParam("limit")
                                   int limit,
                                   @Parameter(description= "IANA Time zone identitifer")
                                   @QueryParam(
                                     "timeZoneId"
                                   )
                                   String timeZoneId,
                                   @Parameter(description= "Properties to expand")
                                   @QueryParam(
                                     "expand"
                                   )
                                   String expand) {
    if (offset < 0) {
      return Response.status(Status.BAD_REQUEST).entity("Offset must be 0 or positive").build();
    }
    if (limit < 0) {
      return Response.status(Status.BAD_REQUEST).entity("Limit must be positive").build();
    }
    long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
    ZoneId userTimeZone = StringUtils.isBlank(timeZoneId) ? ZoneOffset.UTC : ZoneId.of(timeZoneId);
    try {
      EventList eventList = new EventList();
      eventList.setLimit(limit);
      if (limit > 0) {
        Map<Long, EventAttendeeList> readAttendees = new HashMap<>();
        List<Event> events = agendaEventService.getPendingEvents(ownerIds,
                                                                 userIdentityId,
                                                                 userTimeZone,
                                                                 offset,
                                                                 limit,
                                                                 readAttendees);
        List<String> expandProperties = StringUtils.isBlank(expand) ? Collections.emptyList()
                                                                    : Arrays.asList(StringUtils.split(expand.replaceAll(" ", ""),
                                                                                                      ","));
        List<EventEntity> eventEntities = getEventEntities(events, userTimeZone, userIdentityId, expandProperties, readAttendees);
        eventList.setEvents(eventEntities);
      }
      eventList.setSize(agendaEventService.countPendingEvents(ownerIds, userIdentityId));
      return Response.ok(eventList).build();
    } catch (Exception e) {
      LOG.warn("Error retrieving list of pending events", e);
      return Response.serverError().entity(e.getMessage()).build();
    }
  }


  @Path("ics")
  @GET
  @Produces(MediaType.TEXT_PLAIN)
  @RolesAllowed("users")
  @Operation(
          summary = "Returns the ICS file generated from this event",
          description = "Returns the ICS file generated from this event.",
          method = "GET"
  )
  @ApiResponses(
          value = {
                  @ApiResponse(responseCode = "200", description = "Request fulfilled"),
                  @ApiResponse(responseCode = "400", description = "Invalid query parameters"),
                  @ApiResponse(responseCode = "500", description = "Internal server error"),
          }
  )
  public Response getICSOfEvent(
          @Context
          HttpServletRequest request,
          @Parameter(description= "The event Id")
          @QueryParam(
                  "eventId"
          )
          long eventId,
          @Parameter(description= "the timezone ID of the target user")
          @QueryParam(
                  "timeZoneId"
          )
          String timeZoneId) {
    try {
      if (eventId <= 0) {
        return Response.status(Status.BAD_REQUEST).entity("the eventId param is required").build();
      }
      if (StringUtils.isBlank(timeZoneId)) {
        timeZoneId = TimeZone.getDefault().getID();
      }
      Identity currentUserIdentity = this.identityManager.getOrCreateUserIdentity(request.getRemoteUser());
      if(currentUserIdentity == null) {
        return Response.status(Status.UNAUTHORIZED).entity("the identity Id is not the one of the current user").build();
      }

      Event event = agendaEventService.getEventById(eventId, ZoneId.of(timeZoneId), Long.parseLong(currentUserIdentity.getId()));
      String eventCreator = "";
      Identity eventCreatorIdentity = identityManager.getIdentity(String.valueOf(event.getCreatorId()));
      if (eventCreatorIdentity != null) {
        eventCreator = eventCreatorIdentity.getProfile().getFullName();
      }
      // A masked event (EXO-90357) is exported as the busy block the published
      // feed writes for it: its time, the word "Busy", and no conference
      List<EventConference> eventConferences = event.isMasked() ? Collections.emptyList()
                                                                : agendaEventConferenceService.getEventConferences(event.getId());
      String conferenceURL = "";
      if(eventConferences != null && !eventConferences.isEmpty()) {
        conferenceURL = eventConferences.getFirst().getUrl();
      }
      byte[] iCSContent = Utils.generateIcsFile(String.valueOf(event.getId()),
              String.valueOf(agendaCalendarService.getCalendarById(event.getCalendarId()).getOwnerId()),
              event.isMasked() ? CalendarFeedIcsWriter.BUSY_SUMMARY : event.getSummary(),
              event.isMasked() ? null : HtmlUtils.transform(event.getDescription(), null),
              AgendaDateUtils.toRFC3339Date(event.getStart()),
              AgendaDateUtils.toRFC3339Date(event.getEnd()),
              conferenceURL,
              String.valueOf(event.getModifierId()),
              eventCreator,
              event.getLocation(),
              // The link is written here: this endpoint answers a logged-in
              // user downloading the event, so there is no guest to withhold
              // it from (EXO-89751).
              EventIcsBuilder.eventUrl(event.getId()),
              event.getAvailability(),
              Locale.of(Utils.getUserLanguage(request.getRemoteUser())),
              ZoneId.of(timeZoneId));
      return Response.ok(new String(iCSContent, StandardCharsets.UTF_8)).build();
    } catch (Exception e) {
      LOG.error("Could not generate ICS for event {}", eventId, e);
      return Response.serverError().entity("Could not generate ICS for event " + eventId + " : " + e.getMessage()).build();
    }
  }
  
  /**
   * Builds the answers of the events of a list, their conferences and the
   * reader's remote events read once for all of them.
   *
   * @param events events already filtered by the reader's rights
   * @param userTimeZone time zone of the reader
   * @param userIdentityId identity identifier of the reader
   * @param expandProperties properties to fill
   * @param readAttendees attendees already read for these events
   * @return the answers, in the order of the events
   */
  private List<EventEntity> getEventEntities(List<Event> events,
                                             ZoneId userTimeZone,
                                             long userIdentityId,
                                             List<String> expandProperties,
                                             Map<Long, EventAttendeeList> readAttendees) {
    Map<Long, List<EventConference>> readConferences = readShownConferences(events, expandProperties);
    Map<Long, RemoteEvent> readRemoteEvents = readRemoteEvents(events, userIdentityId);
    return events.stream()
                 .map(event -> getEventEntity(identityManager,
                                              agendaCalendarService,
                                              agendaEventService,
                                              agendaRemoteEventService,
                                              agendaEventDatePollService,
                                              agendaEventReminderService,
                                              agendaEventConferenceService,
                                              agendaEventAttendeeService,
                                              event,
                                              null,
                                              userTimeZone,
                                              expandProperties,
                                              readAttendees,
                                              readConferences,
                                              readRemoteEvents))
                 .collect(Collectors.toList());
  }

  /**
   * Reads once the attendees of the events a list shows, when its answer
   * carries them.
   *
   * @param events events already filtered by the reader's rights
   * @param expandProperties properties to fill
   * @return the attendees keyed by event identifier, empty when not asked for
   */
  private Map<Long, EventAttendeeList> readShownAttendees(List<? extends Event> events, List<String> expandProperties) {
    if (expandProperties.contains("all") || expandProperties.contains("attendees") || expandProperties.contains("response")) {
      return agendaEventAttendeeService.getEventAttendeesByEventIds(Utils.getShownContentEventIds(events));
    }
    return Collections.emptyMap();
  }

  /**
   * Reads once the conferences of the events a list shows, when its answer
   * carries them. On a failure the map stays empty and each event reads its
   * own.
   *
   * @param events events already filtered by the reader's rights
   * @param expandProperties properties to fill
   * @return a modifiable map of the conferences keyed by event identifier
   */
  private Map<Long, List<EventConference>> readShownConferences(List<? extends Event> events, List<String> expandProperties) {
    Map<Long, List<EventConference>> conferences = new HashMap<>();
    if (expandProperties.contains("all") || expandProperties.contains("conferences")) {
      try {
        conferences.putAll(agendaEventConferenceService.getEventConferencesByEventIds(Utils.getShownContentEventIds(events)));
      } catch (Exception e) {
        LOG.warn("Error retrieving the conferences of the events, retrieve them event by event", e);
      }
    }
    return conferences;
  }

  /**
   * Reads once the reader's remote events of the events of a list and of their
   * series.
   *
   * @param events events already filtered by the reader's rights
   * @param userIdentityId identity identifier of the reader
   * @return a modifiable map of the remote events keyed by event identifier
   */
  private Map<Long, RemoteEvent> readRemoteEvents(List<? extends Event> events, long userIdentityId) {
    List<Long> eventAndSeriesIds = events.stream()
                                         .flatMap(event -> Stream.of(event.getId(), event.getParentId()))
                                         .filter(id -> id > 0)
                                         .distinct()
                                         .toList();
    return new HashMap<>(agendaRemoteEventService.findRemoteEventsByEventIds(eventAndSeriesIds, userIdentityId));
  }

  private List<Long> getSpaceIdentityIds(List<Long> spaceIds) {
    if (CollectionUtils.isEmpty(spaceIds)) {
      return Collections.emptyList();
    }
    List<String> spaceIdsString = spaceIds.stream().map(String::valueOf).toList();
    return SpaceUtils.getSpaceIdentityIds(getCurrentUser(), spaceIdsString).stream().map(Long::valueOf).toList();
  }

  /**
   * @param e a value the event refuses
   * @return the body of the 400 answering it: its code, with the date that
   *         blocks when a limit of a series is below the Yes answers of one of
   *         its dates (D16)
   */
  private static Object badRequestEntity(IllegalArgumentException e) {
    if (e instanceof CapacityBelowAcceptedException refused && refused.getDate() != null) {
      return new CapacityErrorEntity(refused.getMessage(), refused.getDate().toString());
    }
    return e.getMessage();
  }

  /**
   * @param e the refusal of a save
   * @return its answer: a 400 with its code for a recurrence that can't be
   *         saved, else the answer every other refusal keeps
   */
  private static Response saveRefusal(AgendaException e) {
    AgendaExceptionType type = e.getAgendaExceptionType();
    if (type == AgendaExceptionType.EVENT_RECURRENCE_NOT_COMPUTABLE
        || type == AgendaExceptionType.EVENT_RECURRENCE_TOO_MANY_DATES) {
      return Response.status(Status.BAD_REQUEST).entity(type.getMessage()).build();
    }
    return Response.serverError().entity(type.getCompleteMessage()).build();
  }

}
